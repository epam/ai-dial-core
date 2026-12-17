package com.epam.aidial.core.server.data;

import com.epam.aidial.core.config.KnownInterface;
import com.epam.aidial.core.config.Router;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.MultiMap;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * A router's verdicts for one request and how far Core got through their candidates. One request walks the
 * candidates in order, from one stage of its future chain to the next, so no two threads touch it at once. A new
 * verdict, asked for when every candidate so far failed, appends its candidates to the same list.
 */
@Getter
public class RouterDecision {

    /**
     * The router that decided, as configured when it was asked.
     */
    private final Router router;
    private final KnownInterface api;
    /**
     * The deployments the router named, in order of preference, each verdict's after the previous one's: the ones
     * that may serve the request, tried one after another until one serves it.
     */
    private final List<String> candidates;
    private final List<Attempt> attempts = new ArrayList<>();
    private long decideMs;
    private int decisions = 1;
    /**
     * The position in {@link #candidates} of the candidate being served now.
     */
    private int index;
    /**
     * True while the current candidate is being resolved and limit-checked: a refusal then skips to the next
     * candidate. Cleared once it passed, so a body or parse failure after that answers the client.
     */
    @Setter
    private boolean resolving = true;
    /**
     * True once the request was handed to the chosen deployment's interceptors: the deployment is then
     * called from another pass, which this one cannot fall back from.
     */
    private boolean closed;
    /**
     * True once a new verdict could not be had: the walk then answers the last failure instead of deciding again.
     */
    private boolean exhausted;
    /**
     * True once the current candidate failed and is in {@link #attempts}: no new verdict replaced it, so it is the
     * last attempt rather than one more.
     */
    private boolean currentFailed;
    /**
     * The key of the first decide request, invalidated once that request ended. A later decide request's key is a
     * copy of it, with the caller's identity, the execution path up to the router and the attachment grants.
     */
    @Setter
    private ApiKeyData firstDecideKey;
    /**
     * Serves {@link #current()} from the start of the deciding controller's flow, the resolve included: run for each
     * candidate that replaces a failed one.
     */
    @Setter
    private Runnable reenter;
    /**
     * The client's tree as it was before the first candidate, when the router was reached by an in-process call that
     * has no bytes to fall back to: each candidate that replaces a failed one starts from a copy of it. Null otherwise.
     */
    @Setter
    private ObjectNode clientTree;
    // where the router row sits in the call tree, fixed when the router answered
    @Setter
    private Hop hop;
    // the client response's headers before any candidate answered
    @Setter
    private MultiMap responseHeaders;
    // the router row is written, or left to the poller of the background job this request started
    private boolean rowTaken;
    // the name the answer's model carries: the alias the router was called through, null for the router's own
    @Setter
    private String answerName;

    public RouterDecision(Router router, KnownInterface api, List<String> candidates, long decideMs) {
        this.router = router;
        this.api = api;
        this.candidates = new ArrayList<>(candidates);
        this.decideMs = decideMs;
    }

    public String getRouterName() {
        return router.getName();
    }

    public String getAnswerName() {
        return answerName == null ? router.getName() : answerName;
    }

    public String current() {
        return candidates.get(index);
    }

    public boolean hasNext() {
        return !closed && index + 1 < candidates.size();
    }

    public boolean canRedecide(int maxDecisions) {
        return !closed && !exhausted && decisions < maxDecisions;
    }

    /**
     * Records why the current candidate was skipped and moves to the next one, which is resolved anew.
     */
    public void skip(int status, String reason) {
        skip(status, reason, false);
    }

    public void skip(int status, String reason, boolean received) {
        fail(status, reason, received);
        index++;
        currentFailed = false;
        resolving = true;
    }

    /**
     * Records why the current candidate failed without moving: the next candidate comes from a new verdict.
     */
    public void fail(int status, String reason, boolean received) {
        attempts.add(new Attempt(current(), status, reason, received, false));
        currentFailed = true;
    }

    /**
     * Appends a new verdict's candidates and moves to the first of them, which is resolved anew.
     */
    public void redecided(List<String> next, long ms) {
        index = candidates.size();
        candidates.addAll(next);
        decideMs += ms;
        decisions++;
        currentFailed = false;
        resolving = true;
    }

    public void exhaust() {
        exhausted = true;
    }

    public void close() {
        closed = true;
    }

    /**
     * True the first time only: the router row is written once, whichever terminal path asks for it.
     */
    public boolean takeRow() {
        if (rowTaken) {
            return false;
        }
        rowTaken = true;
        return true;
    }

    public void releaseRow() {
        rowTaken = false;
    }

    public AnalyticsDecision toAnalyticsDecision() {
        return new AnalyticsDecision(router.getName(), api.getValue(), List.copyOf(candidates), current(), decideMs, List.copyOf(attempts),
                decisions > 1 ? decisions : null);
    }

    /**
     * The {@code selection} object of the row of the deployment serving the current candidate: the candidates tried before
     * it, and it. A current candidate that failed with no new verdict to replace it is already among the attempts.
     */
    public Selection toSelection() {
        return new Selection(router.getName(), attempts.size() + (currentFailed ? 0 : 1));
    }

    /**
     * The {@code decision} object of the analytics row. {@code decisions} only when the request needed more than one.
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AnalyticsDecision(String router, String api, List<String> candidates, String deployment, long decideMs,
                                    List<Attempt> attempts, @JsonInclude(JsonInclude.Include.NON_NULL) Integer decisions) {

        /**
         * The {@code selection} object of the row of the deployment this decision names.
         */
        public Selection toSelection() {
            return new Selection(router, (attempts == null ? 0 : attempts.size()) + 1);
        }
    }

    /**
     * The {@code selection} object of the serving row: the router that decided and how many candidates were tried, across
     * every verdict, up to and including the one that served. 1 is the router's first pick; more is a fallback.
     */
    public record Selection(String router, int attempt) {
    }

    /**
     * The router row's own span, only in the analytics rows: the request's parent span is its parent, and the row of
     * the pass that asked the router is its child. {@code parentDeployment} and {@code executionPath} are those of a
     * direct call to the router.
     */
    public record Hop(String spanId, String parentSpanId, String parentDeployment, List<String> executionPath) {
    }

    /**
     * One candidate tried. {@code received}: its upstream had answered; {@code partial}: bytes of that answer had
     * reached the client. Both are left out when false.
     */
    public record Attempt(String deployment, int status, String reason,
                          @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean received,
                          @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean partial) {

        public Attempt(String deployment, int status, String reason) {
            this(deployment, status, reason, false, false);
        }
    }
}
