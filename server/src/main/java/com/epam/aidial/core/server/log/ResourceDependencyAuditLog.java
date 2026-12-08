package com.epam.aidial.core.server.log;

import com.epam.aidial.core.config.ResourceDependency;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.consent.Consent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.epam.aidial.core.server.log.AuditLogSanitizer.actorEvidence;
import static com.epam.aidial.core.server.log.AuditLogSanitizer.outcomeOf;
import static com.epam.aidial.core.server.log.AuditLogSanitizer.reasonOf;
import static com.epam.aidial.core.server.log.AuditLogSanitizer.sanitizeToken;

/**
 * Distinct audit stream for resource-dependency events (admin consent decisions, and the
 * request-start grant/denial/runtime-fail outcomes that land with the resolver). Kept separate
 * from the OBO stream so operators can route/retain it independently. Never logs credential
 * material or resource content — only identities, targets and outcomes.
 */
public final class ResourceDependencyAuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("DIAL_RESOURCE_DEPS_AUDIT");

    private ResourceDependencyAuditLog() {
    }

    /**
     * One event per administrator decision on an application's declared resource dependencies.
     * {@code declaration} is the snapshot in force for the decision — the current declaration on
     * grant, the withdrawn record on withdraw — so the audit line always carries what was approved.
     */
    public static void consent(ProxyContext context, String applicationId, String action,
                               List<Consent.ResourceEntry> declaration, Throwable error) {
        logDecision("resource_dependency_consent", "admin_user_id", context, applicationId, action, declaration, error);
    }

    /**
     * One event per user decision on an application's resource entries: the entries decided on a decision, the
     * entries removed on a revocation.
     */
    public static void userConsent(ProxyContext context, String applicationId, String action,
                                   List<Consent.ResourceEntry> entries, Throwable error) {
        logDecision("resource_dependency_user_consent", "user_id", context, applicationId, action, entries, error);
    }

    private static void logDecision(String event, String deciderField, ProxyContext context, String applicationId, String action,
                                    List<Consent.ResourceEntry> entries, Throwable error) {
        String targets = entries == null ? "" : targetsOf(entries);
        String accessTypes = entries == null ? "" : accessTypesOf(entries);
        AUDIT.info("event={} action={} outcome={} actor={} {}={} application_id={} targets={} access_types={} trace_id={}{}",
                event, sanitizeToken(action), outcomeOf(error), actorEvidence(context), deciderField,
                sanitizeToken(context.getInitiatorId()), sanitizeToken(applicationId),
                targets, accessTypes, context.getTraceId(), reasonOf(error));
    }

    /** One event per run whose declared dependencies resolved into grants, listing what was granted. */
    public static void grant(ProxyContext context, String applicationId, List<Consent.ResourceEntry> granted) {
        logRun("resource_dependency_grant", "SUCCESS", context, applicationId, granted);
    }

    /**
     * One event per request in which the star of an application that declared no list, or whose star was not covered at issue, gave its rights to a check: the
     * key was issued without a covered star, so it leaves no grant line.
     */
    public static void starUse(ProxyContext context, String applicationId, ResourceDependency star) {
        logRun("resource_dependency_star_use", "SUCCESS", context, applicationId, Consent.toResourceEntries(List.of(star)));
    }

    /**
     * One event per run listing declared targets that did not resolve: the initiator cannot reach them with the declared
     * rights, the declaration is not admin-consented, or there is no per-request key to deliver grants into.
     */
    public static void denial(ProxyContext context, String applicationId, List<Consent.ResourceEntry> unresolved) {
        logRun("resource_dependency_denial", "DENIED", context, applicationId, unresolved);
    }

    private static void logRun(String event, String outcome, ProxyContext context, String applicationId,
                               List<Consent.ResourceEntry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        AUDIT.info("event={} outcome={} actor={} user_id={} application_id={} source_deployment={} targets={} "
                        + "access_types={} trace_id={}",
                event, outcome, actorEvidence(context), sanitizeToken(context.getUserId()), sanitizeToken(applicationId),
                sourceDeployment(context), targetsOf(entries), accessTypesOf(entries), context.getTraceId());
    }

    /** One event when a required dependency failed to resolve and the call is rejected. */
    public static void runtimeFail(ProxyContext context, String applicationId, List<String> requiredFailures, String reason) {
        AUDIT.info("event=resource_dependency_runtime_fail outcome=RUNTIME_FAIL actor={} user_id={} "
                        + "application_id={} source_deployment={} targets={} trace_id={} reason=\"{}\"",
                actorEvidence(context), sanitizeToken(context.getUserId()), sanitizeToken(applicationId),
                sourceDeployment(context),
                requiredFailures.stream().map(AuditLogSanitizer::sanitizeToken)
                        .collect(Collectors.joining(",")),
                context.getTraceId(), reason);
    }

    /** One event when the user's own call is refused before the start for want of the user's consent to these applications. */
    public static void consentRequired(ProxyContext context, String applicationId, List<String> applications) {
        AUDIT.info("event=resource_dependency_consent_required outcome=CONSENT_REQUIRED actor={} user_id={} "
                        + "application_id={} source_deployment={} applications={} trace_id={}",
                actorEvidence(context), sanitizeToken(context.getUserId()), sanitizeToken(applicationId),
                sourceDeployment(context),
                applications.stream().map(AuditLogSanitizer::sanitizeToken).collect(Collectors.joining(",")),
                context.getTraceId());
    }

    /** One event when a key's access to {@code resource} is refused for want of the user's consent, which the application may ask for. */
    public static void consentRequiredDuringCall(ProxyContext context, String applicationId, List<String> applications, String resource) {
        AUDIT.info("event=resource_dependency_consent_required outcome=CONSENT_REQUIRED actor={} user_id={} "
                        + "application_id={} source_deployment={} applications={} resource={} trace_id={}",
                actorEvidence(context), sanitizeToken(context.getUserId()), sanitizeToken(applicationId),
                sourceDeployment(context),
                applications.stream().map(AuditLogSanitizer::sanitizeToken).collect(Collectors.joining(",")),
                sanitizeToken(resource), context.getTraceId());
    }

    /** One event when Core asks the user for the key's application ({@code ASKED}), or answers {@code denied} from the user's No ({@code DENIED}). */
    public static void consentAsked(ProxyContext context, String applicationId, String outcome) {
        AUDIT.info("event=resource_dependency_consent_asked outcome={} actor={} user_id={} application_id={} source_deployment={} trace_id={}",
                outcome, actorEvidence(context), sanitizeToken(context.getUserId()), sanitizeToken(applicationId),
                sourceDeployment(context), context.getTraceId());
    }

    private static String targetsOf(List<Consent.ResourceEntry> entries) {
        return entries.stream()
                .map(Consent.ResourceEntry::getUrl)
                .map(AuditLogSanitizer::sanitizeToken)
                .collect(Collectors.joining(","));
    }

    private static String accessTypesOf(List<Consent.ResourceEntry> entries) {
        return entries.stream()
                .flatMap(entry -> entry.getAccess().stream())
                .filter(Objects::nonNull)
                .map(Enum::name)
                .distinct()
                .collect(Collectors.joining(","));
    }

    /**
     * The immediate caller: "root" when no deployment is calling; on an intercepted call, the last interceptor.
     */
    private static String sourceDeployment(ProxyContext context) {
        String deployment = context.getSourceDeployment();
        return deployment == null ? "root" : sanitizeToken(deployment);
    }
}
