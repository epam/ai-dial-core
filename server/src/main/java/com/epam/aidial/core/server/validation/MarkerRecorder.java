package com.epam.aidial.core.server.validation;

import com.epam.aidial.core.server.validation.MarkerCollection.MarkerReference;
import com.networknt.schema.CollectorContext;
import com.networknt.schema.JsonNodePath;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Opt-in record of marker evaluations: registered in the {@link CollectorContext} under {@link #KEY}, so that without one the keywords record
 * nothing. The same pointer and value met twice (several {@code oneOf} branches on one location) is recorded once; the same value at two
 * pointers is two references.
 */
final class MarkerRecorder {

    static final String KEY = "marker_references";

    private final Set<MarkerReference> references = new LinkedHashSet<>();

    /** Records a marked value if a recorder is registered in the context; otherwise does nothing. */
    static void record(CollectorContext context, JsonNodePath location, String value) {
        Object recorder = context.getCollectorMap().get(KEY);
        if (recorder instanceof MarkerRecorder markerRecorder) {
            markerRecorder.references.add(new MarkerReference(toPointer(location), value));
        }
    }

    List<MarkerReference> listReferences() {
        return new ArrayList<>(references);
    }

    /**
     * Converts a library location to an exact RFC 6901 pointer: {@code ~} becomes {@code ~0} and {@code /} becomes {@code ~1}, and no other
     * character is changed, so a client can resolve it. A caller that writes a pointer to a log renders it first, because a control character in
     * a property name would split the record. The library's own rendering ({@code $.a[0]}) is not a pointer. The root is the empty pointer.
     */
    static String toPointer(JsonNodePath location) {
        StringBuilder pointer = new StringBuilder();
        for (int i = 0; i < location.getNameCount(); i++) {
            String segment = String.valueOf(location.getElement(i));
            pointer.append('/').append(segment.replace("~", "~0").replace("/", "~1"));
        }
        return pointer.toString();
    }
}
