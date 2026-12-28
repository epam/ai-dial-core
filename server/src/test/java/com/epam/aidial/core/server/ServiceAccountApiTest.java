package com.epam.aidial.core.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.ServiceAccount;
import com.epam.aidial.core.server.controller.ServiceAccountController;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The admin API of service accounts: {@code /v1/service_accounts/platform} (service-accounts capability).
 */
public class ServiceAccountApiTest extends ResourceBaseTest {

    private static final String COLLECTION = "/v1/service_accounts/platform";
    private static final String UNKNOWN_ID = "sa-3f2c9e1a-0000-4000-8000-000000000001";

    private Response post(String url, String body, String... headers) {
        String[] all = new String[headers.length + 2];
        all[0] = "authorization";
        all[1] = "admin";
        System.arraycopy(headers, 0, all, 2, headers.length);
        return send(HttpMethod.POST, url, null, body, all);
    }

    private Response put(String url, String body, String... headers) {
        String[] all = new String[headers.length + 2];
        all[0] = "authorization";
        all[1] = "admin";
        System.arraycopy(headers, 0, all, 2, headers.length);
        return send(HttpMethod.PUT, url, null, body, all);
    }

    private Response get(String url) {
        return send(HttpMethod.GET, url, null, "", "authorization", "admin");
    }

    @SneakyThrows
    private static JsonNode json(Response response) {
        return ProxyUtil.MAPPER.readTree(response.body());
    }

    private String create(String body) {
        Response created = post(COLLECTION, body);
        verify(created, 201);
        return json(created).get("id").asText();
    }

    private int listedCount() {
        Response listing = get("/v1/metadata/service_accounts/platform/");
        if (listing.status() == 404) {
            return 0;
        }
        verify(listing, 200);
        JsonNode items = json(listing).get("items");
        return items == null ? 0 : items.size();
    }

    @Test
    void testCreateGeneratesId() {
        Response created = post(COLLECTION, """
                {"displayName": "IMF", "roles": ["imf-api"]}""");

        verify(created, 201);
        assertNotNull(created.headers().get("etag"));
        JsonNode record = json(created);
        String id = record.get("id").asText();
        assertTrue(ServiceAccount.isId(id), id);
        assertEquals("IMF", record.get("displayName").asText());
        assertEquals("imf-api", record.get("roles").get(0).asText());

        Response read = get(COLLECTION + "/" + id);
        verify(read, 200);
        assertNotNull(read.headers().get("etag"));
        assertEquals(record, json(read));
    }

    @Test
    void testCreateWithTrailingSlash() {
        Response created = post(COLLECTION + "/", "{}");

        verify(created, 201);
        assertTrue(ServiceAccount.isId(json(created).get("id").asText()));
    }

    @Test
    void testDisplayNameNotUnique() {
        String first = create("{\"displayName\": \"IMF\"}");
        String second = create("{\"displayName\": \"IMF\"}");

        assertNotEquals(first, second);
    }

    @Test
    void testCreateWithIdRefused() {
        int before = listedCount();

        verify(post(COLLECTION, "{\"id\": \"sa-chosen\"}"), 400);

        assertEquals(before, listedCount());
    }

    @Test
    void testUnknownFieldRefused() {
        int before = listedCount();

        verify(post(COLLECTION, "{\"displayName\": \"IMF\", \"project\": \"IMF\"}"), 400);

        assertEquals(before, listedCount());
    }

    @Test
    void testFieldOfOtherTypeRefused() {
        int before = listedCount();

        verify(post(COLLECTION, "{\"roles\": \"imf-api\"}"), 400);

        assertEquals(before, listedCount());
    }

    @Test
    void testScalarOfOtherTypeRefused() {
        int before = listedCount();

        verify(post(COLLECTION, "{\"disabled\": \"true\"}"), 400);
        verify(post(COLLECTION, "{\"disabled\": 1}"), 400);
        verify(post(COLLECTION, "{\"displayName\": 5}"), 400);
        verify(post(COLLECTION, "{\"owner\": true}"), 400);
        verify(post(COLLECTION, "{\"roles\": [5]}"), 400);

        assertEquals(before, listedCount());
    }

    @Test
    void testNullDisabledDoesNotReopen() {
        String id = create("{\"disabled\": true}");

        verify(put(COLLECTION + "/" + id, "{\"disabled\": null}"), 400);

        assertTrue(json(get(COLLECTION + "/" + id)).get("disabled").asBoolean());
    }

    @Test
    void testEmptyBodyRefused() {
        verify(post(COLLECTION, ""), 400);
        verify(post(COLLECTION, "[]"), 400);
    }

    @Test
    void testReadMissing() {
        verify(get(COLLECTION + "/" + UNKNOWN_ID), 404);
    }

    @Test
    void testUpdate() {
        String id = create("{\"displayName\": \"IMF\", \"roles\": [\"imf-api\"]}");

        Response updated = put(COLLECTION + "/" + id, """
                {"displayName": "IMF CI", "roles": ["imf-api", "imf-ci"]}""");

        verify(updated, 200);
        assertEquals(id, json(updated).get("name").asText());
        assertNotNull(updated.headers().get("etag"));
        JsonNode record = json(get(COLLECTION + "/" + id));
        assertEquals(id, record.get("id").asText());
        assertEquals("IMF CI", record.get("displayName").asText());
        assertEquals(2, record.get("roles").size());
    }

    @Test
    void testPutToUnknownIdRefused() {
        verify(put(COLLECTION + "/" + UNKNOWN_ID, "{}"), 404);

        verify(get(COLLECTION + "/" + UNKNOWN_ID), 404);
    }

    @Test
    void testPutMalformedId() {
        verify(put(COLLECTION + "/imf", "{}"), 400);
        verify(put(COLLECTION + "/" + UNKNOWN_ID.toUpperCase(), "{}"), 400);
    }

    @Test
    void testPutBodyWithOtherId() {
        String id = create("{\"displayName\": \"IMF\"}");

        verify(put(COLLECTION + "/" + id, "{\"id\": \"" + UNKNOWN_ID + "\", \"displayName\": \"changed\"}"), 400);

        assertEquals("IMF", json(get(COLLECTION + "/" + id)).get("displayName").asText());
    }

    @Test
    void testPutBodyWithSameIdIsAccepted() {
        String id = create("{}");

        verify(put(COLLECTION + "/" + id, "{\"id\": \"" + id + "\", \"displayName\": \"same\"}"), 200);
    }

    @Test
    void testUpdateWithStaleEtag() {
        String id = create("{\"displayName\": \"IMF\"}");

        verify(put(COLLECTION + "/" + id, "{\"displayName\": \"changed\"}", "If-Match", "\"wrong-etag\""), 412);

        assertEquals("IMF", json(get(COLLECTION + "/" + id)).get("displayName").asText());
    }

    @Test
    void testUpdateWithCurrentEtag() {
        Response created = post(COLLECTION, "{\"displayName\": \"IMF\"}");
        String id = json(created).get("id").asText();

        verify(put(COLLECTION + "/" + id, "{\"displayName\": \"changed\"}", "If-Match", created.headers().get("etag")), 200);
    }

    @Test
    void testDisable() {
        String id = create("{\"displayName\": \"IMF\", \"roles\": [\"imf-api\"]}");

        verify(put(COLLECTION + "/" + id, "{\"disabled\": true}"), 200);

        JsonNode record = json(get(COLLECTION + "/" + id));
        assertTrue(record.get("disabled").asBoolean());
        assertEquals(id, record.get("id").asText());
        // PUT replaces the record: the fields it leaves out are gone
        assertNull(record.get("displayName"));
        assertNull(record.get("roles"));

        verify(put(COLLECTION + "/" + id, "{\"disabled\": false}"), 200);
        assertFalse(json(get(COLLECTION + "/" + id)).get("disabled").asBoolean());
    }

    @Test
    void testWritesReachMergedConfig() {
        String first = create("{\"displayName\": \"one\", \"roles\": [\"imf-api\"]}");
        String second = create("{\"displayName\": \"two\"}");
        // a partial update of another type must keep the accounts of the merged config
        verify(send(HttpMethod.PUT, "/v1/roles/platform/merged-role", null, "{\"limits\": {}}", "authorization", "admin"), 200);

        verify(put(COLLECTION + "/" + first, "{\"disabled\": true}"), 200);

        Map<String, ServiceAccount> merged = dial.getProxy().getConfigStore().get().getServiceAccounts();
        assertTrue(merged.get(first).isDisabled());
        assertNull(merged.get(first).getDisplayName());
        assertEquals("two", merged.get(second).getDisplayName());
        assertEquals(second, merged.get(second).getId());
    }

    @Test
    void testDeleteRefused() {
        String id = create("{}");

        Response deleted = send(HttpMethod.DELETE, COLLECTION + "/" + id, null, "", "authorization", "admin");

        verify(deleted, 405);
        assertEquals("GET, PUT", deleted.headers().get("Allow"));
        verify(get(COLLECTION + "/" + id), 200);
    }

    @Test
    void testPostOnRecordRefused() {
        String id = create("{}");

        Response response = post(COLLECTION + "/" + id, "{}");

        verify(response, 405);
        assertEquals("GET, PUT", response.headers().get("Allow"));
    }

    @Test
    void testCreateWithoutRolesWarns() {
        Logger logger = (Logger) LoggerFactory.getLogger(ServiceAccountController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String id = create("{\"displayName\": \"No roles\"}");

            assertTrue(appender.list.stream().anyMatch(event -> event.getLevel().toString().equals("WARN")
                    && event.getFormattedMessage().contains(id)), () -> appender.list.toString());

            appender.list.clear();
            create("{\"roles\": [\"imf-api\"]}");
            assertTrue(appender.list.stream().noneMatch(event -> event.getLevel().toString().equals("WARN")));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void testUpdateWithoutRolesWarns() {
        String id = create("{\"roles\": [\"imf-api\"]}");
        Logger logger = (Logger) LoggerFactory.getLogger(ServiceAccountController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            for (String body : new String[] {"{\"roles\": []}", "{\"displayName\": \"No roles\"}"}) {
                appender.list.clear();

                verify(put(COLLECTION + "/" + id, body), 200);

                assertTrue(appender.list.stream().anyMatch(event -> event.getLevel().toString().equals("WARN")
                        && event.getFormattedMessage().contains(id)), () -> body + ": " + appender.list);
            }
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void testNonAdminRefused() {
        String id = create("{\"displayName\": \"IMF\"}");
        int before = listedCount();

        verify(send(HttpMethod.POST, COLLECTION, null, "{}", "authorization", "user"), 403);
        verify(send(HttpMethod.GET, COLLECTION + "/" + id, null, "", "authorization", "user"), 403);
        verify(send(HttpMethod.PUT, COLLECTION + "/" + id, null, "{\"disabled\": true}", "authorization", "user"), 403);
        verify(send(HttpMethod.DELETE, COLLECTION + "/" + id, null, "", "authorization", "user"), 403);
        verify(send(HttpMethod.GET, "/v1/metadata/service_accounts/platform/", null, "", "authorization", "user"), 403);

        assertEquals(before, listedCount());
        assertFalse(json(get(COLLECTION + "/" + id)).get("disabled").asBoolean());
    }

    @Test
    void testOtherBucketNotFound() {
        Response response = get("/v1/service_accounts/public/" + UNKNOWN_ID);
        verify(response, 404, "");

        verify(send(HttpMethod.POST, "/v1/service_accounts/public", null, "{}", "authorization", "admin"), 404, "");
        verify(send(HttpMethod.GET, "/v1/service_accounts/" + UNKNOWN_ID + "/x", null, "", "authorization", "user"), 404, "");
    }

    @Test
    void testListRecords() {
        String first = create("{\"displayName\": \"one\"}");
        String second = create("{\"displayName\": \"two\"}");

        Response listing = get("/v1/metadata/service_accounts/platform/");

        verify(listing, 200);
        assertTrue(listing.body().contains(first), listing.body());
        assertTrue(listing.body().contains(second), listing.body());
    }
}
