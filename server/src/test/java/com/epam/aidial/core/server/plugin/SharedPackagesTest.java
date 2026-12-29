package com.epam.aidial.core.server.plugin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The samples are shared with the BOM's matcher ({@code :aidial-core-plugin-bom:checkSharedMatcher}), which writes the
 * same rule again in Groovy: both must give the answers the samples name.
 */
class SharedPackagesTest {

    @Test
    void testSamplesMatchTheirEntries() throws IOException {
        List<String> samples;
        try (InputStream in = getClass().getResourceAsStream("shared-packages-samples.txt")) {
            assertNotNull(in);
            samples = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .toList();
        }
        assertFalse(samples.isEmpty());
        List<String> mismatches = new ArrayList<>();
        for (String sample : samples) {
            String[] parts = sample.split("\\s+");
            String expected = parts[1].equals("none") ? null : parts[1];
            String matched = SharedPackages.sharedEntry(parts[0]);
            if (!Objects.equals(expected, matched)) {
                mismatches.add(parts[0] + ": expected " + parts[1] + ", matched " + (matched == null ? "none" : matched));
            }
        }
        assertEquals(List.of(), mismatches);
    }
}
