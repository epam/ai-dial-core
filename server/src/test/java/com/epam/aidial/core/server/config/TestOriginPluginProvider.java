package com.epam.aidial.core.server.config;

import com.epam.aidial.core.plugin.Call;
import com.epam.aidial.core.plugin.HostDelegate;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.plugin.PluginTarget;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.plugin.Response;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.impl.ContextInternal;
import io.vertx.core.streams.ReadStream;
import lombok.SneakyThrows;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Origin plugin provider of id {@code test-origin}, registered on the test classpath. It answers like an HTTP
 * origin, by the path: a chat completion (SSE when the body asks for {@code stream}), an embedding list, a response
 * and its item operations, an Anthropic message and its token count. The setting {@code greeting} is the text it
 * answers with. Client headers, which Core forwards to an origin, steer the other cases:
 * <ul>
 *   <li>{@code X-Test-Status: <code>} answers that status;</li>
 *   <li>{@code X-Test-Status-For-Endpoint: <endpoint>=<code>} answers that status to the call for that upstream;</li>
 *   <li>{@code X-Test-Fail: call} fails the call, and {@code X-Test-Fail: null} completes it with no answer;</li>
 *   <li>{@code X-Test-Hold} streams one event every 100 ms until {@link Response#cancel()}, as a long answer does, and
 *   so does a {@code GET} of a stored response with {@code stream=true};</li>
 *   <li>{@code X-Test-Call: <path>} calls that path through the host with the request's {@code bodyTree} and relays the
 *   call's answer, a cancel of it counted in {@link #CANCELLED} and passed on. The call carries every header but the
 *   {@code X-Test-Call*} ones, so a plugin of this id serving the target does not call again;</li>
 *   <li>{@code X-Test-Call-Again} makes the call carry the {@code X-Test-Call*} headers too, so such a target calls again;</li>
 *   <li>{@code X-Test-Call-Model: <name>} sets {@code model} in the tree first;</li>
 *   <li>{@code X-Test-Call-Method: <method>} makes the call with that method, without a body for a method other than
 *   {@code POST} unless {@code X-Test-Call-With-Body} is set;</li>
 *   <li>{@code X-Test-Call-Cancel} cancels the call after its first chunk and answers a chat completion itself;</li>
 *   <li>{@code X-Test-Encode: gzip|deflate} answers the body compressed with that {@code Content-Encoding}, one chunk
 *   per event as an upstream's flushes do, {@code gzip-truncated} cuts the gzip stream before its end and
 *   {@code gzip-invalid} answers bytes that are no gzip;</li>
 *   <li>{@code X-Test-Await-Cancel} answers nothing until the host says the request is cancelled, then counts it in
 *   {@link #TOLD_CANCELLED} and fails the call.</li>
 * </ul>
 * On {@code POST /decide}, the request of a router in decision mode, it speaks the decide protocol and records the
 * request in {@link #DECIDED}, steered by these client headers:
 * <ul>
 *   <li>{@code X-Test-Decide: <name>[,<name>]} answers {@code {"candidates": [...]}}, and {@code X-Test-Redecide} the
 *   same once {@code X-DIAL-ROUTER-ATTEMPTS} is present;</li>
 *   <li>{@code X-Test-Decide-Status: <code>} with {@code X-Test-Decide-Body: <json>} answers that status and body;</li>
 *   <li>{@code X-Test-Decide-Stall-Body} answers {@code 200} and never ends the body;</li>
 *   <li>{@code X-Test-Decide-Delay-Ms: <ms>} answers after that delay;</li>
 *   <li>{@code X-Test-Decide-Strip} removes {@code messages} from its body tree first;</li>
 *   <li>{@code X-Test-Decide-Call: <path>} calls that path through the host and answers once the call's answer ended;
 *   {@code X-Test-Decide-Call-Stream: <path>} starts a streamed call and answers without waiting;</li>
 *   <li>on a notice, {@code X-Test-Notice-Call: <path>} calls that path through the host first;</li>
 *   <li>{@code X-Test-Decide-Call-Method} and {@code X-Test-Notice-Call-Method: <method>} make those calls with that
 *   method, without a body for a method other than {@code POST}.</li>
 * </ul>
 * {@code X-Test-Fail: call} and {@code X-Test-Await-Cancel} apply to a decide request too.
 * The setting {@code failCreate: true} makes {@link #create} throw, {@code createNull: true} return null,
 * {@code mutateSettings: true} change the settings it gets, {@code createMillis: <ms>} take that long, and
 * {@code closeFails: true} makes the plugin's
 * {@link Plugin#close} throw once it is recorded in {@link #CLOSED}. Tests clear the recorded state with
 * {@link #reset}.
 */
public class TestOriginPluginProvider implements PluginProvider {

    public static final String ID = "test-origin";

    /**
     * Every request a {@code test-origin} plugin was called with, oldest first.
     */
    public static final List<Request> REQUESTS = new CopyOnWriteArrayList<>();
    public static final AtomicInteger CANCELLED = new AtomicInteger();
    /**
     * The value of {@link #CANCELLED} when each request arrived, in the order of {@link #REQUESTS}.
     */
    public static final List<Integer> CANCELLED_BEFORE = new CopyOnWriteArrayList<>();
    /**
     * The host and the Vert.x context of each request, in the order of {@link #REQUESTS}, for a call a test makes later.
     */
    public static final List<Host> HOSTS = new CopyOnWriteArrayList<>();
    /**
     * The {@code Vertx} the last plugin was created with.
     */
    public static final AtomicReference<Vertx> CREATED_WITH = new AtomicReference<>();
    /**
     * Whether the last plugin was created on a duplicated context, a request's own.
     */
    public static final AtomicBoolean CREATED_ON_DUPLICATE = new AtomicBoolean();
    /**
     * How many requests the host told it were cancelled before it answered.
     */
    public static final AtomicInteger TOLD_CANCELLED = new AtomicInteger();
    /**
     * Every plugin closed, oldest first.
     */
    public static final List<Closed> CLOSED = new CopyOnWriteArrayList<>();
    /**
     * Every decide or notice request a {@code test-origin} plugin was called with, oldest first. Their hosts are in
     * {@link #HOSTS} too.
     */
    public static final List<Decided> DECIDED = new CopyOnWriteArrayList<>();

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CALL_BODY = "{\"messages\":[{\"role\":\"user\",\"content\":\"ask\"}]}";

    public static void reset() {
        REQUESTS.clear();
        CANCELLED.set(0);
        CANCELLED_BEFORE.clear();
        HOSTS.clear();
        TOLD_CANCELLED.set(0);
        CLOSED.clear();
        DECIDED.clear();
        CREATED_ON_DUPLICATE.set(false);
    }

    @Override
    public String id() {
        return ID;
    }

    /**
     * Only {@code router}, though models and applications name its entries: targets are a hint Core does not check.
     */
    @Override
    public Set<PluginTarget> targets() {
        return EnumSet.of(PluginTarget.ROUTER);
    }

    @Override
    public List<Problem> validate(ObjectNode settings) {
        JsonNode greeting = settings.get("greeting");
        return greeting == null || greeting.isTextual() ? List.of() : List.of(new Problem("greeting", "greeting must be a string"));
    }

    @Override
    public Plugin create(ObjectNode settings, Vertx vertx) {
        CREATED_WITH.set(vertx);
        ContextInternal current = ContextInternal.current();
        CREATED_ON_DUPLICATE.set(current != null && current.isDuplicate());
        long createMillis = settings.path("createMillis").asLong();
        if (createMillis > 0) {
            try {
                Thread.sleep(createMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (settings.path("mutateSettings").asBoolean()) {
            settings.put("mutated", true);
        }
        if (settings.path("failCreate").asBoolean()) {
            throw new IllegalStateException("test-origin was told not to start");
        }
        if (settings.path("createNull").asBoolean()) {
            return null;
        }
        return new TestPlugin(settings.path("greeting").asText("ok"), settings.path("closeFails").asBoolean());
    }

    private record TestPlugin(String greeting, boolean closeFails) implements Plugin {

        @Override
        public Future<Response> handle(Request request, HostDelegate host) {
            return answer(request, host, greeting).map(response -> encoded(request.headers().get("X-Test-Encode"), response));
        }

        @Override
        public void close() {
            CLOSED.add(new Closed(greeting, Context.isOnEventLoopThread()));
            if (closeFails) {
                throw new IllegalStateException("test-origin was told not to close");
            }
        }
    }

    private static Future<Response> answer(Request request, HostDelegate host, String greeting) {
        if (request.uri().endsWith("/decide")) {
            return decide(request, host);
        }
        CANCELLED_BEFORE.add(CANCELLED.get());
        REQUESTS.add(request);
        HOSTS.add(new Host(host, Vertx.currentContext()));
        MultiMap headers = request.headers();
        String callPath = headers.get("X-Test-Call");
        if (callPath != null) {
            return call(request, host, callPath, greeting);
        }
        if (headers.contains("X-Test-Await-Cancel")) {
            return host.cancelled().compose(ignored -> {
                TOLD_CANCELLED.incrementAndGet();
                return Future.failedFuture(new IllegalStateException("test-origin stopped: its client went away"));
            });
        }
        if ("call".equals(headers.get("X-Test-Fail"))) {
            return Future.failedFuture(new IllegalStateException("test-origin failed the call"));
        }
        if ("null".equals(headers.get("X-Test-Fail"))) {
            return Future.succeededFuture(null);
        }
        int status = status(headers);
        if (status != 200) {
            return Future.succeededFuture(json(status, "{\"error\":{\"message\":\"test-origin answered " + status + "\"}}"));
        }
        String path = request.uri().split("\\?", 2)[0];
        if (path.endsWith("/chat/completions") || path.endsWith("/completions")) {
            return Future.succeededFuture(isStreaming(request.body()) ? chatStream(greeting, headers.contains("X-Test-Hold")) : json(200, chat(greeting)));
        }
        if (path.endsWith("/embeddings")) {
            return Future.succeededFuture(json(200, """
                    {"object":"list","data":[{"object":"embedding","index":0,"embedding":[0.1]}],
                     "usage":{"prompt_tokens":1,"total_tokens":1}}"""));
        }
        if (path.equals("/openai/v1/responses")) {
            return Future.succeededFuture(json(200, """
                    {"id":"plugin-resp-1","object":"response","status":"completed",
                     "output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"%s"}]}],
                     "usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15}}""".formatted(greeting)));
        }
        if (path.startsWith("/openai/v1/responses/")) {
            String id = path.substring("/openai/v1/responses/".length()).replace("/cancel", "");
            String state = path.endsWith("/cancel") ? "cancelled" : "completed";
            if (request.method() == HttpMethod.GET && request.uri().contains("stream=true")) {
                return Future.succeededFuture(itemStream(id));
            }
            return Future.succeededFuture(request.method() == HttpMethod.DELETE
                    ? json(200, "{\"id\":\"%s\",\"object\":\"response\",\"deleted\":true}".formatted(id))
                    : json(200, "{\"id\":\"%s\",\"object\":\"response\",\"status\":\"%s\"}".formatted(id, state)));
        }
        if (path.equals("/anthropic/v1/messages/count_tokens")) {
            return Future.succeededFuture(json(200, "{\"input_tokens\":10}"));
        }
        if (path.equals("/anthropic/v1/messages")) {
            return Future.succeededFuture(json(200, """
                    {"id":"msg_1","type":"message","role":"assistant","model":"app","content":[{"type":"text","text":"%s"}],
                     "stop_reason":"end_turn","usage":{"input_tokens":10,"output_tokens":5}}""".formatted(greeting)));
        }
        return Future.succeededFuture(json(404, "{\"error\":{\"message\":\"test-origin serves no " + path + "\"}}"));
    }

    private static Future<Response> call(Request request, HostDelegate host, String path, String greeting) {
        ObjectNode body = request.bodyTree();
        String model = request.headers().get("X-Test-Call-Model");
        if (model != null) {
            body.put("model", model);
        }
        MultiMap headers = MultiMap.caseInsensitiveMultiMap();
        request.headers().forEach(header -> {
            if (request.headers().contains("X-Test-Call-Again")
                    || !header.getKey().regionMatches(true, 0, "X-Test-Call", 0, "X-Test-Call".length())) {
                headers.add(header.getKey(), header.getValue());
            }
        });
        HttpMethod callMethod = method(request.headers(), "X-Test-Call-Method");
        boolean withBody = callMethod.equals(HttpMethod.POST) || request.headers().contains("X-Test-Call-With-Body");
        Future<Response> answer = host.call(new Call(callMethod, path, headers, withBody ? body : null));
        if (!request.headers().contains("X-Test-Call-Cancel")) {
            return answer.map(Relay::new);
        }
        return answer.compose(called -> {
            Promise<Response> own = Promise.promise();
            called.body().handler(chunk -> {
                if (!own.future().isComplete()) {
                    called.cancel();
                    own.complete(json(200, chat(greeting)));
                }
            });
            return own.future();
        });
    }

    private static Future<Response> decide(Request request, HostDelegate host) {
        Decided decided = new Decided(request, new AtomicBoolean(), Promise.promise(), new CopyOnWriteArrayList<>());
        DECIDED.add(decided);
        HOSTS.add(new Host(host, Vertx.currentContext()));
        host.cancelled().onComplete(ignored -> decided.cancelled().set(true));
        Future<Response> answer;
        try {
            answer = verdict(request, host, decided);
        } catch (RuntimeException e) {
            answer = Future.failedFuture(e);
        }
        return answer.onComplete(ignored -> decided.settled().tryComplete());
    }

    private static Future<Response> verdict(Request request, HostDelegate host, Decided decided) {
        MultiMap headers = request.headers();
        Context context = Vertx.currentContext();
        if (headers.contains("X-DIAL-ROUTER-NOTICE")) {
            String path = headers.get("X-Test-Notice-Call");
            return (path == null ? Future.<Void>succeededFuture()
                    : callThrough(host, method(headers, "X-Test-Notice-Call-Method"), path, false, decided)).map(ignored -> json(200, "{}"));
        }
        if ("call".equals(headers.get("X-Test-Fail"))) {
            return Future.failedFuture(new IllegalStateException("test-origin failed the decision"));
        }
        if (headers.contains("X-Test-Await-Cancel")) {
            return host.cancelled().compose(ignored -> {
                TOLD_CANCELLED.incrementAndGet();
                return Future.failedFuture(new IllegalStateException("test-origin stopped: the decision was cancelled"));
            });
        }
        if (headers.contains("X-Test-Decide-Stall-Body")) {
            return Future.succeededFuture(new Answer(200, MultiMap.caseInsensitiveMultiMap().add("Content-Type", "application/json"),
                    new ChunkStream(new ArrayDeque<>(), false, true)));
        }
        if (headers.contains("X-Test-Decide-Strip") && request.bodyTree() != null) {
            request.bodyTree().remove("messages");
        }
        String streamed = headers.get("X-Test-Decide-Call-Stream");
        if (streamed != null) {
            callThrough(host, HttpMethod.POST, streamed, true, decided);
        }
        String path = headers.get("X-Test-Decide-Call");
        Future<Void> before = path == null ? Future.succeededFuture()
                : callThrough(host, method(headers, "X-Test-Decide-Call-Method"), path, false, decided);
        String delay = headers.get("X-Test-Decide-Delay-Ms");
        if (delay != null) {
            before = before.compose(ignored -> {
                Promise<Void> waited = Promise.promise();
                context.owner().setTimer(Long.parseLong(delay), timer -> waited.complete());
                return waited.future();
            });
        }
        String status = headers.get("X-Test-Decide-Status");
        return before.map(ignored -> status != null
                ? json(Integer.parseInt(status), headers.get("X-Test-Decide-Body"))
                : json(200, "{\"candidates\":" + candidates(headers) + "}"));
    }

    private static String candidates(MultiMap headers) {
        String names = headers.contains("X-DIAL-ROUTER-ATTEMPTS") && headers.contains("X-Test-Redecide")
                ? headers.get("X-Test-Redecide") : headers.get("X-Test-Decide");
        List<String> quoted = names == null ? List.of() : Arrays.stream(names.split(",")).map(name -> "\"" + name.trim() + "\"").toList();
        return "[" + String.join(",", quoted) + "]";
    }

    /**
     * Calls {@code path} through the host with {@code method}, a {@code POST} with a small chat body of its own, and
     * records how the call's answer ended and its body. The future completes when that answer has ended or failed.
     */
    private static Future<Void> callThrough(HostDelegate host, HttpMethod method, String path, boolean stream, Decided decided) {
        DecideCall call = new DecideCall(path, new AtomicReference<>("sent"), new StringBuffer());
        decided.calls().add(call);
        ObjectNode body = null;
        if (method.equals(HttpMethod.POST)) {
            try {
                body = (ObjectNode) MAPPER.readTree(CALL_BODY);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            if (stream) {
                body.put("stream", true);
            }
        }
        Promise<Void> done = Promise.promise();
        host.call(new Call(method, path, MultiMap.caseInsensitiveMultiMap(), body)).onComplete(result -> {
            if (result.failed()) {
                call.outcome().set("failed: " + result.cause().getMessage());
                done.complete();
                return;
            }
            Response answer = result.result();
            call.outcome().set(Integer.toString(answer.statusCode()));
            answer.body().exceptionHandler(error -> {
                call.outcome().set(answer.statusCode() + " failed");
                done.tryComplete();
            }).endHandler(ignored -> {
                call.outcome().set(answer.statusCode() + " ended");
                done.tryComplete();
            }).handler(chunk -> call.body().append(chunk.toString()));
        });
        return done.future();
    }

    private static HttpMethod method(MultiMap headers, String name) {
        String method = headers.get(name);
        return method == null ? HttpMethod.POST : HttpMethod.valueOf(method);
    }

    private static int status(MultiMap headers) {
        String forEndpoint = headers.get("X-Test-Status-For-Endpoint");
        if (forEndpoint != null) {
            String[] parts = forEndpoint.split("=", 2);
            return parts[0].equals(headers.get("X-UPSTREAM-ENDPOINT")) ? Integer.parseInt(parts[1]) : 200;
        }
        String status = headers.get("X-Test-Status");
        return status == null ? 200 : Integer.parseInt(status);
    }

    private static boolean isStreaming(Buffer body) {
        if (body.length() == 0) {
            return false;
        }
        try {
            return MAPPER.readTree(body.getBytes()).path("stream").asBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    private static String chat(String greeting) {
        return """
                {"id":"chatcmpl-1","object":"chat.completion","created":0,"model":"test",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""".formatted(greeting);
    }

    // a streamed GET of a stored response, held open as X-Test-Hold holds a chat stream
    private static Response itemStream(String id) {
        Deque<Buffer> events = new ArrayDeque<>();
        events.add(Buffer.buffer("event: response.in_progress\ndata: {\"type\":\"response.in_progress\",\"response\":"
                + "{\"id\":\"" + id + "\",\"object\":\"response\",\"status\":\"in_progress\"}}\n\n"));
        return new Answer(200, MultiMap.caseInsensitiveMultiMap().add("Content-Type", "text/event-stream"),
                new ChunkStream(events, true));
    }

    private static Response chatStream(String greeting, boolean hold) {
        Deque<Buffer> events = new ArrayDeque<>();
        events.add(event("{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"test\","
                + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"" + greeting + "\"}}]}"));
        if (!hold) {
            events.add(event("{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"test\","
                    + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"!\"}}]}"));
            events.add(event("{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"test\","
                    + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}}"));
            events.add(Buffer.buffer("data: [DONE]\n\n"));
        }
        return new Answer(200, MultiMap.caseInsensitiveMultiMap().add("Content-Type", "text/event-stream"),
                new ChunkStream(events, hold));
    }

    private static Buffer event(String data) {
        return Buffer.buffer("data: " + data + "\n\n");
    }

    private static Response encoded(String encoding, Response response) {
        if (encoding == null || !(response instanceof Answer plain)) {
            return response;
        }
        var chunks = new ArrayDeque<Buffer>();
        if (encoding.equals("gzip-invalid")) {
            chunks.add(Buffer.buffer("this is not a gzip stream"));
        } else {
            chunks.addAll(compress(encoding.startsWith("gzip"), plain.body().chunks));
            if (encoding.equals("gzip-truncated")) {
                chunks.removeLast();
            }
        }
        var headers = MultiMap.caseInsensitiveMultiMap().addAll(plain.headers())
                .set("Content-Encoding", encoding.startsWith("gzip") ? "gzip" : "deflate");
        return new Answer(plain.statusCode(), headers, new ChunkStream(chunks, false));
    }

    // a chunk of the result for each flush, then the chunk that ends the compressed stream
    @SneakyThrows
    private static List<Buffer> compress(boolean gzip, Collection<Buffer> events) {
        var compressed = new ByteArrayOutputStream();
        var chunks = new ArrayList<Buffer>();
        try (var stream = gzip ? new GZIPOutputStream(compressed, true) : new DeflaterOutputStream(compressed, true)) {
            for (var event : events) {
                stream.write(event.getBytes());
                stream.flush();
                chunks.add(Buffer.buffer(compressed.toByteArray()));
                compressed.reset();
            }
        }
        chunks.add(Buffer.buffer(compressed.toByteArray()));
        return chunks;
    }

    private static Response json(int status, String body) {
        Deque<Buffer> chunks = new ArrayDeque<>();
        chunks.add(Buffer.buffer(body));
        return new Answer(status, MultiMap.caseInsensitiveMultiMap().add("Content-Type", "application/json"),
                new ChunkStream(chunks, false));
    }

    public record Host(HostDelegate host, Context context) {
    }

    /**
     * A decide or notice request: whether the host reported it cancelled, when the plugin's answer settled, and the
     * calls the plugin made through its host while answering it.
     */
    public record Decided(Request request, AtomicBoolean cancelled, Promise<Void> settled, List<DecideCall> calls) {
    }

    /**
     * A call a deciding plugin made: {@code sent}, then the answer's status, then {@code <status> ended} or
     * {@code <status> failed} as its body ended, or {@code failed: <message>} when the call itself failed; and the
     * answer's body as it arrived.
     */
    public record DecideCall(String path, AtomicReference<String> outcome, StringBuffer body) {
    }

    /**
     * A closed plugin: its {@code greeting}, and whether it was closed on an event loop.
     */
    public record Closed(String greeting, boolean onEventLoop) {
    }

    /**
     * A call's answer relayed as the plugin's own.
     */
    private record Relay(Response called) implements Response {

        @Override
        public int statusCode() {
            return called.statusCode();
        }

        @Override
        public MultiMap headers() {
            return called.headers();
        }

        @Override
        public ReadStream<Buffer> body() {
            return called.body();
        }

        @Override
        public void cancel() {
            CANCELLED.incrementAndGet();
            called.cancel();
        }
    }

    private record Answer(int statusCode, MultiMap headers, ChunkStream body) implements Response {
        @Override
        public void cancel() {
            CANCELLED.incrementAndGet();
            body.cancelled = true;
        }
    }

    /**
     * Emits its chunks on the context it was created on, once a handler is set and while there is demand, then ends.
     * One that holds never ends: it adds an event every 100 ms until it is cancelled.
     */
    private static final class ChunkStream implements ReadStream<Buffer> {

        private final Context context = Vertx.currentContext();
        private final Deque<Buffer> chunks;
        private final boolean hold;
        // emits its chunks and then neither adds nor ends: a body that stalls
        private final boolean stall;
        private Handler<Buffer> handler;
        private Handler<Void> endHandler;
        private long demand = Long.MAX_VALUE;
        private boolean ended;
        private boolean ticking;
        volatile boolean cancelled;

        ChunkStream(Deque<Buffer> chunks, boolean hold) {
            this(chunks, hold, false);
        }

        ChunkStream(Deque<Buffer> chunks, boolean hold, boolean stall) {
            this.chunks = chunks;
            this.hold = hold;
            this.stall = stall;
        }

        @Override
        public ReadStream<Buffer> exceptionHandler(Handler<Throwable> handler) {
            return this;
        }

        @Override
        public ReadStream<Buffer> handler(Handler<Buffer> handler) {
            this.handler = handler;
            schedule();
            return this;
        }

        @Override
        public ReadStream<Buffer> pause() {
            demand = 0;
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            return fetch(Long.MAX_VALUE);
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            demand = amount == Long.MAX_VALUE || demand + amount < 0 ? Long.MAX_VALUE : demand + amount;
            schedule();
            return this;
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            this.endHandler = endHandler;
            schedule();
            return this;
        }

        private void schedule() {
            context.runOnContext(ignored -> drain());
        }

        private void drain() {
            while (handler != null && demand > 0 && !chunks.isEmpty()) {
                if (demand != Long.MAX_VALUE) {
                    demand--;
                }
                handler.handle(chunks.poll());
            }
            if (hold && !ticking) {
                ticking = true;
                context.owner().setPeriodic(100, timer -> {
                    if (cancelled) {
                        context.owner().cancelTimer(timer);
                        return;
                    }
                    chunks.add(event("{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":0,\"model\":\"test\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\".\"}}]}"));
                    drain();
                });
            }
            if (chunks.isEmpty() && !hold && !stall && !ended && handler != null && endHandler != null) {
                ended = true;
                endHandler.handle(null);
            }
        }
    }
}
