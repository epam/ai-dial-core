package com.epam.aidial.core.server.encryption;

import java.util.Set;
import javax.annotation.Nullable;

/**
 * Stamps, in the JSON text of one function call's arguments fed chunk by chunk, the string values of the top-level
 * parameters marked encrypted, by inserting the content stamp of {@link EncryptedContentAffinityUtil} just after their
 * opening quote. The rest of the text is kept byte for byte, so the stamped deltas of a call concatenate to its
 * stamped full arguments.
 */
public final class EncryptedArgumentsStamper {

    private final JsonTopLevelStringScanner scanner = new JsonTopLevelStringScanner();
    private final Set<String> parameters;
    private final String stamp;

    public EncryptedArgumentsStamper(Set<String> parameters, String encryptedUpstreamId, String deploymentName) {
        this(parameters, EncryptedContentAffinityUtil.buildContentStamp(encryptedUpstreamId, deploymentName));
    }

    private EncryptedArgumentsStamper(Set<String> parameters, String stamp) {
        this.parameters = parameters;
        this.stamp = stamp;
    }

    /**
     * Returns a stamper with the same parameters and stamp that starts a new text.
     */
    public EncryptedArgumentsStamper restart() {
        return new EncryptedArgumentsStamper(parameters, stamp);
    }

    /**
     * Returns {@code chunk} with the stamps inserted; the next call continues where this chunk ended.
     */
    public String stamp(String chunk) {
        StringBuilder stamped = new StringBuilder(chunk.length() + stamp.length());
        int[] copied = {0};
        scanner.feed(chunk, (key, index) -> {
            if (isMarked(key)) {
                stamped.append(chunk, copied[0], index).append(stamp);
                copied[0] = index;
            }
        });
        if (stamped.isEmpty()) {
            // nothing inserted
            return chunk;
        }
        return stamped.append(chunk, copied[0], chunk.length()).toString();
    }

    private boolean isMarked(@Nullable String key) {
        if (key == null) {
            return false;
        }
        if (key.indexOf('\\') < 0) {
            return parameters.contains(key);
        }
        // a name with escapes is compared decoded; one that is not a valid JSON string matches nothing
        String decoded = JsonTopLevelStringScanner.decodeKey(key);
        return decoded != null && parameters.contains(decoded);
    }
}
