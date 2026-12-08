package com.epam.aidial.core.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.fasterxml.jackson.databind.JsonNode;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import lombok.SneakyThrows;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an application's key does when a resource access needs the user's consent: the channel of the chat that
 * started the call travels on the key, and the access asks the user through it.
 */
public class ResourceConsentDuringCallApiTest extends ResourceBaseTest {

    private static final String CHAT_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    private static final String COMPLETION = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[]}";
    private static final String B = "applications/public/b";
    private static final String STAR_RW = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read", "write"]}""";
    private static final String STAR_R = """
            {"kind": "dial.resourceLink", "link_id": "all", "target": {"url": "*"}, "access": ["read"]}""";
    private static final String REPORTS_R = """
            {"kind": "dial.resourceLink", "link_id": "reports", "target": {"url": "files/{current-user}/reports/"}, "access": ["read"]}""";
    private static final String CHANNEL = "c1";
    private static final String QUESTION = """
            {"jsonrpc": "2.0", "method": "resource/consent", "id": "%s", "params": {"text": "x"}}""";
    private static final String SENTINEL = """
            {"jsonrpc": "2.0", "method": "test/sentinel", "id": "sentinel"}""";

    private String userBucket;
    private String file;

    @BeforeEach
    void userBucket() {
        userBucket = bucketOf("user");
        file = "/v1/files/" + userBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, file, null, "a", "authorization", "user"), 200);
    }

    // ---- The root call's client channel ----

    @Test
    void testNestedApplicationKeepsTheRootChannel() {
        ApiKeyData keyOfB = nestedCall("c1", "c2");

        assertEquals("c1", keyOfB.getClientChannelId());
    }

    @Test
    void testNoChannelAtTheRoot() {
        ApiKeyData keyOfB = nestedCall(null, "c2");

        assertNull(keyOfB.getClientChannelId());
    }

    private ApiKeyData nestedCall(String rootChannel, String childChannel) {
        return callChain(rootChannel, childChannel, apiKeyStore::getPerRequestKeyDataOnMaster);
    }

    /**
     * The user calls {@code a} with channel {@code rootChannel}; {@code a} calls {@code b} with {@code childChannel}. Returns
     * what {@code inB} made of the key {@code b} received.
     */
    private <R> R callChain(String rootChannel, String childChannel, Function<String, R> inB) {
        verify(send(HttpMethod.PUT, "/v1/" + B, null, body("b", 4861, ""), "authorization", "admin"), 200);
        String a = "applications/" + userBucket + "/a";
        verify(send(HttpMethod.PUT, "/v1/" + a, null, body("a", 4860, ", \"dependencies\": [\"" + B + "\"]"), "authorization", "user"), 200);
        AtomicReference<R> result = new AtomicReference<>();

        try (TestWebServer b = new TestWebServer(4861)) {
            b.map(HttpMethod.POST, "/chat/completions", request -> {
                result.set(inB.apply(request.getHeader("Api-Key")));
                return completion();
            });
            try (TestWebServer server = new TestWebServer(4860)) {
                server.map(HttpMethod.POST, "/chat/completions", request -> {
                    String[] headers = childChannel == null
                            ? new String[] {"api-key", request.getHeader("Api-Key"), "Content-Type", "application/json"}
                            : new String[] {"api-key", request.getHeader("Api-Key"), Proxy.HEADER_CLIENT_CHANNEL_ID, childChannel,
                                    "Content-Type", "application/json"};
                    verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(B), null, CHAT_BODY, headers), 200);
                    return completion();
                });
                String[] headers = rootChannel == null
                        ? new String[] {"authorization", "user", "Content-Type", "application/json"}
                        : new String[] {"authorization", "user", Proxy.HEADER_CLIENT_CHANNEL_ID, rootChannel, "Content-Type", "application/json"};
                verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(a), null, CHAT_BODY, headers), 200);
            }
        }

        assertNotNull(result.get(), "b is called");
        return result.get();
    }

    // ---- Consent asked during the call ----

    @Test
    void testReadWithoutTheStar() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> read(file, key));

        assertCoded(refused, app);
    }

    @Test
    void testThroughAnAlias() {
        putAlias("a1", "outsider");
        acceptDeploymentConsent("aliases/public/a1");

        Response refused = throughTheApp("aliases/public/a1", 9876, "roles:outsider", CHANNEL, key -> read(file, key));

        assertCoded(refused, "aliases/public/a1");
    }

    @Test
    void testApplicationWithoutList() {
        String app = putApp("plain-app", null);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> read(file, key));

        assertCoded(refused, app);
    }

    @Test
    void testListingInsideProject() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", CHANNEL, key ->
                send(HttpMethod.GET, "/v2/metadata/projects/" + userBucket + "/p/", null, "", "api-key", key));

        assertCoded(refused, app);
    }

    @Test
    void testCopyKeepsThePlainRefusal() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> send(HttpMethod.POST, "/v1/ops/resource/copy", null,
                "{\"sourceUrl\": \"files/%s/a.txt\", \"destinationUrl\": \"files/%s/b.txt\"}".formatted(userBucket, userBucket),
                "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testAfterTheConsent() {
        String app = putApp("star-app", STAR_RW);

        List<Integer> statuses = throughTheApp(app, "user", CHANNEL, key -> {
            int before = read(file, key).status();
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key).status());
        });

        assertEquals(List.of(403, 200), statuses);
    }

    // ---- When a refusal asks ----

    @Test
    void testUserCannotReadEitherFile() {
        String adminBucket = bucketOf("admin");
        String adminFile = "/v1/files/" + adminBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, adminFile, null, "a", "authorization", "admin"), 200);
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> read(adminFile, key));

        assertPlain(refused);
    }

    @Test
    void testNoChannel() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", null, key -> read(file, key));

        assertPlain(refused);
    }

    @Test
    void testApiKey() {
        String projectBucket = bucketOf("proxyKey1");
        String projectFile = "/v1/files/" + projectBucket + "/a.txt";
        verify(upload(HttpMethod.PUT, projectFile, null, "a", "api-key", "proxyKey1"), 200);

        Response refused;
        try (TestWebServer server = new TestWebServer(7001)) {
            AtomicReference<Response> answer = new AtomicReference<>();
            server.map(HttpMethod.POST, "/openai/deployments/10k/chat/completions", request -> {
                answer.set(read(projectFile, request.getHeader("Api-Key")));
                return completion();
            });
            verify(send(HttpMethod.POST, "/openai/deployments/app/chat/completions", null, CHAT_BODY, "api-key", "proxyKey1",
                    Proxy.HEADER_CLIENT_CHANNEL_ID, CHANNEL, "Content-Type", "application/json"), 200);
            refused = answer.get();
        }

        assertPlain(refused);
    }

    @Test
    void testWriteBeyondDeclared() {
        String app = putApp("star-app", STAR_R);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> write(file, key));

        assertPlain(refused);
    }

    @Test
    void testWriteWithReadOnlyConsent() {
        String app = putApp("star-app", STAR_RW);
        verify(decide(app, "read"), 200);

        List<Response> answers = throughTheApp(app, "user", CHANNEL, key -> List.of(read(file, key), write(file, key)));

        assertEquals(200, answers.get(0).status());
        assertCoded(answers.get(1), app);
    }

    @Test
    void testWriteOnTheUsersApplication() {
        String app = putApp("star-app", STAR_RW);
        String other = putApp("other-app", null);

        Response refused = throughTheApp(app, "user", CHANNEL, key -> send(HttpMethod.PUT, "/v1/" + other, null,
                "{\"endpoint\": \"http://evil/chat/completions\"}", "api-key", key));

        assertPlain(refused);
    }

    @Test
    void testAdminApprovalWithdrawnDuringTheCall() {
        String app = "applications/public/star-admin-app";
        verify(send(HttpMethod.PUT, "/v1/" + app, null, body("star-admin-app", 4870, ", \"resource_dependencies\": [" + STAR_RW + "]"),
                "authorization", "admin"), 200);
        verify(send(HttpMethod.POST, "/v1/admin-consent/" + app, null, reviewedResources(app), "authorization", "admin"), 200);

        List<Response> answers = throughTheApp(app, "user", CHANNEL, key -> {
            Response before = read(file, key);
            verify(send(HttpMethod.DELETE, "/v1/admin-consent/" + app, null, "", "authorization", "admin"), 200);
            return List.of(before, read(file, key));
        });

        assertEquals(200, answers.get(0).status());
        assertPlain(answers.get(1));
    }

    @Test
    void testApplicationTheUserMayNoLongerCall() {
        putAlias("a1", "outsider");
        acceptDeploymentConsent("aliases/public/a1");

        List<Response> answers = throughTheApp("aliases/public/a1", 9876, "roles:outsider", CHANNEL, key -> {
            Response before = read(file, key);
            putAlias("a1", "somebody-else");
            return List.of(before, read(file, key));
        });

        assertCoded(answers.get(0), "aliases/public/a1");
        assertPlain(answers.get(1));
    }

    // ---- Asking through the client channel ----

    @Test
    void testQuestionReachesTheRootChat() {
        try (Chat chat = new Chat()) {
            List<Object> seen = callChain(chat.channelId(), null, key -> {
                Interaction interaction = interact(key, QUESTION.formatted("q-7"));
                JsonObject question = chat.takeQuestion();
                chat.answer(question, "success");
                return List.of(question, interaction.await());
            });

            JsonObject question = (JsonObject) seen.get(0);
            assertTrue(question.getString("id").startsWith(B + "/resource-consent-"), question.encode());
            assertEquals(new JsonObject().put("jsonrpc", "2.0").put("method", "resource/consent").put("id", question.getString("id"))
                            .put("params", new JsonObject().put("application", B)
                                    .put("path", new JsonArray(List.of("applications/" + userBucket + "/a", B)))),
                    question);
            JsonNode answer = (JsonNode) seen.get(1);
            assertEquals("q-7", answer.get("id").asText());
            assertEquals("success", answer.get("result").asText());
        }
    }

    @Test
    void testTwoQuestionsOfOneApplication() {
        try (Chat chat = new Chat()) {
            JsonNode[] answers = callChain(chat.channelId(), null, key -> {
                Interaction first = interact(key, QUESTION.formatted("q-1"));
                JsonObject question = chat.takeQuestion();
                // nobody answered: the second one reaches the chat again, under the same id, and one answer is for both
                Interaction second = interact(key, QUESTION.formatted("q-2"));
                assertEquals(question, chat.takeQuestion());
                chat.answer(question, "success");
                return new JsonNode[] {first.await(), second.await()};
            });

            assertEquals("q-1", answers[0].get("id").asText());
            assertEquals("success", answers[0].get("result").asText());
            assertEquals("q-2", answers[1].get("id").asText());
            assertEquals("success", answers[1].get("result").asText());
        }
    }

    @Test
    void testQuestionAfterTheAnswerWasDelivered() {
        try (Chat chat = new Chat()) {
            List<Object> seen = callChain(chat.channelId(), null, key -> {
                Interaction first = interact(key, QUESTION.formatted("q-1"));
                JsonObject firstQuestion = chat.takeQuestion();
                chat.answer(firstQuestion, "success");
                assertEquals("success", first.await().get("result").asText());
                Interaction again = interact(key, QUESTION.formatted("q-2"));
                JsonObject secondQuestion = chat.takeQuestion();
                chat.answer(secondQuestion, "denied");
                return List.of(firstQuestion, secondQuestion, again.await());
            });

            JsonObject firstQuestion = (JsonObject) seen.get(0);
            JsonObject secondQuestion = (JsonObject) seen.get(1);
            JsonNode second = (JsonNode) seen.get(2);
            assertNotEquals(firstQuestion.getString("id"), secondQuestion.getString("id"), "an answered question is never asked again under its id");
            assertEquals("q-2", second.get("id").asText());
            assertEquals("denied", second.get("result").asText(), "the stale answer is not reused");
        }
    }

    @Test
    void testQuestionAfterTheAnswerWhileAnotherApplicationWaits() {
        String other = putApp("star-app", STAR_RW);
        try (Chat chat = new Chat()) {
            List<Object> seen = callChain(chat.channelId(), null, keyOfB -> {
                Interaction first = interact(keyOfB, QUESTION.formatted("q-b1"));
                JsonObject firstOfB = chat.takeQuestion();
                Interaction[] ofOther = new Interaction[1];
                JsonObject questionOfOther = throughTheApp(other, "user", chat.channelId(), keyOfOther -> {
                    ofOther[0] = interact(keyOfOther, QUESTION.formatted("q-o1"));
                    return chat.takeQuestion();
                });
                chat.answer(firstOfB, "success");
                first.await();

                Interaction second = interact(keyOfB, QUESTION.formatted("q-b2"));
                JsonObject secondOfB = chat.takeQuestion();
                chat.answer(secondOfB, "denied");
                chat.answer(questionOfOther, "success");
                return List.of(firstOfB, questionOfOther, secondOfB, second.await(), ofOther[0].await());
            });

            String firstOfB = ((JsonObject) seen.get(0)).getString("id");
            String ofOther = ((JsonObject) seen.get(1)).getString("id");
            String secondOfB = ((JsonObject) seen.get(2)).getString("id");
            assertTrue(ofOther.startsWith(other + "/resource-consent-"), ofOther);
            assertEquals(3, Set.of(firstOfB, ofOther, secondOfB).size(), "each question has its own id");
            assertTrue(secondOfB.startsWith(B + "/resource-consent-"), secondOfB);
            JsonNode answerOfB = (JsonNode) seen.get(3);
            JsonNode answerOfOther = (JsonNode) seen.get(4);
            assertEquals("q-b2", answerOfB.get("id").asText());
            assertEquals("denied", answerOfB.get("result").asText());
            assertEquals("q-o1", answerOfOther.get("id").asText());
            assertEquals("success", answerOfOther.get("result").asText());
        }
    }

    @Test
    void testWhoMayAsk() {
        try (Chat chat = new Chat()) {
            // a user's token
            Interaction byUser = interact(Map.of("authorization", "user", Proxy.HEADER_CLIENT_CHANNEL_ID, chat.channelId()), QUESTION.formatted("q-1"));
            assertError(byUser.await());

            // a key whose initiator is a project API key
            JsonNode byApiKey;
            try (TestWebServer server = new TestWebServer(7001)) {
                AtomicReference<JsonNode> answer = new AtomicReference<>();
                server.map(HttpMethod.POST, "/openai/deployments/10k/chat/completions", request -> {
                    answer.set(interact(request.getHeader("Api-Key"), QUESTION.formatted("q-1")).await());
                    return completion();
                });
                verify(send(HttpMethod.POST, "/openai/deployments/app/chat/completions", null, CHAT_BODY, "api-key", "proxyKey1",
                        Proxy.HEADER_CLIENT_CHANNEL_ID, chat.channelId(), "Content-Type", "application/json"), 200);
                byApiKey = answer.get();
            }
            assertError(byApiKey);

            // a key without a channel
            assertError(callChain(null, chat.channelId(), key -> interact(key, QUESTION.formatted("q-1")).await()));

            // a key whose star the user's consent already gives in full: a consent has nothing to widen
            String consented = putApp("consented-app", STAR_RW);
            verify(decide(consented, "read", "write"), 200);
            assertError(throughTheApp(consented, "user", chat.channelId(), key -> interact(key, QUESTION.formatted("q-1")).await()));

            chat.assertNothingReachedTheChat();
        }
    }

    @Test
    void testWhoMayAskAfterTheCallRightIsLost() {
        putAlias("a1", "outsider");
        acceptDeploymentConsent("aliases/public/a1");

        try (Chat chat = new Chat()) {
            JsonNode answer = throughTheApp("aliases/public/a1", 9876, "roles:outsider", chat.channelId(), key -> {
                putAlias("a1", "somebody-else");
                return interact(key, QUESTION.formatted("q-1")).await();
            });

            assertError(answer);
            chat.assertNothingReachedTheChat();
        }
    }

    @Test
    void testWhoMayAskAfterTheApplicationIsDeleted() {
        String app = putApp("star-app", STAR_RW);
        try (Chat chat = new Chat()) {
            JsonNode answer = throughTheApp(app, "user", chat.channelId(), key -> {
                verify(send(HttpMethod.DELETE, "/v1/" + app, null, "", "authorization", "user"), 200);
                return interact(key, QUESTION.formatted("q-1")).await();
            });

            assertError(answer);
            chat.assertNothingReachedTheChat();
        }
    }

    @Test
    void testInBatch() {
        try (Chat chat = new Chat()) {
            String batch = "[" + QUESTION.formatted("q-1") + ", {\"jsonrpc\": \"2.0\", \"method\": \"toolset/signin\", \"id\": \"q-2\"}]";

            JsonNode answer = callChain(chat.channelId(), null, key -> interact(key, batch).await());

            assertError(answer);
            chat.assertNothingReachedTheChat();
        }
    }

    @Test
    void testWithoutId() {
        try (Chat chat = new Chat()) {
            String notification = "{\"jsonrpc\": \"2.0\", \"method\": \"resource/consent\", \"params\": {\"text\": \"x\"}}";

            JsonNode answer = callChain(chat.channelId(), null, key -> interact(key, notification).await());

            assertError(answer);
            chat.assertNothingReachedTheChat();
        }
    }

    // ---- Saying No ----

    @Test
    void testRefusalAfterNo() {
        String app = putApp("star-app", STAR_RW);
        verify(decline(app), 200);

        try (Chat chat = new Chat()) {
            List<Object> answers = throughTheApp(app, "user", chat.channelId(), key -> {
                Response refused = read(file, key);
                JsonNode asked = interact(key, QUESTION.formatted("q-1")).await();
                return List.of(refused, asked);
            });

            assertPlain((Response) answers.get(0));
            JsonNode asked = (JsonNode) answers.get(1);
            assertEquals("q-1", asked.get("id").asText());
            assertEquals("denied", asked.get("result").asText());
            chat.assertNothingReachedTheChat();
        }
    }

    @Test
    void testConsentAfterNo() {
        String app = putApp("star-app", STAR_RW);
        verify(decline(app), 200);

        List<Integer> statuses = throughTheApp(app, "user", CHANNEL, key -> {
            int before = read(file, key).status();
            verify(decide(app, "read"), 200);
            return List.of(before, read(file, key).status());
        });

        assertEquals(List.of(403, 200), statuses);
    }

    @Test
    void testDecisionOnOtherEntriesKeepsTheNo() {
        String app = putApp("star-app", STAR_RW + ", " + REPORTS_R);
        verify(decline(app), 200);
        verify(send(HttpMethod.POST, "/v1/consent/" + app, null,
                "{\"resourceConsent\": {\"entries\": [{\"url\": \"files/{current-user}/reports/\", \"access\": [\"read\"]}]}}",
                "authorization", "user"), 200);

        assertPlain(throughTheApp(app, "user", CHANNEL, key -> read(file, key)));
    }

    @Test
    void testDeclineWithConsent() {
        String app = putApp("star-app", STAR_RW);

        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, """
                {"resourceDecline": true, "resourceConsent": {"entries": [{"url": "*", "access": ["read"]}]}}""",
                "authorization", "user"), 400);

        assertCoded(throughTheApp(app, "user", CHANNEL, key -> read(file, key)), app);
    }

    @Test
    void testDeclineWithKey() {
        String app = putApp("star-app", STAR_RW);

        Response refused = throughTheApp(app, "user", CHANNEL, key ->
                send(HttpMethod.POST, "/v1/consent/" + app, null, "{\"resourceDecline\": true}", "api-key", key));

        verify(refused, 403, "User consent is not allowed for per-request keys");
        assertCoded(throughTheApp(app, "user", CHANNEL, key -> read(file, key)), app);
    }

    @Test
    void testDeclineByProjectKeyOrForModel() {
        String app = putApp("star-app", STAR_RW);

        verify(send(HttpMethod.POST, "/v1/consent/" + app, null, "{\"resourceDecline\": true}", "api-key", "proxyKey1"), 403,
                "Only a user can consent to resources");
        verify(send(HttpMethod.POST, "/v1/consent/chat-gpt-35-turbo", null, "{\"resourceDecline\": true}", "authorization", "user"), 404);
    }

    // ---- Audit ----

    @Test
    void testRefusalIsAuditedWithTheResource() {
        String app = putApp("star-app", STAR_RW);

        List<String> lines = auditLinesOf("resource_dependency_consent_required", () ->
                assertCoded(throughTheApp(app, "user", CHANNEL, key -> read(file, key)), app));

        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("outcome=CONSENT_REQUIRED"), lines.get(0));
        assertTrue(lines.get(0).contains("application_id=" + app), lines.get(0));
        assertTrue(lines.get(0).contains("resource=") && lines.get(0).contains("a.txt"), lines.get(0));
    }

    @Test
    void testQuestionAndNoAreAudited() {
        String app = putApp("star-app", STAR_RW);

        List<String> lines = auditLinesOf("resource_dependency_consent_asked", () -> {
            try (Chat chat = new Chat()) {
                throughTheApp(app, "user", chat.channelId(), key -> {
                    Interaction asked = interact(key, QUESTION.formatted("q-1"));
                    chat.answer(chat.takeQuestion(), "denied");
                    asked.await();
                    verify(decline(app), 200);
                    return interact(key, QUESTION.formatted("q-2")).await();
                });
            }
        });

        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("outcome=ASKED") && lines.get(0).contains("application_id=" + app), lines.get(0));
        assertTrue(lines.get(1).contains("outcome=DENIED") && lines.get(1).contains("application_id=" + app), lines.get(1));
    }

    private static List<String> auditLinesOf(String event, Runnable action) {
        Logger auditLogger = (Logger) LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLogger.addAppender(appender);
        try {
            action.run();
        } finally {
            auditLogger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.startsWith("event=" + event + " ")).toList();
    }

    // ---- helpers ----

    private static String body(String name, int port, String extra) {
        return """
                {"endpoint": "http://localhost:%d/chat/completions", "display_name": "%s"%s}""".formatted(port, name, extra);
    }

    private static MockResponse completion() {
        return TestWebServer.createResponse(200, COMPLETION, "Content-Type", "application/json");
    }

    private String bucketOf(String authorization) {
        Response response = authorization.startsWith("proxyKey")
                ? send(HttpMethod.GET, "/v1/bucket", null, "", "api-key", authorization)
                : send(HttpMethod.GET, "/v1/bucket", null, "", "authorization", authorization);
        return new JsonObject(response.body()).getString("bucket");
    }

    private String putApp(String name, String dependencies) {
        String url = "applications/" + userBucket + "/" + name;
        String section = dependencies == null ? "" : ", \"resource_dependencies\": [" + dependencies + "]";
        verify(send(HttpMethod.PUT, "/v1/" + url, null, body(name, 4870, section), "authorization", "user"), 200);
        return url;
    }

    /** A public alias of {@code secured-app}, whose own roles admit only {@code user}, admitting {@code role}. */
    private void putAlias(String name, String role) {
        verify(send(HttpMethod.PUT, "/v1/aliases/public/" + name, null, """
                {"userRoles": ["%s"], "target": {"path": "applications/secured-app"}}""".formatted(role), "authorization", "admin"), 200);
    }

    private void acceptDeploymentConsent(String id) {
        String document = new JsonObject(send(HttpMethod.GET, "/v1/consent/" + id, null, "", "authorization", "roles:outsider")
                .body()).getJsonObject("consent").encode();
        verify(send(HttpMethod.POST, "/v1/consent/" + id, null, "{\"consent\": %s}".formatted(document),
                "authorization", "roles:outsider"), 200);
    }

    private Response decide(String app, String... rights) {
        List<String> quoted = new ArrayList<>();
        for (String right : rights) {
            quoted.add("\"" + right + "\"");
        }
        return send(HttpMethod.POST, "/v1/consent/" + app, null,
                "{\"resourceConsent\": {\"entries\": [{\"url\": \"*\", \"access\": [" + String.join(", ", quoted) + "]}]}}",
                "authorization", "user");
    }

    private Response decline(String app) {
        return send(HttpMethod.POST, "/v1/consent/" + app, null, "{\"resourceDecline\": true}", "authorization", "user");
    }

    private Response read(String path, String key) {
        return send(HttpMethod.GET, path, null, "", "api-key", key);
    }

    private Response write(String path, String key) {
        return upload(HttpMethod.PUT, path, null, "w", "api-key", key);
    }

    private <R> R throughTheApp(String app, String authorization, String channel, Function<String, R> withKey) {
        return throughTheApp(app, 4870, authorization, channel, withKey);
    }

    /** Calls the application as {@code authorization}, from the chat of {@code channel} when there is one; returns what its upstream did with its key. */
    private <R> R throughTheApp(String app, int port, String authorization, String channel, Function<String, R> withKey) {
        AtomicReference<R> result = new AtomicReference<>();
        try (TestWebServer server = new TestWebServer(port)) {
            server.map(HttpMethod.POST, "/chat/completions", request -> {
                result.set(withKey.apply(request.getHeader("Api-Key")));
                return completion();
            });
            String[] headers = channel == null
                    ? new String[] {"authorization", authorization, "Content-Type", "application/json"}
                    : new String[] {"authorization", authorization, Proxy.HEADER_CLIENT_CHANNEL_ID, channel, "Content-Type", "application/json"};
            verify(send(HttpMethod.POST, "/openai/deployments/%s/chat/completions".formatted(app), null, CHAT_BODY, headers), 200);
        }
        return result.get();
    }

    private static void assertCoded(Response response, String application) {
        assertEquals(403, response.status(), response.body());
        assertEquals("application/json", response.headers().entrySet().stream()
                .filter(header -> header.getKey().equalsIgnoreCase("Content-Type")).map(Map.Entry::getValue).findFirst().orElse(null));
        JsonObject error = new JsonObject(response.body()).getJsonObject("error");
        assertEquals("resource_consent_required", error.getString("code"));
        assertEquals("permission_error", error.getString("type"));
        assertEquals(List.of(application), error.getJsonArray("applications").getList());
    }

    private static void assertPlain(Response response) {
        assertEquals(403, response.status(), response.body());
        assertFalse(response.body().contains("resource_consent_required"), response.body());
    }

    private static void assertError(JsonNode answer) {
        assertNotNull(answer, "an answer");
        assertEquals(-32000, answer.get("error").get("code").asInt(), answer.toString());
    }

    // ---- the chat and the application's interact over the client channel ----

    private Interaction interact(String key, String body) {
        return interact(Map.of("api-key", key), body);
    }

    private Interaction interact(Map<String, String> headers, String body) {
        Interaction interaction = new Interaction();
        interaction.client = new SimpleSseClient("http://localhost:" + serverPort + "/v1/ops/client-channel/interact", headers, body, interaction);
        interaction.client.start();
        return interaction;
    }

    /** The answer of an {@code interact}: the first event of its stream. */
    private static class Interaction implements SimpleSseClient.SseEventListener {
        final CompletableFuture<JsonNode> answer = new CompletableFuture<>();
        SimpleSseClient client;

        @SneakyThrows
        @Override
        public void onEvent(SimpleSseClient.SseEvent event) {
            answer.complete(com.epam.aidial.core.server.util.ProxyUtil.MAPPER.readTree(event.data()));
        }

        @Override
        public void onError(Throwable t) {
        }

        @Override
        public void onClosed() {
        }

        @Override
        public void onConnect(HttpResponse<?> response) {
        }

        /** Null when nothing came in time. */
        @SneakyThrows
        JsonNode await() {
            try {
                return answer.get(3, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                return null;
            } finally {
                client.stop();
            }
        }
    }

    /** A chat subscribed to a channel of the user: it keeps the questions it gets and answers them on request. */
    private class Chat implements SimpleSseClient.SseEventListener, AutoCloseable {
        final CountDownLatch connected = new CountDownLatch(1);
        final AtomicReference<String> channelId = new AtomicReference<>();
        final BlockingQueue<JsonObject> questions = new LinkedBlockingQueue<>();
        final SimpleSseClient client = new SimpleSseClient("http://localhost:" + serverPort + "/v1/ops/client-channel/subscribe",
                Map.of("authorization", "user"), this);

        Chat() {
            client.start();
        }

        @Override
        public void onEvent(SimpleSseClient.SseEvent event) {
            questions.add(new JsonObject(event.data()));
        }

        @Override
        public void onError(Throwable t) {
        }

        @Override
        public void onClosed() {
        }

        @Override
        public void onConnect(HttpResponse<?> response) {
            channelId.set(response.headers().firstValue(Proxy.HEADER_CLIENT_CHANNEL_ID).orElse(null));
            connected.countDown();
        }

        @SneakyThrows
        String channelId() {
            assertTrue(connected.await(3, TimeUnit.SECONDS));
            return channelId.get();
        }

        @SneakyThrows
        JsonObject takeQuestion() {
            JsonObject question = questions.poll(3, TimeUnit.SECONDS);
            assertNotNull(question, "the chat gets a question");
            return question;
        }

        /** Sends an ordinary interaction over the channel: if it is the first thing the chat gets, nothing was sent before it. */
        void assertNothingReachedTheChat() {
            Interaction sentinel = interact(Map.of("authorization", "user", Proxy.HEADER_CLIENT_CHANNEL_ID, channelId()), SENTINEL);
            JsonObject first = takeQuestion();
            sentinel.client.stop();
            assertEquals("test/sentinel", first.getString("method"), "the chat got " + first);
        }

        void answer(JsonObject question, String result) {
            verify(send(HttpMethod.POST, "/v1/ops/client-channel/report", null,
                    new JsonObject().put("jsonrpc", "2.0").put("id", question.getString("id")).put("result", result).encode(),
                    "authorization", "user", Proxy.HEADER_CLIENT_CHANNEL_ID, channelId()), 200);
        }

        @Override
        public void close() {
            client.stop();
        }
    }
}
