package com.epam.aidial.core.server.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Alias;
import com.epam.aidial.core.config.AliasPresentation;
import com.epam.aidial.core.config.AliasTarget;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.config.Deployment;
import com.epam.aidial.core.config.DeploymentInterface;
import com.epam.aidial.core.config.Interceptor;
import com.epam.aidial.core.config.InterfaceMode;
import com.epam.aidial.core.config.InterfaceType;
import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ResourceAccessType;
import com.epam.aidial.core.config.Translator;
import com.epam.aidial.core.config.TranslatorRef;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.alias.AliasService;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.exception.ResourceNotFoundException;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DeploymentServiceTest {

    @Mock
    private EncryptionService encryptionService;

    @Mock
    private ApplicationService applicationService;

    @Mock
    private AccessService accessService;

    @Mock
    private ProxyContext context;

    @Mock
    private Config config;

    @Mock
    private ApplicationSchemaService applicationSchemaService;

    @Mock
    private AliasService aliasService;

    @InjectMocks
    private DeploymentService service;

    @BeforeEach
    public void beforeEach() {
        when(context.getConfig()).thenReturn(config);
    }

    @Test
    public void testFindDeployment_WhenDeploymentExistsInConfig() {
        Application application = new Application();
        when(config.selectDeployment("id")).thenReturn(application);

        Deployment deployment = service.findDeployment(context, "id");
        assertEquals(application, deployment);
    }

    @Test
    public void testFindDeployment_WhenDeploymentExistsInConfigButItNotPermitted() {
        Application application = new Application();
        application.setUserRoles(Set.of("power-user"));
        when(config.selectDeployment("id")).thenReturn(application);
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());

        assertThrows(PermissionDeniedException.class, () -> service.findDeployment(context, "id"));
    }

    @Test
    public void testFindDeployment_WhenCustomAppHasInvalidPath() {

        assertThrows(ResourceNotFoundException.class, () -> service.findDeployment(context, "my/application/id"));
    }

    @Test
    public void testFindDeployment_WhenCustomAppIsFolder() {

        assertThrows(ResourceNotFoundException.class, () -> service.findDeployment(context, "applications/public/my-app/"));
    }

    @Test
    public void testFindDeployment_WhenAccessDenied() {

        assertThrows(PermissionDeniedException.class, () -> service.findDeployment(context, "files/public/my-app"));
    }

    @Test
    public void testFindDeployment_WhenCustomAppHasNoAccess() {
        when(accessService.hasReadAccess(any(ResourceDescriptor.class), eq(context))).thenReturn(false);
        assertThrows(PermissionDeniedException.class, () -> service.findDeployment(context, "applications/public/my-app"));
    }

    @Test
    public void testFindDeployment_Success() {
        when(accessService.hasReadAccess(any(ResourceDescriptor.class), eq(context))).thenReturn(true);
        Application application = new Application();
        when(applicationService.getApplication(any(ResourceDescriptor.class))).thenReturn(Pair.of(new ResourceItemMetadata(), application));

        Deployment deployment = service.findDeployment(context, "applications/public/my-app");

        assertEquals(application, deployment);
    }

    /**
     * The access {@link AliasService#hasConfigAccess} answers for an alias with {@code userRoles}; null, decided by the
     * target, for one without.
     */
    private void stubConfigAccess() {
        when(aliasService.hasConfigAccess(eq(context), any())).thenAnswer(call -> {
            Alias alias = call.getArgument(1);
            return alias.getUserRoles() == null ? null : alias.hasAccess(context.getUserRoles());
        });
    }

    @Test
    public void storedAliasIsFoundByItsUrlAndAllowedByItsUserRoles() {
        stubConfigAccess();
        Alias alias = storedAlias("pub-v1");
        alias.setUserRoles(Set.of("default-user"));
        when(aliasService.findStoredAlias(any())).thenReturn(alias);
        // the public bucket is world-readable; ACL passes before the alias's userRoles check
        when(accessService.hasReadAccess(any(), eq(context))).thenReturn(true);

        when(context.getUserRoles()).thenReturn(List.of("default-user"));
        assertSame(alias, service.findDeployment(context, "aliases/public/pub-v1"));

        when(context.getUserRoles()).thenReturn(List.of("power-user"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());
        assertThrows(PermissionDeniedException.class, () -> service.findDeployment(context, "aliases/public/pub-v1"));
    }

    @Test
    public void missingStoredAliasAnswersNotFound() {
        // the public bucket is world-readable; ACL passes, then findStoredAlias returns null → 404
        when(accessService.hasReadAccess(any(), eq(context))).thenReturn(true);
        assertThrows(ResourceNotFoundException.class, () -> service.findDeployment(context, "aliases/public/pub-v1"));
    }

    @Test
    public void aliasesOutsideThePublicAliasFolderAreNotFound() {
        assertThrows(ResourceNotFoundException.class, () -> service.findDeployment(context, "aliases/public/folder/pub-v1"));
        verifyNoInteractions(accessService, aliasService);
    }

    @Test
    public void shortNameOfStoredAliasDoesNotReachIt() {
        assertThrows(ResourceNotFoundException.class, () -> service.findDeployment(context, "pub-v1"));
        verifyNoInteractions(aliasService);
    }

    @Test
    public void fileAliasIsUsableByItsUserRoles() {
        stubConfigAccess();
        Alias alias = new Alias();
        alias.setName("assistant");
        alias.setUserRoles(Set.of("power-user"));
        when(config.selectDeployment("assistant")).thenReturn(alias);
        when(context.getUserRoles()).thenReturn(List.of("default-user"));
        when(context.getApiKeyData()).thenReturn(new ApiKeyData());

        assertThrows(PermissionDeniedException.class, () -> service.findDeployment(context, "assistant"));
        verifyNoInteractions(accessService);
    }

    @Test
    public void aliasListingKeepsTheAliasesOfTheCallerRoles() {
        stubConfigAccess();
        Alias allowed = storedAlias("allowed");
        allowed.setUserRoles(Set.of("default-user"));
        Alias denied = storedAlias("denied");
        denied.setUserRoles(Set.of("power-user"));
        Alias open = storedAlias("open");
        Alias file = new Alias();
        file.setName("file");
        file.setTarget(new AliasTarget().setPath("models/gpt-4"));
        Map<String, Alias> aliases = new LinkedHashMap<>();
        aliases.put("file", file);
        when(config.getAliases()).thenReturn(aliases);
        when(aliasService.listStoredAliases()).thenReturn(List.of(allowed, denied, open));
        when(context.getUserRoles()).thenReturn(List.of("default-user"));
        when(aliasService.toView(eq(context), any())).thenAnswer(call -> {
            Model view = new Model();
            view.setName(call.<Alias>getArgument(1).getName());
            return view;
        });

        List<String> names = service.listAliasViews(context, AliasPresentation.MODEL).stream().map(Deployment::getName).toList();

        assertEquals(List.of("file", "aliases/public/allowed", "aliases/public/open"), names);
        verifyNoInteractions(accessService);
    }

    @Test
    public void aliasListingWithoutStorageShowsTheConfigAliases() {
        stubConfigAccess();
        Alias file = new Alias();
        file.setName("file");
        file.setTarget(new AliasTarget().setPath("models/gpt-4"));
        when(config.getAliases()).thenReturn(Map.of("file", file));
        when(aliasService.listStoredAliases()).thenThrow(new IllegalStateException("storage is down"));
        when(aliasService.toView(eq(context), any())).thenAnswer(call -> {
            Model view = new Model();
            view.setName(call.<Alias>getArgument(1).getName());
            return view;
        });

        List<String> names = service.listAliasViews(context, AliasPresentation.MODEL).stream().map(Deployment::getName).toList();

        assertEquals(List.of("file"), names);
    }

    @Test
    public void storedAliasesAreListedOncePerRequest() {
        when(config.getAliases()).thenReturn(Map.of());
        when(aliasService.listStoredAliases()).thenReturn(List.of(storedAlias("a")));
        Supplier<List<Alias>> stored = service.storedAliasesOnce();

        // as /v1/deployments lists models, applications and toolsets in one request
        service.listAliasViews(context, AliasPresentation.MODEL, stored);
        service.listAliasViews(context, AliasPresentation.APPLICATION, stored);
        service.listAliasViews(context, AliasPresentation.TOOLSET, stored);

        verify(aliasService, times(1)).listStoredAliases();
    }

    private static Alias storedAlias(String name) {
        Alias alias = new Alias();
        alias.setName("aliases/public/" + name);
        alias.setTarget(new AliasTarget().setPath("models/gpt-4"));
        return alias;
    }

    @Test
    public void testGetInterceptors() {
        when(config.getGlobalInterceptors()).thenReturn(List.of("i1", "i2"));
        Application application = new Application();
        when(applicationSchemaService.getInterceptors(application)).thenReturn(List.of("i3", "i2"));
        application.setInterceptors(List.of("i4", "i3"));

        List<String> result = service.getInterceptors(context, application, InterfaceType.OPENAI_CHAT_COMPLETIONS);

        assertEquals(List.of("i1", "i2", "i3", "i4"), result);
    }

    @Test
    public void testGetInterceptorsOnTheMessagesRouteKeepsThoseDeclaringIt() {
        Model model = modelWithMixedInterceptors();

        List<String> result = service.getInterceptors(context, model, InterfaceType.ANTHROPIC_MESSAGES);

        // a name the config does not hold stays, so its pass answers that it is not found
        assertEquals(List.of("messages", "both", "missing"), result);
    }

    @Test
    public void testGetInterceptorsOnOtherRoutesSkipsInterceptorsWithoutTheirInterface() {
        Model model = modelWithMixedInterceptors();

        assertEquals(List.of("chat", "both", "missing"), service.getInterceptors(context, model, InterfaceType.OPENAI_CHAT_COMPLETIONS));
        // neither "chat" nor "both" has a Responses url
        assertEquals(List.of("missing"), service.getInterceptors(context, model, InterfaceType.OPENAI_RESPONSES));
    }

    @Test
    public void testInterceptorWithUnregisteredTranslatorStaysOnItsRoute() {
        DeploymentInterface translated = new DeploymentInterface();
        translated.setMode(InterfaceMode.TRANSLATOR);
        translated.setTranslator(TranslatorRef.named("dropped"));
        Interceptor guard = interceptor(null, null);
        guard.setInterfaces(Map.of(InterfaceType.OPENAI_CHAT_COMPLETIONS.getValue(), translated));
        when(config.getInterceptors()).thenReturn(Map.of("guard", guard));
        Model model = new Model();
        model.setInterceptors(List.of("guard"));

        // its pass fails the request rather than letting it reach the model unguarded
        assertEquals(List.of("guard"), service.getInterceptors(context, model, InterfaceType.OPENAI_CHAT_COMPLETIONS));
        assertEquals(List.of(), service.getInterceptors(context, model, InterfaceType.OPENAI_RESPONSES));
    }

    @Test
    public void testSkippedInterceptorIsLogged() {
        Model model = modelWithMixedInterceptors();
        model.setName("gpt");
        Logger logger = (Logger) LoggerFactory.getLogger(DeploymentService.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            service.getInterceptors(context, model, InterfaceType.OPENAI_CHAT_COMPLETIONS);

            // "missing" stays in the chain, so only "messages" is skipped
            assertEquals(1, appender.list.size(), appender.list::toString);
            ILoggingEvent event = appender.list.get(0);
            assertEquals(Level.INFO, event.getLevel());
            assertEquals("Skipping interceptor messages of deployment gpt: it does not serve openaiChatCompletions",
                    event.getFormattedMessage());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
        }
    }

    @Test
    public void testMessagesInterceptorsRequirePassthroughWithUrl() {
        DeploymentInterface translated = new DeploymentInterface();
        translated.setMode(InterfaceMode.TRANSLATOR);
        translated.setTranslator(TranslatorRef.inline(new Translator(InterfaceType.ANTHROPIC_MESSAGES,
                InterfaceType.OPENAI_CHAT_COMPLETIONS, "http://translator")));
        Interceptor translatedGuard = interceptor(null, null);
        translatedGuard.setBaseUrl("http://guard");
        translatedGuard.setInterfaces(Map.of(InterfaceType.ANTHROPIC_MESSAGES.getValue(), translated));
        Interceptor unservedGuard = interceptor(null, null);
        unservedGuard.setInterfaces(Map.of(InterfaceType.ANTHROPIC_MESSAGES.getValue(), new DeploymentInterface()));
        Interceptor sharedBaseGuard = interceptor(null, null);
        sharedBaseGuard.setBaseUrl("http://shared-guard");
        DeploymentInterface passthrough = new DeploymentInterface();
        passthrough.setMode(InterfaceMode.PASSTHROUGH);
        sharedBaseGuard.setInterfaces(Map.of(InterfaceType.ANTHROPIC_MESSAGES.getValue(), passthrough));
        when(config.getInterceptors()).thenReturn(Map.of("translated", translatedGuard, "unserved", unservedGuard,
                "shared", sharedBaseGuard, "direct", interceptor(null, "http://direct-guard")));
        Model model = new Model();
        model.setInterceptors(List.of("translated", "unserved", "shared", "direct"));

        assertEquals(List.of("shared", "direct"), service.getInterceptors(context, model, InterfaceType.ANTHROPIC_MESSAGES));
        // none of them has a chat completions or Responses url
        assertEquals(List.of(), service.getInterceptors(context, model, InterfaceType.OPENAI_CHAT_COMPLETIONS));
        assertEquals(List.of(), service.getInterceptors(context, model, InterfaceType.OPENAI_RESPONSES));
    }

    private Model modelWithMixedInterceptors() {
        when(config.getGlobalInterceptors()).thenReturn(List.of());
        when(config.getInterceptors()).thenReturn(Map.of(
                "chat", interceptor("http://chat", null),
                "messages", interceptor(null, "http://guard"),
                "both", interceptor("http://chat", "http://guard")));
        Model model = new Model();
        model.setInterceptors(List.of("chat", "messages", "both", "missing"));
        return model;
    }

    private static Interceptor interceptor(String endpoint, String messagesUrl) {
        Interceptor interceptor = new Interceptor();
        interceptor.setEndpoint(endpoint);
        if (messagesUrl != null) {
            interceptor.setInterfaces(Map.of(InterfaceType.ANTHROPIC_MESSAGES.getValue(), new DeploymentInterface(messagesUrl)));
        }
        return interceptor;
    }

    @Test
    public void testFindCallableDeployment_TargetPassOfConfigAliasGetsTheAlias() {
        Model model = callableModel();
        Alias alias = new Alias().setTarget(new AliasTarget().setPath("models/gpt-4"));
        alias.setUserRoles(Set.of("default-user"));
        when(config.getAliases()).thenReturn(Map.of("assistant", alias));
        when(context.getApiKeyData()).thenReturn(aliasCallKey("assistant", "models/platform/gpt-4"));

        assertSame(model, service.findCallableDeployment(context, "gpt-4"));

        verify(context).setCallingAlias(alias);
    }

    @Test
    public void testFindCallableDeployment_TargetPassOfStoredAliasGetsTheAlias() {
        callableModel();
        Alias alias = new Alias().setTarget(new AliasTarget().setPath("models/gpt-4"));
        when(aliasService.findStoredAlias(any())).thenReturn(alias);
        when(context.getApiKeyData()).thenReturn(aliasCallKey("aliases/public/assistant", "models/platform/gpt-4"));

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setCallingAlias(alias);
    }

    @Test
    public void testFindCallableDeployment_NoCallingAliasWithoutTheGrantOnTheDeployment() {
        callableModel();
        // the key names an alias, but holds no right to call this deployment: it was handed to another one
        when(context.getApiKeyData()).thenReturn(aliasCallKey("assistant", "models/platform/other"));

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setCallingAlias(null);
        verifyNoInteractions(aliasService);
    }

    @Test
    public void testFindCallableDeployment_NoCallingAliasWhenTheAliasIsGone() {
        callableModel();
        when(config.getAliases()).thenReturn(Map.of());
        when(context.getApiKeyData()).thenReturn(aliasCallKey("assistant", "models/platform/gpt-4"));

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setCallingAlias(null);
    }

    @Test
    public void testFindCallableDeployment_LinkGrantedDeploymentHasNoCallingAlias() {
        callableModel().setUserRoles(Set.of());
        // the pass holds a link's grant of gpt-4; the key grants the holder and names the alias in front of it
        when(context.getApiKeyData()).thenReturn(aliasCallKey("app-front", "applications/platform/linked-app"));
        when(context.getLinkGrant()).thenReturn("models/platform/gpt-4");

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setCallingAlias(null);
        verifyNoInteractions(aliasService);
    }

    @Test
    public void testFindCallableDeployment_GrantedDeploymentThatAdmitsNoneTakesTheRolesOfTheEntry() {
        callableModel().setUserRoles(Set.of());
        Alias front = new Alias().setTarget(new AliasTarget().setPath("routers/r-hidden"));
        front.setUserRoles(Set.of("default-user"));
        when(config.getAliases()).thenReturn(Map.of("front", front));
        grantedCall("front", "default-user", "limited-user");

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setEntryLimitRoles(List.of("default-user"));
    }

    @Test
    public void testFindCallableDeployment_EntryAliasWithoutUserRolesCountsAsItsTarget() {
        callableModel().setUserRoles(Set.of());
        Alias open = new Alias().setTarget(new AliasTarget().setPath("models/tier"));
        Model tier = new Model();
        tier.setUserRoles(Set.of("limited-user"));
        when(config.getAliases()).thenReturn(Map.of("open", open));
        when(aliasService.findTarget(config, open)).thenReturn(tier);
        grantedCall("open", "default-user", "limited-user");

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setEntryLimitRoles(List.of("limited-user"));
    }

    @Test
    public void testFindCallableDeployment_EntryThatAdmitsNoneGivesNoRole() {
        callableModel().setUserRoles(Set.of());
        Alias front = new Alias().setTarget(new AliasTarget().setPath("routers/r-hidden"));
        front.setUserRoles(Set.of("admin"));
        when(config.getAliases()).thenReturn(Map.of("front", front));
        grantedCall("front", "default-user", "limited-user");

        service.findCallableDeployment(context, "gpt-4");

        // the default role's limits apply, as today: no role outside the entry's audience lends its limits
        verify(context).setEntryLimitRoles(List.of());
    }

    @Test
    public void testFindCallableDeployment_EntryNotFoundGivesAllRoles() {
        callableModel().setUserRoles(Set.of());
        when(config.getAliases()).thenReturn(Map.of());
        grantedCall("gone", "default-user", "limited-user");

        service.findCallableDeployment(context, "gpt-4");

        verify(context).setEntryLimitRoles(List.of("default-user", "limited-user"));
    }

    @Test
    public void testFindCallableDeployment_NoEntryLookupWhenTheDeploymentAdmitsTheCaller() {
        callableModel();
        grantedCall("front", "default-user");

        service.findCallableDeployment(context, "gpt-4");

        verify(context, times(2)).setEntryLimitRoles(null);
        verify(config, never()).getAliases();
    }

    /** A call the pass was granted gpt-4 for by a link, by a caller with {@code roles} who called {@code entry} first. */
    private void grantedCall(String entry, String... roles) {
        ApiKeyData key = new ApiKeyData();
        key.setPerRequestKey("prk");
        key.setRootDeployment(entry);
        when(context.getApiKeyData()).thenReturn(key);
        // not read when the deployment admits the caller
        lenient().when(context.getLinkGrant()).thenReturn("models/platform/gpt-4");
        when(context.getUserRoles()).thenReturn(List.of(roles));
    }

    private Model callableModel() {
        Model model = new Model();
        model.setName("gpt-4");
        when(config.selectDeployment("gpt-4")).thenReturn(model);
        // read for its url only when a grant is looked at
        lenient().when(config.getModels()).thenReturn(Map.of("gpt-4", model));
        return model;
    }

    private static ApiKeyData aliasCallKey(String aliasName, String grantedUrl) {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("prk");
        apiKeyData.setAliasName(aliasName);
        apiKeyData.grant(grantedUrl, ResourceAccessType.READ_ONLY);
        return apiKeyData;
    }
}
