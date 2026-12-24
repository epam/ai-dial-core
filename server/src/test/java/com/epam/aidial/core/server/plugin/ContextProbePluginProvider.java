package com.epam.aidial.core.server.plugin;

import com.epam.aidial.core.plugin.Call;
import com.epam.aidial.core.plugin.HostDelegate;
import com.epam.aidial.core.plugin.Plugin;
import com.epam.aidial.core.plugin.PluginProvider;
import com.epam.aidial.core.plugin.PluginTarget;
import com.epam.aidial.core.plugin.Request;
import com.epam.aidial.core.plugin.Response;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.Span;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.streams.ReadStream;

import java.util.EnumSet;
import java.util.Set;

/**
 * Loaded from a plugin directory jar by {@code PluginContextApiTest}: it reports, in its answer, the thread context
 * class loader and the request's locals that its code and the async work it schedules see. Uses Shared and JDK classes
 * only, as a real plugin does.
 */
public class ContextProbePluginProvider implements PluginProvider {

    public static final String ID = "context-probe";
    // the key ContextManager keeps the request's ProxyContext under; its class is Core's, so only presence is checked
    private static final String PROXY_CONTEXT_KEY = "proxyContext";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "Reports the class loader and request locals its code sees";
    }

    @Override
    public Set<PluginTarget> targets() {
        return EnumSet.of(PluginTarget.MODEL);
    }

    @Override
    public ObjectNode settingsSchema() {
        return JsonNodeFactory.instance.objectNode().put("type", "object");
    }

    @Override
    public Plugin create(ObjectNode settings, Vertx vertx) {
        ObjectNode created = JsonNodeFactory.instance.objectNode();
        created.put("createLoader", ownLoader());
        created.put("createRequestLocal", requestLocal());
        Promise<Void> ticked = Promise.promise();
        vertx.setTimer(1, id -> {
            created.put("createTimerLoader", ownLoader());
            // a timer set up in create runs on the plugin's base context, which holds no request
            created.put("createTimerRequestLocal", requestLocal());
            ticked.complete();
        });
        return new Probe(vertx, created, ticked.future(), settings.path("target").asText());
    }

    private static boolean ownLoader() {
        return Thread.currentThread().getContextClassLoader() == ContextProbePluginProvider.class.getClassLoader();
    }

    private static boolean requestLocal() {
        Context context = Vertx.currentContext();
        return context != null && context.getLocal(PROXY_CONTEXT_KEY) != null;
    }

    private record Probe(Vertx vertx, ObjectNode created, Future<Void> ticked, String target) implements Plugin {

        @Override
        public Future<Response> handle(Request request, HostDelegate host) {
            ObjectNode seen = JsonNodeFactory.instance.objectNode();
            seen.put("handleLoader", ownLoader());
            seen.put("handleRequestLocal", requestLocal());
            seen.put("handleTraceId", Span.current().getSpanContext().getTraceId());

            Promise<Void> timer = Promise.promise();
            vertx.setTimer(1, id -> {
                seen.put("timerLoader", ownLoader());
                seen.put("timerRequestLocal", requestLocal());
                timer.complete();
            });
            // read on the worker thread, written to seen back on the call context
            Future<Void> blocking = vertx.executeBlocking(() -> new boolean[] {ownLoader(), requestLocal(), Thread.currentThread().isVirtual()}, false)
                    .map(result -> {
                        seen.put("blockingLoader", result[0]);
                        seen.put("blockingRequestLocal", result[1]);
                        seen.put("blockingVirtual", result[2]);
                        return null;
                    });
            Promise<Void> callRead = Promise.promise();
            host.call(new Call("/openai/deployments/" + target + "/chat/completions", request.headers(), request.bodyTree()))
                    .onFailure(callRead::fail)
                    .onSuccess(answer -> {
                        seen.put("callAnswerLoader", ownLoader());
                        seen.put("callStatus", answer.statusCode());
                        ReadStream<Buffer> body = answer.body();
                        body.handler(chunk -> seen.put("callBodyLoader", ownLoader()));
                        body.exceptionHandler(callRead::tryFail);
                        body.endHandler(ignored -> callRead.tryComplete());
                        body.resume();
                    });
            Context callContext = Vertx.currentContext();
            return Future.all(ticked, timer.future(), blocking, callRead.future()).map(ignored -> {
                seen.setAll(created);
                seen.put("answerOnCallContext", Vertx.currentContext() == callContext);
                return new Answer(new OneChunk(Buffer.buffer(seen.toString()), callContext));
            });
        }
    }

    private record Answer(OneChunk body) implements Response {

        @Override
        public int statusCode() {
            return 200;
        }

        @Override
        public MultiMap headers() {
            return MultiMap.caseInsensitiveMultiMap().add("Content-Type", "application/json");
        }

        @Override
        public void cancel() {
        }
    }

    /** One chunk, emitted on the plugin's call context once Core has set its handlers and asks for data. */
    private static final class OneChunk implements ReadStream<Buffer> {

        private final Buffer chunk;
        private final Context context;
        private Handler<Buffer> handler;
        private Handler<Void> endHandler;
        private boolean paused;
        private boolean done;

        OneChunk(Buffer chunk, Context context) {
            this.chunk = chunk;
            this.context = context;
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
            paused = true;
            return this;
        }

        @Override
        public ReadStream<Buffer> resume() {
            paused = false;
            schedule();
            return this;
        }

        @Override
        public ReadStream<Buffer> fetch(long amount) {
            return resume();
        }

        @Override
        public ReadStream<Buffer> endHandler(Handler<Void> endHandler) {
            this.endHandler = endHandler;
            schedule();
            return this;
        }

        private void schedule() {
            context.runOnContext(ignored -> {
                if (!done && !paused && handler != null && endHandler != null) {
                    done = true;
                    handler.handle(chunk);
                    endHandler.handle(null);
                }
            });
        }
    }
}
