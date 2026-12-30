package com.epam.aidial.core.server.service.dependency;

import javax.annotation.Nullable;

/** The bodies of stored Routers that the tests of the dependency list share, as a Router of the configuration would hold them. */
public final class RouterTestBodies {

    private RouterTestBodies() {
    }

    /** An entry of {@code resource_dependencies} that names the URL: a delegated link when {@code delegate} is true, another entry otherwise. */
    public static String entry(int index, String url, @Nullable Boolean delegate) {
        return "{\"kind\":\"dial.resourceLink\",\"link_id\":\"l" + index + "\",\"target\":{\"url\":\"" + url + "\"},\"access\":[\"read\"]"
                + (delegate == null ? "" : ",\"delegate\":" + delegate) + "}";
    }

    public static String routerBodyOf(String... entries) {
        return "{\"baseUrl\":\"http://router.invalid\",\"resource_dependencies\":[" + String.join(",", entries) + "]}";
    }

    /** A Router whose entries are delegated links to these URLs. */
    public static String routerBody(String... linkUrls) {
        String[] entries = new String[linkUrls.length];
        for (int i = 0; i < linkUrls.length; i++) {
            entries[i] = entry(i, linkUrls[i], true);
        }
        return routerBodyOf(entries);
    }
}
