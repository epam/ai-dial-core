package com.epam.aidial.core.server.service.dependency;

import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The names that the dependency list gives a resource: its key for the log, {@code <type>:<origin>:<segment>}, and its
 * origin. A location other than {@code public/}, {@code platform/} and the file configuration is a user bucket and is reported as origin
 * {@code private}, because the list never discloses the location of a user.
 */
final class DependencyResourceNames {

    static final String PUBLIC = "public";
    static final String PLATFORM = "platform";
    static final String FILE = FileConfigEntities.BUCKET;
    static final String PRIVATE = "private";

    private DependencyResourceNames() {
    }

    /**
     * The key of a resource; the escaped path is the segment. Every byte but {@code A-Z a-z 0-9 . _ - /} is written as {@code ~} and two hex
     * digits, {@code :} included, so two resources never share a key.
     */
    static String buildKey(ResourceDescriptor descriptor) {
        return DependencyTypePolicy.resolveTypeName(DependencyTypePolicy.resolveType(descriptor)) + ":" + resolveOrigin(descriptor) + ":"
                + escapePath(resolvePath(descriptor));
    }

    /**
     * @return {@code file}, {@code platform}, {@code public}, or {@code private} for a user bucket
     */
    static String resolveOrigin(ResourceDescriptor descriptor) {
        if (FileConfigEntities.isFile(descriptor)) {
            return FILE;
        }
        String location = descriptor.getBucketLocation();
        if (ResourceDescriptor.PLATFORM_LOCATION.equals(location)) {
            return PLATFORM;
        }
        return ResourceDescriptor.PUBLIC_LOCATION.equals(location) ? PUBLIC : PRIVATE;
    }

    /** The constant in lower case with hyphens, such as {@code unresolved-short-name}. */
    static String formatReason(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * A pointer as a log record writes it. A control character or a line separator in a property name is written as {@code {U+000A}}, with its
     * own code, so that a pointer never splits a record. The answer carries the exact pointer.
     */
    static String formatPointer(String pointer) {
        StringBuilder rendered = new StringBuilder(pointer.length());
        for (int i = 0; i < pointer.length(); i++) {
            char symbol = pointer.charAt(i);
            int type = Character.getType(symbol);
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                rendered.append("{U+").append(String.format("%04X", (int) symbol)).append('}');
            } else {
                rendered.append(symbol);
            }
        }
        return rendered.toString();
    }

    private static String resolvePath(ResourceDescriptor descriptor) {
        return FileConfigEntities.isFile(descriptor) ? descriptor.getName()
                : MergedConfigStore.relativePath(descriptor.getParentPath(), descriptor.getName());
    }

    private static String escapePath(String path) {
        StringBuilder escaped = new StringBuilder();
        for (byte value : path.getBytes(StandardCharsets.UTF_8)) {
            char character = (char) (value & 0xFF);
            boolean isSafe = character >= 'a' && character <= 'z' || character >= 'A' && character <= 'Z'
                    || character >= '0' && character <= '9' || character == '.' || character == '_' || character == '-'
                    || character == '/';
            if (isSafe) {
                escaped.append(character);
            } else {
                escaped.append('~').append(String.format("%02X", value & 0xFF));
            }
        }
        return escaped.toString();
    }
}
