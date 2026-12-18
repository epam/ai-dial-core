package com.epam.aidial.core.server.service.resource;

import com.epam.aidial.core.server.data.folder.ComplexResourceRef;
import com.epam.aidial.core.server.data.folder.FolderResourceMarker;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.util.ResourceDescriptorFactory;
import com.epam.aidial.core.storage.blobstore.BlobStorage;
import com.epam.aidial.core.storage.blobstore.BlobStorageUtil;
import com.epam.aidial.core.storage.data.ComplexResourceItemMetadata;
import com.epam.aidial.core.storage.data.FileMetadata;
import com.epam.aidial.core.storage.data.MetadataBase;
import com.epam.aidial.core.storage.data.NodeType;
import com.epam.aidial.core.storage.data.ResourceEvent;
import com.epam.aidial.core.storage.data.ResourceFolderMetadata;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.data.UserMetadata;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import com.epam.aidial.core.storage.resource.ResourceType;
import com.epam.aidial.core.storage.resource.ResourceTypes;
import com.epam.aidial.core.storage.service.LockService;
import com.epam.aidial.core.storage.service.ResourceService;
import com.epam.aidial.core.storage.util.Base58;
import com.epam.aidial.core.storage.util.EtagBuilder;
import com.epam.aidial.core.storage.util.EtagHeader;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.vertx.core.buffer.Buffer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.annotation.Nullable;

/**
 * Generic engine for whole-resource (folder-as-resource) operations. A resource is materialized as a
 * set of immutable files under a {@code v/{versionId}/} prefix; the {@code .dial-resource} marker is a
 * pointer to the current version and the single commit point of a write.
 *
 * <p>Individual files (the version files and the marker) are managed through {@link ResourceService} so
 * they participate in the resource cache and etag tracking; the engine never touches
 * blob storage directly.
 *
 * <p>Type-specific behavior (validation, marker metadata) is delegated to a {@link ComplexResourceHandler}.
 * The engine is transport-agnostic: HTTP request/response handling lives in the controller.
 */
@Slf4j
public class ComplexResourceService {

    public static final String MARKER_NAME = ".dial-resource";
    public static final String FOLDER_MARKER_NAME = ".dial-folder";
    /**
     * Root-level (not bucket-scoped) prefix for the sweep-enumeration reference registry, sibling to the
     * {@code .dial-tmp} temp-folder prefix. Manipulated via raw {@link BlobStorage} calls, not through
     * {@link ResourceService}, since it is infrastructure bookkeeping rather than an access-controlled resource.
     */
    public static final String COMPLEX_RESOURCE_REFS_FOLDER = "complex_resource_refs";

    private static final String VERSION_PREFIX = "v";
    private static final String FILES_SEGMENT = "files";
    private static final String FOLDER_TYPE = "folder";
    private static final int SCHEMA_VERSION = 1;
    private static final String STATE_ACTIVE = "active";
    // Package-visible: ComplexResourceSweepService compares the raw marker state read via readMarkerForSweep.
    static final String STATE_DELETING = "deleting";
    private static final int PAGE_SIZE = 1000;
    // A file inside a resource must not be named after a structural token.
    private static final Set<String> RESERVED_SEGMENTS = Set.of(VERSION_PREFIX, MARKER_NAME, FOLDER_MARKER_NAME);
    // A DIAL resource or DIAL folder must not be named after a structural token.
    private static final Set<String> RESERVED_NAMES = Set.of(VERSION_PREFIX, MARKER_NAME, FOLDER_MARKER_NAME, FILES_SEGMENT);
    private static final Map<ResourceType, ComplexResourceHandler> HANDLERS = Map.of(
            ResourceTypes.SKILL, new SkillHandler(),
            ResourceTypes.PROJECT, new ProjectHandler());

    private final ResourceService resourceService;
    private final LockService lockService;
    private final BlobStorage blobStorage;
    private final Settings settings;
    // throws to refuse a new resource's path; runs under the bucket lock, before any marker of it is written
    private final Consumer<ResourceDescriptor> pathCheck;

    public ComplexResourceService(ResourceService resourceService, LockService lockService,
                                 BlobStorage blobStorage, Settings settings) {
        this(resourceService, lockService, blobStorage, settings, resource -> { });
    }

    public ComplexResourceService(ResourceService resourceService, LockService lockService,
                                 BlobStorage blobStorage, Settings settings, Consumer<ResourceDescriptor> pathCheck) {
        this.resourceService = resourceService;
        this.lockService = lockService;
        this.blobStorage = blobStorage;
        this.settings = settings;
        this.pathCheck = pathCheck;
    }

    /** The handler of a complex resource type (skill or project). */
    public static ComplexResourceHandler handler(ResourceType type) {
        return HANDLERS.get(type);
    }

    public long getMaxFileSizeBytes(ResourceType type) {
        return settings.resolveLimits(type).getMaxFileSizeBytes();
    }

    /**
     * Per-resource limits for a folder resource, bounding abuse (upload size/count), listing reads, archive
     * size and lock-hold time (a single-file mutation copies the whole current version under the resource
     * lock, so a smaller resource copies - and holds the lock - for less time).
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Settings {
        private int maxFiles = 100;
        private long maxTotalBytes = 16L * 1024 * 1024;
        private long maxFileSizeBytes = 1024 * 1024;
        // Sparse per-type overrides keyed by resource group; unset fields fall back to the values above.
        // Projects are larger than skills by default; supplying "types" replaces this map.
        private Map<String, Limits> types = new HashMap<>(Map.of(
                ResourceTypes.PROJECT.group(), new Limits(1000, 64L * 1024 * 1024, 5L * 1024 * 1024)));

        /**
         * Returns the limits that apply to the given resource type: its override where set, the defaults otherwise.
         */
        public Limits resolveLimits(ResourceType type) {
            Limits override = types.get(type.group());
            return new Limits(
                    override != null && override.maxFiles != null ? override.maxFiles : maxFiles,
                    override != null && override.maxTotalBytes != null ? override.maxTotalBytes : maxTotalBytes,
                    override != null && override.maxFileSizeBytes != null ? override.maxFileSizeBytes : maxFileSizeBytes);
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Limits {
        private Integer maxFiles;
        private Long maxTotalBytes;
        private Long maxFileSizeBytes;
    }

    /**
     * Writes a whole resource: every uploaded file is stored under a fresh {@code v/{versionId}/} prefix,
     * the handler validates the file set, then the {@code .dial-resource} marker is committed with a single
     * guarded write. Returns the aggregate etag of the new version.
     *
     * @param uploads relative path -> file content (as received from the multipart body)
     */
    public String put(ResourceDescriptor resource, ComplexResourceHandler handler,
                      Map<String, Buffer> uploads, EtagHeader etag, String author) {
        String name = resource.getName();
        if (name == null) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Resource name is missing");
        }
        if (RESERVED_NAMES.contains(name)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Reserved resource name: " + name);
        }
        if (uploads.isEmpty()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "At least one file is required");
        }

        // Sorted by relative path so the aggregate etag is deterministic regardless of part arrival order.
        Map<String, byte[]> files = new TreeMap<>();
        for (Map.Entry<String, Buffer> entry : uploads.entrySet()) {
            files.put(normalizePath(entry.getKey()), entry.getValue().getBytes());
        }

        // Enforced before any write (and before the handler reads file content), so a rejection never
        // takes the bucket/resource lock and leaves nothing observable.
        validateLimits(resource, files);
        handler.validate(files);

        // Creating a resource is a structural change: the bucket lock serializes the ancestor walk
        // (invariant enforcement + auto-vivify) with the marker write. Global lock order is
        // bucket-before-resource; the inner resource lock below is only ever taken while holding this.
        return lockService.underBucketLock(resource.getBucketLocation(), () -> {
            ensureStructuralPath(resource, ResourceKind.RESOURCE, author);

            ResourceDescriptor marker = markerDescriptor(resource);
            String versionId = UUID.randomUUID().toString().replace("-", "");

            try (LockService.Lock ignore = resourceService.lockResource(marker)) {
                // Honor If-Match / If-None-Match against the marker's aggregate etag before writing anything.
                etag.validate(readAggregateEtag(marker));

                try {
                    FolderResourceMarker existing = readMarker(marker, false);
                    Map<String, FolderResourceMarker.ResourceFileMetadata> before = activeFileMetadata(resource, existing);
                    if (existing == null) {
                        // First creation only: an overwrite of an existing (even `deleting`) marker reuses
                        // its reference, which is keyed by URL, not by version.
                        writeReference(resource);
                    }
                    Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata = new TreeMap<>();
                    for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                        String relativePath = entry.getKey();
                        byte[] content = entry.getValue();
                        ResourceDescriptor file = versionFile(resource, versionId, relativePath);
                        FileMetadata written = resourceService.putFile(file, content, EtagHeader.ANY,
                                BlobStorageUtil.getContentType(relativePath), author);
                        FolderResourceMarker.ResourceFileMetadata previous = before.get(relativePath);
                        fileMetadata.put(relativePath, previous != null && Objects.equals(previous.getEtag(), written.getEtag())
                                ? kept(previous, written) : stamped(content.length, written, previous, author));
                    }
                    String aggregateEtag = commitMarker(marker, resource, versionId, aggregateEtag(fileMetadata),
                            handler.buildMarkerMetadata(files), fileMetadata, existing, author);
                    publishEvents(resource, isActive(existing) ? ResourceEvent.Action.UPDATE : ResourceEvent.Action.CREATE,
                            aggregateEtag, before, fileMetadata);
                    return aggregateEtag;
                } catch (Exception e) {
                    // Nothing is observable until the marker is committed; drop the orphan version files.
                    deleteVersion(versionFolder(resource, versionId));
                    throw e;
                }
            }
        });
    }

    /**
     * Copies a whole resource across resource keys — used to move a complex resource between the private,
     * review and public buckets during publication. The current version's files are copied server-side
     * into a fresh {@code v/{versionId}/} prefix at the destination, then a marker is committed there that
     * is freshly synthesized from the copy (a new {@code currentVersion}, an aggregate etag recomputed from
     * the copied files, fresh {@code createdAt}/{@code updatedAt}/author) — the source marker document is
     * never carried over as-is. The type-specific metadata (e.g. a skill's name/description) is preserved
     * as-is since the file content is unchanged.
     *
     * @return {@code true} if copied; {@code false} if the destination already holds an active resource and
     *         {@code overwrite} is {@code false} (mirrors {@link ResourceService#copyResource})
     * @throws HttpException NOT_FOUND if the source resource is absent or in the {@code deleting} state
     */
    public boolean copyResource(ResourceDescriptor from, ResourceDescriptor to, String author, boolean overwrite) {
        return lockService.underBucketLock(to.getBucketLocation(), () -> copyResourceLocked(from, to, author, overwrite));
    }

    /**
     * Same as {@link #copyResource}, for a caller that already holds {@code to}'s bucket lock — e.g.
     * publication approval, which locks the whole public bucket around the entire approve operation to
     * serialize it against concurrent publish/rule writes. Taking the bucket lock again here would
     * self-deadlock (the lock is a per-call spin lock, not reentrant across calls).
     */
    public boolean copyResourceLocked(ResourceDescriptor from, ResourceDescriptor to, String author, boolean overwrite) {
        FolderResourceMarker source = getMarker(from);
        if (source == null) {
            throw new HttpException(HttpStatus.NOT_FOUND, "Resource not found: " + from.getUrl());
        }

        ResourceDescriptor marker = markerDescriptor(to);
        String versionId = UUID.randomUUID().toString().replace("-", "");

        ensureStructuralPath(to, ResourceKind.RESOURCE, author);

        try (LockService.Lock ignore = resourceService.lockResource(marker)) {
            FolderResourceMarker existing = readMarker(marker, false);
            if (isActive(existing) && !overwrite) {
                return false;
            }
            Map<String, FolderResourceMarker.ResourceFileMetadata> before = activeFileMetadata(to, existing);

            try {
                // Mirrors put(): an overwrite of an existing (even `deleting`) marker reuses its
                // reference, which is keyed by URL, not by version.
                if (existing == null) {
                    writeReference(to);
                }
                Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata = currentFileMetadata(from, source);
                for (Map.Entry<String, FolderResourceMarker.ResourceFileMetadata> entry : fileMetadata.entrySet()) {
                    ResourceDescriptor sourceFile = versionFile(from, source.getCurrentVersion(), entry.getKey());
                    ResourceDescriptor destFile = versionFile(to, versionId, entry.getKey());
                    UserMetadata fileMeta = new UserMetadata();
                    fileMeta.setEtag(entry.getValue().getEtag());
                    if (!resourceService.copyResource(sourceFile, destFile, fileMeta, false)) {
                        throw new HttpException(HttpStatus.INTERNAL_SERVER_ERROR,
                                "Can't copy resource file from: " + sourceFile.getUrl() + " to: " + destFile.getUrl());
                    }
                }
                String aggregateEtag = commitMarker(marker, to, versionId, aggregateEtag(fileMetadata), source.getMetadata(),
                        fileMetadata, existing, author);
                publishEvents(to, isActive(existing) ? ResourceEvent.Action.UPDATE : ResourceEvent.Action.CREATE,
                        aggregateEtag, before, fileMetadata);
                return true;
            } catch (Exception e) {
                // Nothing is observable until the marker is committed; drop the orphan version files.
                deleteVersion(versionFolder(to, versionId));
                throw e;
            }
        }
    }

    /**
     * Enforces {@code maxFiles}/{@code maxFileSizeBytes}/{@code maxTotalBytes} against a whole file set.
     *
     * @throws HttpException BAD_REQUEST if the file count exceeds {@code maxFiles}, or
     *                       REQUEST_ENTITY_TOO_LARGE if any single file or the aggregate size exceeds
     *                       {@code maxFileSizeBytes}/{@code maxTotalBytes}
     */
    private void validateLimits(ResourceDescriptor resource, Map<String, byte[]> files) {
        Limits limits = settings.resolveLimits(resource.getType());
        if (files.size() > limits.getMaxFiles()) {
            throw new HttpException(HttpStatus.BAD_REQUEST,
                    "Resource contains %d files which exceeds the limit of %d".formatted(files.size(), limits.getMaxFiles()));
        }
        long totalBytes = 0;
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            validateFileSize(limits, entry.getKey(), entry.getValue().length);
            totalBytes += entry.getValue().length;
        }
        validateTotalSize(limits, totalBytes);
    }

    public record FileReadResult(ResourceService.ResourceStream stream, String resourceEtag) {
    }

    public record FileMutationResult(@Nullable FileMetadata metadata, String resourceEtag) {
    }

    public record LockedFileSnapshot(ResourceDescriptor descriptor, FileMetadata metadata) {
    }

    /**
     * Streams a single file of the current version, or returns {@code null} if the resource is absent or
     * in the {@code deleting} state, or the file does not exist in the current version (both surface as 404).
     */
    public ResourceService.ResourceStream getFileStream(ResourceDescriptor resource, String relativePath) {
        FileReadResult result = getFileStream(resource, relativePath, EtagHeader.ANY);
        return result == null ? null : result.stream();
    }

    /** Streams a file of the current version with the aggregate ETag of that version, without the marker lock. */
    @SneakyThrows
    public FileReadResult getFileStream(ResourceDescriptor resource, String relativePath, EtagHeader etag) {
        String normalized = normalizePath(relativePath);
        FolderResourceMarker marker = getMarker(resource);
        if (marker == null || !hasFile(marker, normalized)) {
            return null;
        }
        ResourceService.ResourceStream stream = resourceService.getResourceStream(
                versionFile(resource, marker.getCurrentVersion(), normalized), etag);
        return stream == null ? null : new FileReadResult(stream, marker.getEtag());
    }

    private static boolean hasFile(FolderResourceMarker marker, String normalized) {
        return marker.getFileMetadata() == null || marker.getFileMetadata().containsKey(normalized);
    }

    public String deleteFileWithFileEtag(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                                         EtagHeader etag, String author) {
        String normalized = normalizePath(relativePath);
        try (LockService.Lock ignore = resourceService.lockResource(markerDescriptor(resource))) {
            return deleteFileLocked(resource, handler, normalized, etag, author);
        }
    }

    @Nullable
    public LockedFileSnapshot getFileSnapshotLocked(ResourceDescriptor resource, String relativePath) {
        FolderResourceMarker current = readMarker(markerDescriptor(resource), false);
        if (!isActive(current)) {
            return null;
        }
        String normalized = normalizePath(relativePath);
        FileMetadata metadata = readFileMetadata(resource, current, normalized);
        return metadata == null ? null : new LockedFileSnapshot(versionFile(resource, current.getCurrentVersion(), normalized), metadata);
    }

    /** The current-version file's metadata projected to its logical URL, or {@code null} if the version lacks it. */
    @Nullable
    private FileMetadata readFileMetadata(ResourceDescriptor resource, FolderResourceMarker current, String normalized) {
        if (!hasFile(current, normalized)) {
            return null;
        }
        ResourceDescriptor file = versionFile(resource, current.getCurrentVersion(), normalized);
        FileMetadata metadata = (FileMetadata) resourceService.getResourceMetadata(file);
        if (metadata == null) {
            return null;
        }
        FileMetadata projected = projectFileMetadata(resource, current.getEtag(), metadata);
        overlayStored(projected, storedFile(current, normalized));
        return projected;
    }

    public void validateFileDeleteLocked(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath) {
        FolderResourceMarker current = requireActiveMarkerLocked(resource);
        requireFile(currentFileMetadata(resource, current), relativePath);
        handler.validateFileMutation(relativePath, ComplexResourceHandler.FileMutation.DELETE);
    }

    public String deleteFileLocked(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath, String author) {
        return deleteFileLocked(resource, handler, relativePath, EtagHeader.ANY, author);
    }

    private String deleteFileLocked(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                                    EtagHeader etag, String author) {
        FolderResourceMarker current = requireActiveMarkerLocked(resource);
        return copyOnWriteLocked(resource, current, author, Set.of(relativePath),
                files -> {
                    etag.validate(fileEtag(files, relativePath));
                    requireFile(files, relativePath);
                    handler.validateFileMutation(relativePath, ComplexResourceHandler.FileMutation.DELETE);
                },
                removeFile(relativePath)).resourceEtag();
    }

    /** The deleted file is excluded from the version copy, so only the file map changes. */
    private static VersionMutation removeFile(String relativePath) {
        return (versionId, files) -> {
            files.remove(relativePath);
            // A deletable file never carries marker metadata (the manifest cannot be deleted).
            return new MutationResult(null, null);
        };
    }

    /** Copies from a stable physical source whose record or owning marker lock the caller already holds. */
    public FileMutationResult importFileLocked(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                                               ResourceDescriptor source, FileMetadata sourceMetadata, boolean overwrite, String author) {
        FolderResourceMarker current = requireActiveMarkerLocked(resource);
        String normalized = normalizePath(relativePath);
        Map<String, FolderResourceMarker.ResourceFileMetadata> files = currentFileMetadata(resource, current);
        validateFileImport(resource, handler, normalized, sourceMetadata, overwrite, files, null);
        Map<String, Object> refreshed = refreshCopiedMetadata(handler, normalized, source);
        return copyOnWriteLocked(resource, current, author, Set.of(normalized), ignored -> { },
                (versionId, after) -> {
                    ResourceDescriptor destination = versionFile(resource, versionId, normalized);
                    FileMetadata copied = copyPhysicalFile(source, destination, sourceMetadata, author);
                    putCopiedFile(resource, after, normalized, copied, author);
                    return new MutationResult(refreshed, copied);
                });
    }

    public String copyFile(ResourceDescriptor resource, ComplexResourceHandler handler, String fromPath, String toPath,
                           boolean move, boolean overwrite, String author) {
        try (LockService.Lock ignore = resourceService.lockResource(markerDescriptor(resource))) {
            return copyFileLocked(resource, handler, fromPath, toPath, move, overwrite, author);
        }
    }

    public String copyFileLocked(ResourceDescriptor resource, ComplexResourceHandler handler, String fromPath, String toPath,
                                 boolean move, boolean overwrite, String author) {
        String from = normalizePath(fromPath);
        String to = normalizePath(toPath);
        if (from.equals(to)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Source and destination files are equal");
        }
        FolderResourceMarker current = requireActiveMarkerLocked(resource);
        Map<String, FolderResourceMarker.ResourceFileMetadata> files = currentFileMetadata(resource, current);
        if (!files.containsKey(from)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Source file not found: " + from);
        }
        ResourceDescriptor source = versionFile(resource, current.getCurrentVersion(), from);
        FileMetadata sourceMetadata = (FileMetadata) resourceService.getResourceMetadata(source);
        if (sourceMetadata == null) {
            // The marker lists the file but its version blob is missing.
            throw new HttpException(HttpStatus.BAD_REQUEST, "Source file not found: " + from);
        }
        if (move) {
            handler.validateFileMutation(from, ComplexResourceHandler.FileMutation.DELETE);
        }
        validateFileImport(resource, handler, to, sourceMetadata, overwrite, files, move ? from : null);
        Map<String, Object> refreshed = refreshCopiedMetadata(handler, to, source);
        return copyOnWriteLocked(resource, current, author, move ? Set.of(from, to) : Set.of(to), ignored -> { },
                (versionId, after) -> {
                    FileMetadata copied = copyPhysicalFile(source, versionFile(resource, versionId, to), sourceMetadata, author);
                    if (move) {
                        after.remove(from);
                    }
                    putCopiedFile(resource, after, to, copied, author);
                    return new MutationResult(refreshed, copied);
                }).resourceEtag();
    }

    private void validateFileImport(ResourceDescriptor resource, ComplexResourceHandler handler, String path, FileMetadata source,
                                    boolean overwrite, Map<String, FolderResourceMarker.ResourceFileMetadata> files, @Nullable String removed) {
        if (files.containsKey(path) && !overwrite) {
            throw new HttpException(HttpStatus.CONFLICT, "Destination file already exists: " + path);
        }
        handler.validateFileMutation(path, ComplexResourceHandler.FileMutation.PUT);
        validateFilePut(resource, files, path, source.getContentLength(), removed);
    }

    /** Checks the limits against the file set the put (and, for a rename, the removal) would leave. */
    private void validateFilePut(ResourceDescriptor resource, Map<String, FolderResourceMarker.ResourceFileMetadata> files,
                                 String path, long size, @Nullable String removed) {
        Map<String, FolderResourceMarker.ResourceFileMetadata> after = new TreeMap<>(files);
        if (removed != null) {
            after.remove(removed);
        }
        after.put(path, new FolderResourceMarker.ResourceFileMetadata(size, ""));
        Limits limits = settings.resolveLimits(resource.getType());
        if (after.size() > files.size() && after.size() > limits.getMaxFiles()) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Resource would contain more than %d files".formatted(limits.getMaxFiles()));
        }
        validateSizes(limits, after, path);
    }

    /** Adds the copied file to the version's file map; its copied size, not the source snapshot's, is checked. */
    private void putCopiedFile(ResourceDescriptor resource, Map<String, FolderResourceMarker.ResourceFileMetadata> files,
                               String path, FileMetadata copied, String author) {
        files.put(path, stamped(copied.getContentLength(), copied, files.get(path), replacedAuthor(files.get(path), copied, author)));
        validateSizes(settings.resolveLimits(resource.getType()), files, path);
    }

    /** Checks the changed file's own size and the total; other files' sizes were accepted when they were written. */
    private static void validateSizes(Limits limits, Map<String, FolderResourceMarker.ResourceFileMetadata> files, String path) {
        validateFileSize(limits, path, files.get(path).getSize());
        validateTotalSize(limits, files.values().stream().mapToLong(FolderResourceMarker.ResourceFileMetadata::getSize).sum());
    }

    @Nullable
    private Map<String, Object> refreshCopiedMetadata(ComplexResourceHandler handler, String path, ResourceDescriptor source) {
        return handler.requiresFileContent(path)
                ? handler.refreshMetadataOnPut(path, resourceService.getResourceBytes(source)) : null;
    }

    private FileMetadata copyPhysicalFile(ResourceDescriptor source, ResourceDescriptor destination, FileMetadata sourceMetadata, String author) {
        UserMetadata metadata = new UserMetadata();
        metadata.setEtag(sourceMetadata.getEtag());
        metadata.setAuthor(author);
        metadata.setResourceType(destination.getType().name());
        if (!resourceService.copyResourceLocked(source, destination, metadata, true)) {
            throw new HttpException(HttpStatus.INTERNAL_SERVER_ERROR, "Can't copy resource file");
        }
        return (FileMetadata) resourceService.getResourceMetadata(destination);
    }

    private FolderResourceMarker requireActiveMarkerLocked(ResourceDescriptor resource) {
        FolderResourceMarker current = readMarker(markerDescriptor(resource), false);
        if (!isActive(current)) {
            throw new HttpException(HttpStatus.NOT_FOUND,
                    "Resource not found: " + resource.getUrl() + "; create it with PUT /v2/" + resource.getUrl());
        }
        return current;
    }

    @Nullable
    private static String fileEtag(Map<String, FolderResourceMarker.ResourceFileMetadata> files, String path) {
        FolderResourceMarker.ResourceFileMetadata file = files.get(path);
        return file == null ? null : file.getEtag();
    }

    private static void requireFile(Map<String, FolderResourceMarker.ResourceFileMetadata> files, String path) {
        if (!files.containsKey(path)) {
            throw new HttpException(HttpStatus.NOT_FOUND, "File not found: " + path);
        }
    }

    private static void validateFileSize(Limits limits, String path, long size) {
        if (size > limits.getMaxFileSizeBytes()) {
            throw new HttpException(HttpStatus.REQUEST_ENTITY_TOO_LARGE,
                    "File '%s' size %d exceeds max file size of %d".formatted(path, size, limits.getMaxFileSizeBytes()));
        }
    }

    private static void validateTotalSize(Limits limits, long total) {
        if (total > limits.getMaxTotalBytes()) {
            throw new HttpException(HttpStatus.REQUEST_ENTITY_TOO_LARGE,
                    "Resource size %d exceeds max total size of %d".formatted(total, limits.getMaxTotalBytes()));
        }
    }

    /**
     * The marker entry of a file just written: the blob's {@code updatedAt}, the {@code createdAt} of the entry it
     * replaces, if any, and {@code entryAuthor}. A file new at its path whose blob has no {@code createdAt} (a copied
     * blob stores none) is created at its {@code updatedAt}. Storage keeps the author and creation time of the blob it
     * overwrites, so the entry, not the blob, is the truth; {@code written} is aligned with it, so the response of
     * the write agrees with the marker.
     */
    private static FolderResourceMarker.ResourceFileMetadata stamped(long size, FileMetadata written,
                                                                     @Nullable FolderResourceMarker.ResourceFileMetadata previous,
                                                                     @Nullable String entryAuthor) {
        Long createdAt = ObjectUtils.firstNonNull(previous == null ? null : previous.getCreatedAt(), written.getCreatedAt(), written.getUpdatedAt());
        FolderResourceMarker.ResourceFileMetadata entry =
                new FolderResourceMarker.ResourceFileMetadata(size, written.getEtag(), createdAt, written.getUpdatedAt(), entryAuthor);
        overlayStored(written, entry);
        return entry;
    }

    /** A replacing write keeps the author of the file it replaces, as for a plain file; a new file has the caller. */
    @Nullable
    private static String replacedAuthor(@Nullable FolderResourceMarker.ResourceFileMetadata previous, FileMetadata written, String caller) {
        return ObjectUtils.firstNonNull(previous == null ? null : previous.getAuthor(), written.getAuthor(), caller);
    }

    /** An unchanged file's entry, with the fields it lacks (a marker written before they were stored) taken from the new blob. */
    private static FolderResourceMarker.ResourceFileMetadata kept(FolderResourceMarker.ResourceFileMetadata previous, FileMetadata written) {
        return new FolderResourceMarker.ResourceFileMetadata(previous.getSize(), previous.getEtag(),
                ObjectUtils.firstNonNull(previous.getCreatedAt(), written.getCreatedAt()),
                ObjectUtils.firstNonNull(previous.getUpdatedAt(), written.getUpdatedAt()),
                ObjectUtils.firstNonNull(previous.getAuthor(), written.getAuthor()));
    }

    /** Reports the timestamps and author kept in the marker, if it has them, instead of the blob's. */
    private static void overlayStored(ResourceItemMetadata target, @Nullable FolderResourceMarker.ResourceFileMetadata stored) {
        if (stored == null) {
            return;
        }
        target.setCreatedAt(ObjectUtils.firstNonNull(stored.getCreatedAt(), target.getCreatedAt()));
        target.setUpdatedAt(ObjectUtils.firstNonNull(stored.getUpdatedAt(), target.getUpdatedAt()));
        target.setAuthor(ObjectUtils.firstNonNull(stored.getAuthor(), target.getAuthor()));
    }

    @Nullable
    private static FolderResourceMarker.ResourceFileMetadata storedFile(FolderResourceMarker marker, String path) {
        return marker.getFileMetadata() == null ? null : marker.getFileMetadata().get(path);
    }

    /** Overwrites the copied file, so storage keeps its author and createdAt. */
    private VersionMutation writeFile(ResourceDescriptor resource, ComplexResourceHandler handler, String normalized,
                                      byte[] content, String contentType, String author) {
        return (versionId, files) -> {
            // Only a change to a metadata-bearing file (e.g. the manifest) refreshes the marker metadata.
            Map<String, Object> refreshed = handler.refreshMetadataOnPut(normalized, content);
            FileMetadata written = resourceService.putFile(versionFile(resource, versionId, normalized),
                    content, EtagHeader.ANY, contentType, author);
            files.put(normalized, stamped(content.length, written, files.get(normalized), replacedAuthor(files.get(normalized), written, author)));
            return new MutationResult(refreshed, written);
        };
    }

    public FileMutationResult putFile(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                                      byte[] content, EtagHeader etag, String contentType, String author) {
        String normalized = normalizePath(relativePath);
        try (LockService.Lock ignore = resourceService.lockResource(markerDescriptor(resource))) {
            FolderResourceMarker current = requireActiveMarkerLocked(resource);
            return copyOnWriteLocked(resource, current, author, Set.of(),
                    files -> {
                        etag.validate(fileEtag(files, normalized));
                        handler.validateFileMutation(normalized, ComplexResourceHandler.FileMutation.PUT);
                        validateFilePut(resource, files, normalized, content.length, null);
                    },
                    writeFile(resource, handler, normalized, content, contentType, author));
        }
    }

    /**
     * Adds or replaces a single file via copy-on-write of a new version: the current version is copied
     * server-side to a fresh {@code v/{versionId}/} prefix, the single file is written, then the marker is
     * committed under the folder-scoped lock. Returns the new aggregate etag.
     *
     * @throws HttpException REQUEST_ENTITY_TOO_LARGE if the file or the resulting aggregate size exceeds
     *                       {@code maxFileSizeBytes}/{@code maxTotalBytes}, or BAD_REQUEST if adding a new file
     *                       would exceed {@code maxFiles}
     */
    public String putFile(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                          byte[] content, EtagHeader etag, String author) {
        String normalized = normalizePath(relativePath);
        Limits limits = settings.resolveLimits(resource.getType());
        if (content.length > limits.getMaxFileSizeBytes()) {
            throw new HttpException(HttpStatus.REQUEST_ENTITY_TOO_LARGE,
                    "File size %d exceeds max file size of %d".formatted(content.length, limits.getMaxFileSizeBytes()));
        }
        handler.validateFileMutation(normalized, ComplexResourceHandler.FileMutation.PUT);
        return copyOnWrite(resource, etag, author, Set.of(),
                fileMetadata -> validateFilePut(resource, fileMetadata, normalized, content.length, null),
                writeFile(resource, handler, normalized, content, BlobStorageUtil.getContentType(normalized), author));
    }

    /**
     * Removes a single file via copy-on-write of a new version. Returns the new aggregate etag.
     *
     * @throws HttpException NOT_FOUND if the file does not exist in the current version
     */
    public String deleteFile(ResourceDescriptor resource, ComplexResourceHandler handler, String relativePath,
                             EtagHeader etag, String author) {
        String normalized = normalizePath(relativePath);
        handler.validateFileMutation(normalized, ComplexResourceHandler.FileMutation.DELETE);
        return copyOnWrite(resource, etag, author, Set.of(normalized),
                fileMetadata -> requireFile(fileMetadata, normalized),
                removeFile(normalized));
    }

    /**
     * Shared copy-on-write engine for single-file mutations. Under the folder-scoped lock it validates the
     * {@code If-Match} precondition on the aggregate etag, checks the prospective limits (before copying
     * anything, so a rejection never pays for the copy or extends the lock hold time), copies the current
     * version server-side to a fresh one, applies the single change to the new version and commits the
     * marker. The aggregate etag is recomputed from the per-file etags carried in the marker, so no file
     * content is read.
     *
     * @param preflight validates the prospective change against the current per-file metadata map before
     *                  any copy happens; throws {@link HttpException} to reject
     * @param mutation applies the change to the fresh version and file map, returning optional refreshed
     *                 marker metadata and storage-returned file metadata for the response
     */
    private String copyOnWrite(ResourceDescriptor resource, EtagHeader etag, String author, Set<String> excludedCopies,
                               LimitsPreflight preflight, VersionMutation mutation) {
        ResourceDescriptor marker = markerDescriptor(resource);
        try (LockService.Lock ignore = resourceService.lockResource(marker)) {
            FolderResourceMarker current = readMarker(marker, false);
            if (!isActive(current)) {
                throw new HttpException(HttpStatus.NOT_FOUND, "Resource not found: " + resource.getUrl());
            }
            etag.validate(current.getEtag());
            return copyOnWriteLocked(resource, current, author, excludedCopies, preflight, mutation).resourceEtag();
        }
    }

    private FileMutationResult copyOnWriteLocked(ResourceDescriptor resource, FolderResourceMarker current, String author,
                                                  Set<String> excludedCopies, LimitsPreflight preflight, VersionMutation mutation) {
        String newVersionId = UUID.randomUUID().toString().replace("-", "");
        Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata = currentFileMetadata(resource, current);
        preflight.check(fileMetadata);
        Map<String, FolderResourceMarker.ResourceFileMetadata> before = new TreeMap<>(fileMetadata);
        MutationResult changed;
        String aggregateEtag;
        boolean commitAttempted = false;
        try {
            // The marker is authoritative: a provider listing can retain physically deleted files.
            for (String path : fileMetadata.keySet()) {
                if (excludedCopies.contains(path)) {
                    continue;
                }
                ResourceDescriptor source = versionFile(resource, current.getCurrentVersion(), path);
                ResourceDescriptor destination = versionFile(resource, newVersionId, path);
                if (!resourceService.copyResource(source, destination, null, false)) {
                    throw new IllegalArgumentException("Can't copy resource file: " + displayFileDescriptor(resource, path, false).getUrl());
                }
            }
            changed = mutation.apply(newVersionId, fileMetadata);
            Map<String, Object> metadata = changed.metadata() != null ? changed.metadata() : current.getMetadata();
            String prospectiveEtag = aggregateEtag(fileMetadata);
            commitAttempted = true;
            aggregateEtag = commitMarker(markerDescriptor(resource), resource, newVersionId, prospectiveEtag,
                    metadata, fileMetadata, current, author);
        } catch (Exception e) {
            // Once a marker write is attempted, its acknowledgement can be lost after the commit applied.
            if (!commitAttempted) {
                deleteVersion(versionFolder(resource, newVersionId));
            }
            throw e;
        }
        publishEvents(resource, ResourceEvent.Action.UPDATE, aggregateEtag, before, fileMetadata);
        deleteVersion(versionFolder(resource, current.getCurrentVersion()));
        FileMetadata response = changed.file() == null ? null : projectFileMetadata(resource, aggregateEtag, changed.file());
        return new FileMutationResult(response, aggregateEtag);
    }

    private record MutationResult(@Nullable Map<String, Object> metadata, @Nullable FileMetadata file) {
    }

    @FunctionalInterface
    private interface LimitsPreflight {
        void check(Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata);
    }

    @FunctionalInterface
    private interface VersionMutation {
        MutationResult apply(String newVersionId, Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata);
    }

    /**
     * Per-file metadata map of the current version. Reconstructed from per-file blob metadata for legacy
     * markers that predate the stored map (still no file content is read).
     */
    private Map<String, FolderResourceMarker.ResourceFileMetadata> currentFileMetadata(
            ResourceDescriptor resource, FolderResourceMarker current) {
        if (current.getFileMetadata() != null) {
            return new TreeMap<>(current.getFileMetadata());
        }
        Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata = new TreeMap<>();
        ResourceDescriptor versionFolder = versionFolder(resource, current.getCurrentVersion());
        for (ResourceDescriptor file : listVersionFiles(versionFolder)) {
            ResourceItemMetadata meta = resourceService.getResourceMetadata(file);
            if (meta != null) {
                String relativePath = versionFolder.getRelativePath(file);
                long size = meta instanceof FileMetadata fileMeta ? fileMeta.getContentLength() : 0L;
                fileMetadata.put(relativePath, new FolderResourceMarker.ResourceFileMetadata(size, meta.getEtag(),
                        meta.getCreatedAt(), meta.getUpdatedAt(), meta.getAuthor()));
            }
        }
        return fileMetadata;
    }

    /**
     * Per-file metadata of the active version of {@code existing}, or an empty map if there is none.
     */
    private Map<String, FolderResourceMarker.ResourceFileMetadata> activeFileMetadata(
            ResourceDescriptor resource, @Nullable FolderResourceMarker existing) {
        return isActive(existing) ? currentFileMetadata(resource, existing) : Map.of();
    }

    /**
     * Publishes events for the logical URLs of a committed change: one for the resource and one for every file
     * that was created, changed (by etag) or removed. Best effort: the change is already committed.
     */
    private void publishEvents(ResourceDescriptor resource, ResourceEvent.Action action, @Nullable String etag,
                               Map<String, FolderResourceMarker.ResourceFileMetadata> before,
                               Map<String, FolderResourceMarker.ResourceFileMetadata> after) {
        long timestamp = System.currentTimeMillis();
        try {
            resourceService.publishLogicalEvent(resource, action, timestamp, etag);
            for (Map.Entry<String, FolderResourceMarker.ResourceFileMetadata> entry : after.entrySet()) {
                FolderResourceMarker.ResourceFileMetadata old = before.get(entry.getKey());
                String fileEtag = entry.getValue().getEtag();
                if (old == null) {
                    publishFileEvent(resource, entry.getKey(), ResourceEvent.Action.CREATE, timestamp, fileEtag);
                } else if (!Objects.equals(old.getEtag(), fileEtag)) {
                    publishFileEvent(resource, entry.getKey(), ResourceEvent.Action.UPDATE, timestamp, fileEtag);
                }
            }
            for (String path : before.keySet()) {
                if (!after.containsKey(path)) {
                    publishFileEvent(resource, path, ResourceEvent.Action.DELETE, timestamp, null);
                }
            }
        } catch (Exception e) {
            log.warn("Failed to publish events for resource: {}", resource.getUrl(), e);
        }
    }

    private void publishFileEvent(ResourceDescriptor resource, String relativePath, ResourceEvent.Action action,
                                  long timestamp, @Nullable String etag) {
        resourceService.publishLogicalEvent(displayFileDescriptor(resource, relativePath, false), action, timestamp, etag);
    }

    private String commitMarker(ResourceDescriptor marker, ResourceDescriptor resource, String versionId,
                                String aggregateEtag, Map<String, Object> metadata,
                                Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata,
                                @Nullable FolderResourceMarker existing, String author) {
        long now = System.currentTimeMillis();
        FolderResourceMarker document = new FolderResourceMarker();
        document.setType(resource.getType().group());
        document.setSchemaVersion(SCHEMA_VERSION);
        document.setState(STATE_ACTIVE);
        document.setCurrentVersion(versionId);
        document.setEtag(aggregateEtag);
        document.setFileMetadata(fileMetadata);
        document.setCreatedAt(existing == null ? now : existing.getCreatedAt());
        document.setUpdatedAt(now);
        document.setAuthor(author);
        document.setMetadata(metadata);

        String json = Objects.requireNonNull(ProxyUtil.convertToString(document));
        resourceService.putResource(marker, json, EtagHeader.ANY, author, false);
        return aggregateEtag;
    }

    /**
     * Writes a sweep-enumeration reference pointer for a newly created resource, before the marker commits
     * (crash-safe: a resource can never exist without a reference). Written via a plain {@link BlobStorage}
     * call, not through {@link ResourceService}, exactly like the existing {@code .dial-tmp} bookkeeping.
     */
    private void writeReference(ResourceDescriptor resource) {
        String refId = UUID.randomUUID().toString().replace("-", "");
        String path = COMPLEX_RESOURCE_REFS_FOLDER + ResourceDescriptor.PATH_SEPARATOR + refId + ".json";
        String json = Objects.requireNonNull(ProxyUtil.convertToString(new ComplexResourceRef(resource.getUrl())));
        blobStorage.store(path, "application/json", null, Map.of(), json.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Aggregate etag derived from the per-file etags (relative path -> etag), sorted by path so the result
     * is deterministic regardless of insertion order.
     */
    private static String aggregateEtag(Map<String, FolderResourceMarker.ResourceFileMetadata> fileMetadata) {
        EtagBuilder builder = new EtagBuilder();
        for (Map.Entry<String, FolderResourceMarker.ResourceFileMetadata> entry : new TreeMap<>(fileMetadata).entrySet()) {
            builder.append(entry.getKey().getBytes(StandardCharsets.UTF_8))
                    .append(entry.getValue().getEtag().getBytes(StandardCharsets.UTF_8));
        }
        return builder.build();
    }

    /**
     * Returns the {@code .dial-resource} marker of the resource, or {@code null} if it does not exist
     * or is in the {@code deleting} state (treated as absent).
     */
    public FolderResourceMarker getMarker(ResourceDescriptor resource) {
        FolderResourceMarker marker = readMarker(markerDescriptor(resource), true);
        if (!isActive(marker)) {
            return null;
        }
        return marker;
    }

    /**
     * Loads the active {@code .dial-resource} markers of the resources in Redis batches, keyed by resource URL.
     * A resource without an active marker is omitted.
     */
    public Map<String, FolderResourceMarker> loadMarkers(List<ResourceDescriptor> resources) {
        Map<String, String> resourceUrlByMarkerUrl = new HashMap<>();
        List<ResourceItemMetadata> markers = new ArrayList<>();
        for (ResourceDescriptor resource : resources) {
            ResourceDescriptor marker = markerDescriptor(resource);
            resourceUrlByMarkerUrl.put(marker.getUrl(), resource.getUrl());
            markers.add(new ResourceItemMetadata(marker));
        }
        List<Pair<ResourceItemMetadata, String>> loaded = new ArrayList<>();
        resourceService.load(markers, loaded);
        Map<String, FolderResourceMarker> markersByResourceUrl = new HashMap<>();
        for (Pair<ResourceItemMetadata, String> entry : loaded) {
            FolderResourceMarker marker = ProxyUtil.convertToObject(entry.getRight(), FolderResourceMarker.class);
            if (isActive(marker)) {
                markersByResourceUrl.put(resourceUrlByMarkerUrl.get(entry.getLeft().getUrl()), marker);
            }
        }
        return markersByResourceUrl;
    }

    /**
     * Checks whether the given complex resource (e.g. a {@code SKILL}) exists, i.e. has an
     * active {@code .dial-resource} marker. Complex resources have no blob at their bare URL
     * key, so this must be used instead of a plain blob/Redis existence check.
     */
    public boolean hasResource(ResourceDescriptor resource) {
        return getMarker(resource) != null;
    }

    /**
     * Resolves the {@code .dial-resource} marker for a whole-resource GET. Returns {@code null} if the path
     * is absent or in the {@code deleting} state (→ 404), or throws {@code 400} if the path is a DIAL folder
     * (clients must use the metadata listing for folders).
     */
    public FolderResourceMarker getResourceMarkerOrRejectFolder(ResourceDescriptor resource) {
        FolderResourceMarker marker = readMarker(markerDescriptor(resource), false);
        if (isActive(marker)) {
            return marker;
        }
        if (isActive(readMarker(folderMarkerDescriptor(resource), false))) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Path is a folder; use metadata listing: " + resource.getUrl());
        }
        return null;
    }

    /**
     * Creates a DIAL grouping folder ({@code .dial-folder} marker) under the bucket lock. Enforces the
     * structural invariants (auto-vivifying intermediate folders), then rejects if a resource or folder
     * already exists at the target. Returns the folder's synthetic etag.
     */
    public String createFolder(ResourceDescriptor resource, String author) {
        String name = resource.getName();
        if (name == null) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Folder name is missing");
        }
        if (RESERVED_NAMES.contains(name)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Reserved folder name: " + name);
        }
        return lockService.underBucketLock(resource.getBucketLocation(), () -> {
            ensureStructuralPath(resource, ResourceKind.FOLDER, author);
            return commitFolderMarker(resource, author);
        });
    }

    /**
     * Deletes a DIAL grouping folder under the bucket lock, but only if it is empty (no active child
     * markers). Emptiness is not auto-cascaded. The tombstone marker write is the linearization point,
     * mirroring whole-resource delete.
     *
     * @throws HttpException NOT_FOUND if the folder is absent/deleting, PRECONDITION_FAILED on If-Match
     *                       mismatch, CONFLICT if the folder is not empty
     */
    public void deleteFolder(ResourceDescriptor resource, EtagHeader etag) {
        ResourceDescriptor marker = folderMarkerDescriptor(resource);
        lockService.underBucketLock(resource.getBucketLocation(), () -> {
            FolderResourceMarker current = readMarker(marker, false);
            if (!isActive(current)) {
                throw new HttpException(HttpStatus.NOT_FOUND, "Folder not found: " + resource.getUrl());
            }
            etag.validate(current.getEtag());
            if (!isEmptyFolder(resource)) {
                throw new HttpException(HttpStatus.CONFLICT, "Folder is not empty: " + resource.getUrl());
            }
            resourceService.deleteResource(marker, EtagHeader.ANY);
            return null;
        });
    }

    /**
     * Deletes the grouping folder and every grouping folder below it, deepest first, for a caller that already
     * holds the folder's bucket lock. A resource in the {@code deleting} state doesn't count, as in
     * {@link #deleteFolder}; the sweep still reclaims it. Folders that don't exist are skipped.
     *
     * @throws HttpException CONFLICT if any folder below holds an active resource
     */
    public void deleteFoldersLocked(ResourceDescriptor folder) {
        List<ResourceDescriptor> folders = new ArrayList<>();
        String token = null;
        do {
            ResourceFolderMetadata page = listChildren(folder, token, PAGE_SIZE, true);
            if (page == null) {
                break;
            }
            for (MetadataBase item : page.getItems()) {
                if (item.getNodeType() != NodeType.FOLDER) {
                    throw new HttpException(HttpStatus.CONFLICT, "Folder is not empty: " + folder.getUrl());
                }
                folders.add(item.getDescriptor());
            }
            token = page.getNextToken();
        } while (token != null);

        folders.sort(Comparator.comparingInt((ResourceDescriptor child) -> child.getParentFolders().size()).reversed());
        folders.add(folder);
        for (ResourceDescriptor child : folders) {
            ResourceDescriptor marker = folderMarkerDescriptor(child);
            if (isActive(readMarker(marker, false))) {
                resourceService.deleteResource(marker, EtagHeader.ANY);
            }
        }
    }

    /**
     * Resolves metadata for the v2 metadata route's target path. If the path is itself an active DIAL
     * resource (a skill), returns its metadata as a single {@code ITEM}; otherwise treats it as a grouping
     * level and lists its children via {@link #listChildren}.
     */
    public MetadataBase getMetadata(ResourceDescriptor resource, String token, int limit, boolean recursive) {
        FolderResourceMarker marker = getMarker(resource);
        if (marker != null) {
            return itemMetadata(resource, marker);
        }
        return listChildren(asFolder(resource), token, limit, recursive);
    }

    // The v2 metadata route's target path may be requested without a trailing slash regardless of
    // whether it names an item or a grouping folder, since the caller can't know which it is in advance.
    // Once getMarker rules out an item, the resource must be folder-shaped for listChildren.
    private static ResourceDescriptor asFolder(ResourceDescriptor resource) {
        return resource.isFolder() ? resource
                : new ResourceDescriptor(resource.getType(), resource.getName(), resource.getParentFolders(),
                        resource.getBucketName(), resource.getBucketLocation(), true);
    }

    private static ResourceItemMetadata itemMetadata(ResourceDescriptor resource, FolderResourceMarker marker) {
        ComplexResourceItemMetadata metadata = new ComplexResourceItemMetadata(resource);
        metadata.setCreatedAt(marker.getCreatedAt());
        metadata.setUpdatedAt(marker.getUpdatedAt());
        metadata.setEtag(marker.getEtag());
        metadata.setAuthor(marker.getAuthor());
        metadata.setAttributes(marker.getMetadata());
        return metadata;
    }

    /**
     * Lists DIAL resources and grouping folders at a grouping level. A node is classified by the presence
     * of its marker file ({@code .dial-resource} → {@code ITEM}, {@code .dial-folder} → {@code FOLDER}).
     * A {@code .dial-resource} marker is additionally read to exclude a tombstoned ({@code deleting})
     * resource: since the sweep (not this request path) reclaims it, its marker file can otherwise outlive
     * the DELETE response. Files that live inside a resource are excluded, so only resource/folder nodes
     * are returned.
     *
     * <p>When {@code recursive} is {@code true} the whole subtree is walked (as in the v1 metadata API);
     * otherwise only immediate children are returned. Pagination reuses the blob continuation token, so a
     * page may contain fewer nodes than {@code limit}.
     */
    public ResourceFolderMetadata listChildren(ResourceDescriptor groupingFolder, String token, int limit, boolean recursive) {
        // Always list recursively at the blob level: the marker files are the only signal of a DIAL node, and
        // they live one level below their node. The `recursive` flag then only controls the depth of nodes we
        // keep. Non-marker entries (resource files, version files) are excluded, so only nodes are returned.
        ResourceFolderMetadata raw = resourceService.getFolderMetadata(groupingFolder, token, limit, true);
        if (raw == null) {
            return null;
        }
        List<MetadataBase> items = new ArrayList<>();
        for (MetadataBase item : raw.getItems()) {
            NodeType nodeType = markerNodeType(item.getDescriptor().getName());
            if (nodeType == null) {
                // A resource file (or version file), not a marker -> excluded.
                continue;
            }
            String relativePath = groupingFolder.getRelativePath(item.getDescriptor());
            String[] segments = relativePath.split(ResourceDescriptor.PATH_SEPARATOR);
            // The grouping folder's own marker (no parent segment) is the listed folder itself, not a child.
            if (segments.length < 2) {
                continue;
            }
            // Non-recursive: keep only immediate children (node directly under the grouping folder).
            if (!recursive && segments.length > 2) {
                continue;
            }
            // "v" can only be a version prefix (it is a reserved name), so a "v" segment means the marker
            // lives inside a resource's version tree and does not denote a nested node.
            if (isInsideVersionTree(relativePath)) {
                continue;
            }
            // A folder marker has no tombstone lifecycle, but a resource marker does: its file can still
            // exist in a `deleting` state until the sweep reclaims it, so presence alone isn't enough.
            FolderResourceMarker itemMarker = nodeType == NodeType.ITEM ? readMarker(item.getDescriptor(), false) : null;
            if (nodeType == NodeType.ITEM && !isActive(itemMarker)) {
                continue;
            }
            items.add(nodeMetadata(item.getDescriptor().getParent(), nodeType, (ResourceItemMetadata) item, itemMarker));
        }
        return new ResourceFolderMetadata(groupingFolder, items, raw.getNextToken());
    }

    /** Returns a file's metadata, or a page of an in-resource folder, from the cached marker without the marker lock. */
    public MetadataBase getFileMetadata(ResourceDescriptor resource, String relativePath, String token, int limit, boolean recursive) {
        FolderResourceMarker current = getMarker(resource);
        if (current == null) {
            return null;
        }
        if (!relativePath.isEmpty() && !relativePath.endsWith(ResourceDescriptor.PATH_SEPARATOR)) {
            return readFileMetadata(resource, current, normalizePath(relativePath));
        }
        return listFileNodes(resource, current, relativePath, token, limit, recursive);
    }

    private MetadataBase listFileNodes(ResourceDescriptor resource, FolderResourceMarker current, String relativePath,
                                       String token, int limit, boolean recursive) {
        boolean rootFolder = relativePath.isEmpty();
        Map<String, FolderResourceMarker.ResourceFileMetadata> files = currentFileMetadata(resource, current);
        TreeMap<String, Boolean> nodesByPath = new TreeMap<>();
        for (String path : files.keySet()) {
            if (!path.startsWith(relativePath)) {
                continue;
            }
            String remainder = path.substring(relativePath.length());
            int separator = remainder.indexOf(ResourceDescriptor.PATH_SEPARATOR);
            boolean folder = !recursive && separator >= 0;
            String nodePath = folder ? relativePath + remainder.substring(0, separator + 1) : path;
            nodesByPath.put(nodePath, folder);
        }
        if (!rootFolder && nodesByPath.isEmpty()) {
            return null;
        }
        ResourceDescriptor logicalFolder = rootFolder ? filesListingFolder(resource) : displayFileDescriptor(resource, relativePath, true);
        String binding = logicalFolder.getUrl() + "\n" + recursive + "\n";
        // The cursor is the last returned path; the listing resumes after it even if that path is gone. An empty cursor
        // starts at the first node, so an empty page (limit 0) still continues where it began.
        String last = token == null ? "" : decodeCursor(token, binding);
        SortedMap<String, Boolean> remaining = nodesByPath.tailMap(last, false);
        List<MetadataBase> items = new ArrayList<>();
        for (Map.Entry<String, Boolean> entry : remaining.entrySet()) {
            if (items.size() == limit) {
                break;
            }
            String path = entry.getKey();
            if (entry.getValue()) {
                items.add(new ResourceFolderMetadata(displayFileDescriptor(resource, path, true)));
            } else {
                FileMetadata file = readFileMetadata(resource, current, path);
                if (file == null) {
                    // The marker lists the file but its metadata is gone, e.g. a writer replaced the read version.
                    throw new HttpException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "Metadata unavailable for resource file: " + displayFileDescriptor(resource, path, false).getUrl());
                }
                items.add(file);
            }
            last = path;
        }
        String nextToken = nodesByPath.higherKey(last) != null
                ? Base58.encode((binding + last).getBytes(StandardCharsets.UTF_8)) : null;
        return new ResourceFolderMetadata(logicalFolder, items, nextToken);
    }

    private static String decodeCursor(String token, String binding) {
        String cursor;
        try {
            cursor = new String(Base58.decode(token), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid file listing token");
        }
        if (!cursor.startsWith(binding)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid file listing token");
        }
        return cursor.substring(binding.length());
    }

    private static FileMetadata projectFileMetadata(ResourceDescriptor resource, String resourceEtag, FileMetadata source) {
        ResourceDescriptor physical = source.getDescriptor();
        List<String> path = new ArrayList<>(physical.getParentFolders().subList(resource.getParentFolders().size() + 3,
                physical.getParentFolders().size()));
        path.add(physical.getName());
        ResourceDescriptor logical = displayFileDescriptor(resource, String.join(ResourceDescriptor.PATH_SEPARATOR, path), false);
        FileMetadata metadata = new FileMetadata(logical, source.getContentLength(), source.getContentType());
        metadata.setEtag(source.getEtag());
        metadata.setCreatedAt(source.getCreatedAt());
        metadata.setUpdatedAt(source.getUpdatedAt());
        metadata.setAuthor(source.getAuthor());
        metadata.setResource(new FileMetadata.ResourceReference(resource.getUrl(), resourceEtag));
        return metadata;
    }

    /**
     * Lists the files of a skill's current version (optionally under {@code subPath}), presented under the
     * clean {@code .../files/} url with the internal {@code v/{versionId}/} prefix hidden. Honors
     * {@code recursive} as in the v1 metadata API. Returns {@code null} if the resource is absent or in the
     * {@code deleting} state (→ 404).
     */
    public ResourceFolderMetadata listFiles(ResourceDescriptor resource, String subPath, String token, int limit, boolean recursive) {
        FolderResourceMarker marker = getMarker(resource);
        if (marker == null) {
            return null;
        }
        ResourceDescriptor versionFolder = versionFolder(resource, marker.getCurrentVersion());
        ResourceDescriptor listFolder = StringUtils.isBlank(subPath)
                ? versionFolder
                : subFolder(versionFolder, subPath);
        ResourceFolderMetadata raw = resourceService.getFolderMetadata(listFolder, token, limit, recursive);
        if (raw == null) {
            return new ResourceFolderMetadata(filesListingFolder(resource), List.of(), null);
        }
        List<MetadataBase> items = new ArrayList<>();
        for (MetadataBase item : raw.getItems()) {
            boolean folder = item.getNodeType() == NodeType.FOLDER;
            String relativePath = versionFolder.getRelativePath(item.getDescriptor());
            ResourceDescriptor descriptor = displayFileDescriptor(resource, relativePath, folder);
            if (folder) {
                items.add(new ResourceFolderMetadata(descriptor));
                continue;
            }
            ResourceItemMetadata file = new ResourceItemMetadata(descriptor);
            if (item instanceof ResourceItemMetadata source) {
                file.setEtag(source.getEtag());
                file.setCreatedAt(source.getCreatedAt());
                file.setUpdatedAt(source.getUpdatedAt());
                file.setAuthor(source.getAuthor());
            }
            overlayStored(file, storedFile(marker, relativePath));
            items.add(file);
        }
        return new ResourceFolderMetadata(filesListingFolder(resource), items, raw.getNextToken());
    }

    /**
     * Walks the ancestor prefixes of {@code target} under the bucket lock. A DIAL resource ancestor is
     * rejected (a resource must never live inside another resource); a markerless ancestor is auto-vivified
     * as a {@code .dial-folder}; an existing folder ancestor is left as-is. Then enforces the target
     * collision rules for {@code kind}.
     */
    private void ensureStructuralPath(ResourceDescriptor target, ResourceKind kind, String author) {
        if (kind == ResourceKind.RESOURCE) {
            pathCheck.accept(target);
        }
        List<String> parents = target.getParentFolders();
        for (int depth = 1; depth <= parents.size(); depth++) {
            ResourceDescriptor ancestor = ancestorDescriptor(target, depth);
            if (RESERVED_NAMES.contains(ancestor.getName())) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "Reserved folder name: " + ancestor.getName());
            }
            NodeClass ancestorKind = classify(ancestor);
            if (ancestorKind == NodeClass.RESOURCE) {
                throw new HttpException(HttpStatus.BAD_REQUEST,
                        "Cannot create inside a DIAL resource: " + ancestor.getUrl());
            }
            if (ancestorKind == NodeClass.NONE) {
                // Markerless prefix: auto-vivify a grouping folder. An existing folder is left as-is.
                commitFolderMarker(ancestor, author);
            }
        }

        NodeClass targetKind = classify(target);
        if (kind == ResourceKind.FOLDER) {
            if (targetKind == NodeClass.FOLDER) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "Folder already exists: " + target.getUrl());
            }
            if (targetKind == NodeClass.RESOURCE) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "A resource already exists at this path: " + target.getUrl());
            }
        } else if (targetKind == NodeClass.FOLDER) {
            // An existing .dial-resource at the target is a normal new version (guarded by If-Match).
            throw new HttpException(HttpStatus.BAD_REQUEST, "A folder already exists at this path: " + target.getUrl());
        }
    }

    private boolean isEmptyFolder(ResourceDescriptor folder) {
        String token = null;
        do {
            ResourceFolderMetadata page = resourceService.getFolderMetadata(folder, token, PAGE_SIZE, false);
            if (page == null) {
                return true;
            }
            for (MetadataBase item : page.getItems()) {
                if (item.getNodeType() != NodeType.FOLDER) {
                    continue;
                }
                ResourceDescriptor child = folder.resolveByUrl(item.getUrl());
                if (RESERVED_NAMES.contains(child.getName())) {
                    continue;
                }
                if (classify(child) != NodeClass.NONE) {
                    return false;
                }
            }
            token = page.getNextToken();
        } while (token != null);
        return true;
    }

    private String commitFolderMarker(ResourceDescriptor resource, String author) {
        ResourceDescriptor marker = folderMarkerDescriptor(resource);
        FolderResourceMarker existing = readMarker(marker, false);
        long now = System.currentTimeMillis();
        FolderResourceMarker document = new FolderResourceMarker();
        document.setType(FOLDER_TYPE);
        document.setSchemaVersion(SCHEMA_VERSION);
        document.setState(STATE_ACTIVE);
        // A folder has no file content, so synthesize an etag to support If-Match on folder delete.
        document.setEtag(EtagBuilder.generateEtag(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)));
        document.setCreatedAt(existing == null ? now : existing.getCreatedAt());
        document.setUpdatedAt(now);
        document.setAuthor(author);
        resourceService.putResource(marker, Objects.requireNonNull(ProxyUtil.convertToString(document)),
                EtagHeader.ANY, author);
        return document.getEtag();
    }

    /**
     * Builds a listing item for a DIAL node from its marker blob's listing metadata ({@code blobMetadata}:
     * author and timestamps) and, for an {@code ITEM}, the marker document: its timestamps and its
     * manifest-derived attributes (e.g. a skill's name/description/version). The document's timestamps are
     * taken over the blob's: a write updates the document in Redis at once, while the blob's own metadata only
     * catches up on the next sync. A document written before markers carried timestamps falls back to the blob's.
     * The {@code nodeType} ({@code ITEM} for a resource, {@code FOLDER} for a grouping folder) already
     * conveys the kind. The aggregate etag is not included: it lives inside the marker and is available
     * via a whole-resource GET.
     */
    private static ResourceItemMetadata nodeMetadata(ResourceDescriptor node, NodeType nodeType, ResourceItemMetadata blobMetadata,
            @Nullable FolderResourceMarker marker) {
        Map<String, Object> attributes = null;
        Long createdAt = blobMetadata.getCreatedAt();
        Long updatedAt = blobMetadata.getUpdatedAt();
        if (marker != null) {
            attributes = marker.getMetadata();
            createdAt = ObjectUtils.firstNonNull(marker.getCreatedAt(), createdAt);
            updatedAt = ObjectUtils.firstNonNull(marker.getUpdatedAt(), updatedAt);
        }
        ResourceItemMetadata metadata = attributes == null
                ? new ResourceItemMetadata(node)
                : new ComplexResourceItemMetadata(node).setAttributes(attributes);
        metadata.setNodeType(nodeType);
        metadata.setCreatedAt(createdAt);
        metadata.setUpdatedAt(updatedAt);
        metadata.setAuthor(blobMetadata.getAuthor());
        return metadata;
    }

    // A DIAL resource is reported as an ITEM (a whole resource addressed as a unit), a DIAL grouping folder
    // as a FOLDER. Returns null for any non-marker entry (a plain file inside a resource).
    @Nullable
    private static NodeType markerNodeType(String name) {
        if (MARKER_NAME.equals(name)) {
            return NodeType.ITEM;
        }
        if (FOLDER_MARKER_NAME.equals(name)) {
            return NodeType.FOLDER;
        }
        return null;
    }

    private static boolean isInsideVersionTree(String relativeMarkerPath) {
        String[] segments = relativeMarkerPath.split(ResourceDescriptor.PATH_SEPARATOR);
        // The last segment is the marker filename; a "v" among the parents is a version prefix.
        for (int i = 0; i < segments.length - 1; i++) {
            if (VERSION_PREFIX.equals(segments[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Probes a node for its marker (reading the marker to honor its lifecycle state): an active
     * {@code .dial-resource} is a DIAL resource, otherwise an active {@code .dial-folder} is a DIAL folder,
     * otherwise it is a plain (markerless) folder. A {@code deleting} marker counts as absent. Used by the
     * structural invariant walk and folder-emptiness check, where {@code deleting} must be treated as absent.
     */
    private NodeClass classify(ResourceDescriptor node) {
        if (isActive(readMarker(markerDescriptor(node), false))) {
            return NodeClass.RESOURCE;
        }
        if (isActive(readMarker(folderMarkerDescriptor(node), false))) {
            return NodeClass.FOLDER;
        }
        return NodeClass.NONE;
    }

    private enum ResourceKind {
        RESOURCE, FOLDER
    }

    private enum NodeClass {
        RESOURCE, FOLDER, NONE
    }

    /**
     * Tombstones the resource by flipping the {@code .dial-resource} marker to {@code state: deleting} and
     * stamping {@code deletedAt}. The version tree, the marker file itself and its
     * {@code complex_resource_refs} pointer are <b>not</b> touched here: they are reclaimed later, once
     * {@code gracePeriod} has elapsed, by {@code ComplexResourceSweepService} via
     * {@link #reclaimDeletingResource}.
     *
     * <p>The tombstone write (via {@link ResourceService#computeResource}) is the linearization point:
     * once committed, all read paths return 404 even if the version tree still physically exists. This
     * resource-level lock (held internally by {@code computeResource}) is the only locking done here;
     * bucket-level locking and invitation/share cleanup are the caller's responsibility (see
     * {@code ResourceOperationService#deleteResource}).
     *
     * @throws HttpException NOT_FOUND if the resource does not exist or is already {@code deleting};
     *                       PRECONDITION_FAILED if the {@code If-Match} header does not match
     */
    public void delete(ResourceDescriptor resource, EtagHeader etag) {
        ResourceDescriptor marker = markerDescriptor(resource);

        // The events are published under the resource lock, like the other commit points, so a concurrent
        // re-create of the resource cannot publish its CREATE before this DELETE.
        try (LockService.Lock ignore = resourceService.lockResource(marker)) {
            FolderResourceMarker current = readMarker(marker, false);
            if (!isActive(current)) {
                throw new HttpException(HttpStatus.NOT_FOUND, "Resource not found: " + resource.getUrl());
            }
            etag.validate(current.getEtag());

            Map<String, FolderResourceMarker.ResourceFileMetadata> deletedFiles =
                    current.getFileMetadata() == null ? Map.of() : new TreeMap<>(current.getFileMetadata());
            current.setState(STATE_DELETING);
            current.setDeletedAt(System.currentTimeMillis());
            resourceService.putResource(marker, Objects.requireNonNull(ProxyUtil.convertToString(current)),
                    EtagHeader.ANY, null, false);
            publishEvents(resource, ResourceEvent.Action.DELETE, null, deletedFiles, Map.of());
        }
    }

    /**
     * Reads the {@code .dial-resource} marker as-is, including a {@code deleting} state (unlike
     * {@link #getMarker}, which treats it as absent). Package-visible: called only by
     * {@code ComplexResourceSweepService} to decide how to treat a reference during the sweep.
     */
    @Nullable
    FolderResourceMarker readMarkerForSweep(ResourceDescriptor resource) {
        return readMarker(markerDescriptor(resource), false);
    }

    /**
     * Reclaims a {@code deleting} resource: deletes its version tree and the marker itself, once
     * {@code gracePeriodMs} has elapsed since the marker was tombstoned. Package-visible: called only by
     * {@code ComplexResourceSweepService}, after the marker has been reclaimed the caller deletes the
     * reference.
     *
     * @return {@code true} if the resource was reclaimed; {@code false} if the marker has since become
     *         {@code active} again (a recreate raced ahead of the sweep) or is still inside the grace window
     *         (the caller should retry on a later pass)
     */
    boolean reclaimDeletingResource(ResourceDescriptor resource, long gracePeriodMs) {
        ResourceDescriptor marker = markerDescriptor(resource);
        try (LockService.Lock lock = resourceService.tryLockResource(marker)) {
            if (lock == null) {
                log.warn("Lock is not acquired to delete inactive resource {}", resource.getDecodedUrl());
                return false;
            }
            FolderResourceMarker current = readMarker(marker, false);
            if (current == null || !STATE_DELETING.equals(current.getState())) {
                return false;
            }
            long deletedAt = current.getDeletedAt() == null ? 0L : current.getDeletedAt();
            if (System.currentTimeMillis() - deletedAt < gracePeriodMs) {
                return false;
            }
            deleteVersion(versionFolder(resource, current.getCurrentVersion()));
            // Already holding the marker's resource lock (acquired above); deleteResource must not
            // re-acquire it itself, or it deadlocks against the outstanding lock.
            resourceService.deleteResource(marker, EtagHeader.ANY, false);
            return true;
        }
    }

    /**
     * GCs {@code v/{versionId}} siblings of an {@code active} resource other than its current version, once
     * {@code gracePeriodMs} has elapsed since the marker was last updated. Safety net for {@code copyOnWrite}'s
     * inline old-version delete when that previously failed. Package-visible: called only by
     * {@code ComplexResourceSweepService}.
     *
     * @return {@code true} if any orphan version was GC'd
     */
    boolean gcObsoleteVersions(ResourceDescriptor resource, long gracePeriodMs) {
        ResourceDescriptor marker = markerDescriptor(resource);
        try (LockService.Lock lock = resourceService.tryLockResource(marker)) {
            if (lock == null) {
                return false;
            }
            FolderResourceMarker current = readMarker(marker, false);
            if (!isActive(current)) {
                return false;
            }
            long updatedAt = current.getUpdatedAt() == null ? 0L : current.getUpdatedAt();
            if (System.currentTimeMillis() - updatedAt < gracePeriodMs) {
                return false;
            }
            String currentVersion = current.getCurrentVersion();
            ResourceDescriptor versionsFolder = versionsFolder(resource);
            boolean gced = false;
            String token = null;
            do {
                ResourceFolderMetadata page = resourceService.getFolderMetadata(versionsFolder, token, PAGE_SIZE, false);
                if (page == null) {
                    break;
                }
                for (MetadataBase item : page.getItems()) {
                    if (item.getNodeType() != NodeType.FOLDER) {
                        continue;
                    }
                    ResourceDescriptor obsoleteVersion = versionsFolder.resolveByUrl(item.getUrl());
                    if (!obsoleteVersion.getName().equals(currentVersion)) {
                        deleteVersion(obsoleteVersion);
                        gced = true;
                    }
                }
                token = page.getNextToken();
            } while (token != null);
            return gced;
        }
    }

    @SneakyThrows
    public Buffer downloadArchive(ResourceDescriptor resource, String version) {
        ResourceDescriptor versionFolder = versionFolder(resource, version);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(archive)) {
            for (ResourceDescriptor file : listVersionFiles(versionFolder)) {
                try (ResourceService.ResourceStream resourceStream = resourceService.getResourceStream(file, EtagHeader.ANY)) {
                    if (resourceStream == null) {
                        continue;
                    }
                    zip.putNextEntry(new ZipEntry(versionFolder.getRelativePath(file)));
                    try (InputStream input = resourceStream.inputStream()) {
                        input.transferTo(zip);
                    }
                    zip.closeEntry();
                }
            }
        }
        return Buffer.buffer(archive.toByteArray());
    }

    private List<ResourceDescriptor> listVersionFiles(ResourceDescriptor versionFolder) {
        List<ResourceDescriptor> files = new ArrayList<>();
        String token = null;
        do {
            ResourceFolderMetadata folder = resourceService.getFolderMetadata(versionFolder, token, PAGE_SIZE, true);
            if (folder == null) {
                break;
            }
            for (MetadataBase item : folder.getItems()) {
                files.add(item.getDescriptor());
            }
            token = folder.getNextToken();
        } while (token != null);
        return files;
    }

    private void deleteVersion(ResourceDescriptor versionFolder) {
        try {
            for (ResourceDescriptor file : listVersionFiles(versionFolder)) {
                resourceService.deleteResource(file, EtagHeader.ANY);
            }
        } catch (Exception e) {
            log.warn("Failed to clean up version: {}", versionFolder.getUrl(), e);
        }
    }

    private String readAggregateEtag(ResourceDescriptor marker) {
        FolderResourceMarker document = readMarker(marker, false);
        return isActive(document) ? document.getEtag() : null;
    }

    private FolderResourceMarker readMarker(ResourceDescriptor marker, boolean lock) {
        String json = resourceService.getResource(marker, EtagHeader.ANY, lock);
        if (json == null) {
            return null;
        }
        return ProxyUtil.convertToObject(json, FolderResourceMarker.class);
    }

    /** The resource's marker record; its lock guards the explicitly Locked file APIs. */
    public static ResourceDescriptor markerDescriptor(ResourceDescriptor resource) {
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        return new ResourceDescriptor(resource.getType(), MARKER_NAME, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), false);
    }

    private static ResourceDescriptor folderMarkerDescriptor(ResourceDescriptor resource) {
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        return new ResourceDescriptor(resource.getType(), FOLDER_MARKER_NAME, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), false);
    }

    /**
     * Ancestor prefix of {@code resource} at the given depth (1-based over the parent folders). Returned as a
     * non-folder descriptor whose name is the ancestor's last segment, so marker descriptors can be built from it.
     */
    private static ResourceDescriptor ancestorDescriptor(ResourceDescriptor resource, int depth) {
        List<String> parents = resource.getParentFolders();
        List<String> ancestorParents = new ArrayList<>(parents.subList(0, depth - 1));
        return new ResourceDescriptor(resource.getType(), parents.get(depth - 1), ancestorParents,
                resource.getBucketName(), resource.getBucketLocation(), false);
    }

    /** Folder descriptor for a subfolder inside a version folder, used to scope a file listing. */
    private static ResourceDescriptor subFolder(ResourceDescriptor versionFolder, String subPath) {
        List<String> segments = Arrays.asList(StringUtils.strip(subPath, ResourceDescriptor.PATH_SEPARATOR)
                .split(ResourceDescriptor.PATH_SEPARATOR));
        if (!segments.stream().allMatch(ResourceDescriptorFactory::isValidFilename)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid path provided: " + subPath);
        }
        List<String> parentFolders = new ArrayList<>(versionFolder.getParentFolders());
        parentFolders.add(versionFolder.getName());
        parentFolders.addAll(segments.subList(0, segments.size() - 1));
        return new ResourceDescriptor(versionFolder.getType(), segments.getLast(), parentFolders,
                versionFolder.getBucketName(), versionFolder.getBucketLocation(), true);
    }

    /** Synthetic {@code .../files/} folder descriptor for a file listing response (the version prefix is hidden). */
    private static ResourceDescriptor filesListingFolder(ResourceDescriptor resource) {
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        return new ResourceDescriptor(resource.getType(), FILES_SEGMENT, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), true);
    }

    /** Synthetic descriptor under {@code .../files/} for a listed file or subfolder (relative to the version root). */
    private static ResourceDescriptor displayFileDescriptor(ResourceDescriptor resource, String relativePath, boolean isFolder) {
        List<String> segments = Arrays.asList(StringUtils.strip(relativePath, ResourceDescriptor.PATH_SEPARATOR)
                .split(ResourceDescriptor.PATH_SEPARATOR));
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        parentFolders.add(FILES_SEGMENT);
        parentFolders.addAll(segments.subList(0, segments.size() - 1));
        return new ResourceDescriptor(resource.getType(), segments.getLast(), parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), isFolder);
    }

    private static ResourceDescriptor versionFolder(ResourceDescriptor resource, String versionId) {
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        parentFolders.add(VERSION_PREFIX);
        return new ResourceDescriptor(resource.getType(), versionId, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), true);
    }

    /** Folder descriptor for the {@code v/} prefix itself, used to list all version-id siblings. */
    private static ResourceDescriptor versionsFolder(ResourceDescriptor resource) {
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        return new ResourceDescriptor(resource.getType(), VERSION_PREFIX, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), true);
    }

    private static ResourceDescriptor versionFile(ResourceDescriptor resource, String versionId, String relativePath) {
        List<String> segments = Arrays.asList(relativePath.split(ResourceDescriptor.PATH_SEPARATOR));
        List<String> parentFolders = new ArrayList<>(resource.getParentFolders());
        parentFolders.add(resource.getName());
        parentFolders.add(VERSION_PREFIX);
        parentFolders.add(versionId);
        parentFolders.addAll(segments.subList(0, segments.size() - 1));
        String name = segments.getLast();
        return new ResourceDescriptor(resource.getType(), name, parentFolders,
                resource.getBucketName(), resource.getBucketLocation(), false);
    }

    private static String normalizePath(String filename) {
        if (StringUtils.isBlank(filename)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Each part must have a filename (the relative path inside the resource)");
        }
        if (filename.contains("\\") || filename.startsWith(ResourceDescriptor.PATH_SEPARATOR)) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid file path: " + filename);
        }

        String[] segments = filename.split(ResourceDescriptor.PATH_SEPARATOR);
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new HttpException(HttpStatus.BAD_REQUEST, "Invalid file path: " + filename);
            }
        }
        if (RESERVED_SEGMENTS.contains(segments[0])) {
            throw new HttpException(HttpStatus.BAD_REQUEST, "Reserved path segment: " + segments[0]);
        }
        return filename;
    }

    private static boolean isActive(@Nullable FolderResourceMarker marker) {
        return marker != null && STATE_ACTIVE.equals(marker.getState());
    }
}
