package com.epam.aidial.core.server;

import com.epam.aidial.core.server.log.AnalyticsLogContext;
import io.vertx.core.http.HttpMethod;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Spec {@code analytics-log} "Root deployment in the analytics row": direct calls, an application's calls and routes. The
 * alias, router and interceptor scenarios are in {@code AliasApiTest} and {@code RouterDecisionApiTest}, the refused call
 * in {@code ErrorRowsApiTest}.
 */
class RootDeploymentAnalyticsLogApiTest extends BaseErrorRowsApiTest {

    @Override
    boolean isErrorRowsOn() {
        return true;
    }

    @Test
    void testDirectCall() {
        putModel("m-direct");
        serve("m-direct", 200);

        verify(chat("m-direct"), 200);

        AnalyticsLogContext row = rows(1).getFirst();
        assertEquals("m-direct", row.getDeploymentName());
        assertNull(row.getParentDeployment());
        assertEquals("m-direct", row.getRootDeployment());
    }

    @Test
    void testApplicationCallingModel() {
        putModel("m-child");
        serve("m-child", 200);
        AtomicInteger childStatus = callFromApplication("app-root", "m-child");

        verify(chat("app-root"), 200);

        assertEquals(200, childStatus.get());
        List<AnalyticsLogContext> rows = rows(2);
        assertEquals("app-root", rowOf(rows, "app-root").getRootDeployment());
        assertEquals("app-root", rowOf(rows, "m-child").getRootDeployment());
    }

    @Test
    void testApplicationCallingAnUnknownDeployment() {
        AtomicInteger childStatus = callFromApplication("app-lost", "no-such-model");

        verify(chat("app-lost"), 200);

        assertEquals(404, childStatus.get());
        List<AnalyticsLogContext> rows = rows(2);
        AnalyticsLogContext refused = rows.stream().filter(row -> row.getDeploymentName() == null).findFirst().orElseThrow();
        assertEquals(404, refused.getResponseStatusCode());
        assertEquals("app-lost", refused.getRootDeployment());
        assertEquals("app-lost", rowOf(rows, "app-lost").getRootDeployment());
    }

    @Test
    void testUnknownDeployment() {
        verify(chat("no-such-model"), 404);

        AnalyticsLogContext row = rows(1).getFirst();
        assertNull(row.getDeploymentName());
        assertNull(row.getRootDeployment());
    }

    @Test
    void testRoute() {
        verify(send(HttpMethod.POST, "/v1/rate", null, "{}", "content-type", "application/json"), 200);

        AnalyticsLogContext row = rows(1).getFirst();
        assertEquals("route-rate", row.getRouteName());
        assertEquals("route-rate", row.getRootDeployment());
    }

    /**
     * Application {@code app} whose origin calls {@code target} with the key Core sent it and answers 200; returns the status
     * that call got.
     */
    private AtomicInteger callFromApplication(String app, String target) {
        AtomicInteger status = new AtomicInteger();
        putApplication(app, adapterUrl(app));
        adapter.map(HttpMethod.POST, adapterPath(app), request -> {
            status.set(send(HttpMethod.POST, adapterPath(target), null, CHAT_BODY,
                    "api-key", request.getHeader("api-key"), "content-type", "application/json").status());
            return reply(200);
        });
        return status;
    }

    private static AnalyticsLogContext rowOf(List<AnalyticsLogContext> rows, String deployment) {
        return rows.stream().filter(row -> Objects.equals(deployment, row.getDeploymentName())).findFirst().orElseThrow();
    }
}
