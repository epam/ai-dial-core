package com.epam.aidial.core.server.controller;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.ConfigAuthorizationService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.service.dependency.DependencyListResponse;
import com.epam.aidial.core.server.service.dependency.DependencyRequestParser;
import com.epam.aidial.core.server.service.dependency.DependencyWalker;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpException;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Future;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServerRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What {@link DependencyListController} does before it reads the body of a request, and when the body cannot be read. */
@ExtendWith(MockitoExtension.class)
public class DependencyListControllerSelectionTest {

    @Mock
    private ProxyContext context;
    @Mock
    private HttpServerRequest httpRequest;
    @Mock
    private ConfigAuthorizationService authorizationService;
    @Mock
    private AccessService accessService;
    @Mock
    private AsyncTaskExecutor taskExecutor;
    @Mock
    private EncryptionService encryptionService;
    @Mock
    private DependencyWalker walker;
    @Mock
    private ApiKeyData apiKeyData;

    private DependencyListController controller;
    private final MultiMap requestHeaders = MultiMap.caseInsensitiveMultiMap();
    private final Logger controllerLog = (Logger) LoggerFactory.getLogger(DependencyListController.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void setUp() {
        controller = new DependencyListController(context, authorizationService, taskExecutor, encryptionService, accessService, () -> walker);
        lenient().when(context.getRequest()).thenReturn(httpRequest);
        lenient().when(context.getApiKeyData()).thenReturn(apiKeyData);
        lenient().when(httpRequest.headers()).thenReturn(requestHeaders);
        logged.start();
        controllerLog.addAppender(logged);
    }

    @AfterEach
    void detachLog() {
        controllerLog.detachAppender(logged);
    }

    @Test
    public void testFailureThatIsNotAnHttpExceptionIsLoggedByItsClassOnlyAndAnsweredWithTheFallback() {
        when(httpRequest.body()).thenReturn(Future.succeededFuture(Buffer.buffer("{\"resources\":[{\"url\":\"applications/platform/x\"}]}")));
        when(taskExecutor.submit(ArgumentMatchers.<Callable<DependencyListResponse>>any()))
                .thenReturn(Future.failedFuture(new IllegalStateException("SECRET-MARKER")));

        controller.handle();

        verify(context).respond(any(IllegalStateException.class), eq("Failed to build the dependency list"));
        assertEquals(1, logged.list.size(), logged.list.toString());
        ILoggingEvent event = logged.list.get(0);
        assertEquals(Level.ERROR, event.getLevel());
        assertTrue(event.getFormattedMessage().contains(IllegalStateException.class.getName()), event.getFormattedMessage());
        assertFalse(event.getFormattedMessage().contains("SECRET-MARKER"), "the message of an error can quote a value");
        assertNull(event.getThrowableProxy(), "no stack trace, whose message can quote a value");
    }


    @Test
    public void testBodyThatDeclaresMoreThanTheLimitIsRefusedWithoutReadingIt() {
        requestHeaders.add("Content-Length", String.valueOf(DependencyRequestParser.MAX_BODY_BYTES + 1));

        controller.handle();

        verify(context).respond(eq(HttpStatus.REQUEST_ENTITY_TOO_LARGE), anyString());
        verify(httpRequest, never()).body();
        verifyNoInteractions(walker);
    }

    @Test
    public void testBodyThatDeclaresLengthBeyondTheRangeOfIntIsRefusedWithoutReadingIt() {
        requestHeaders.add("Content-Length", "99999999999");

        controller.handle();

        verify(context).respond(eq(HttpStatus.REQUEST_ENTITY_TOO_LARGE), anyString());
        verify(httpRequest, never()).body();
        verifyNoInteractions(walker);
    }

    @Test
    public void testBodyThatTurnsOutLargerThanTheLimitIsRefusedBeforeItIsParsed() {
        when(httpRequest.body()).thenReturn(Future.succeededFuture(Buffer.buffer(new byte[DependencyRequestParser.MAX_BODY_BYTES + 1])));

        controller.handle();

        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(context).respond(error.capture(), eq("Failed to build the dependency list"));
        HttpException exception = assertInstanceOf(HttpException.class, error.getValue());
        assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, exception.getStatus());
        verifyNoInteractions(walker);
    }

    @Test
    public void testBodyThatCannotBeReadIsBadRequestWithoutTheCause() {
        when(httpRequest.body()).thenReturn(Future.failedFuture(new RuntimeException("secret detail")));

        controller.handle();

        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(context).respond(error.capture(), anyString());
        HttpException exception = assertInstanceOf(HttpException.class, error.getValue());
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals("Failed to read the request body", exception.getMessage());
        assertNull(exception.getCause());
        verifyNoInteractions(walker);
    }

    @Test
    public void testBodyThatIsNotValidIsAnsweredAndNotLeftWithoutResponse() {
        when(httpRequest.body()).thenReturn(Future.succeededFuture(Buffer.buffer("not json")));

        controller.handle();

        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(context).respond(error.capture(), eq("Failed to build the dependency list"));
        assertEquals(HttpStatus.BAD_REQUEST, assertInstanceOf(HttpException.class, error.getValue()).getStatus());
        verifyNoInteractions(walker);
        assertEquals(List.of(), logged.list, "an HTTP error is the answer and is not logged");
    }

    @Test
    public void testPerRequestKeyIsForbiddenBeforeTheBodyIsRead() {
        when(apiKeyData.getPerRequestKey()).thenReturn("per-request-key");

        controller.handle();

        verify(context).respond(HttpStatus.FORBIDDEN, "Forbidden");
        verifyNoInteractions(walker, httpRequest);
    }
}
