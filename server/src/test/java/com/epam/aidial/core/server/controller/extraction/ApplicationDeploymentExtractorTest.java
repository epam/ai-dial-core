package com.epam.aidial.core.server.controller.extraction;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.epam.aidial.core.config.Application;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.service.ApplicationSchemaService;
import com.epam.aidial.core.server.service.ApplicationService;
import com.epam.aidial.core.storage.data.ResourceItemMetadata;
import com.epam.aidial.core.storage.resource.ResourceDescriptor;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApplicationDeploymentExtractorTest {

    @Test
    void testSameFailureOfManyApplicationsIsWarnedOnce() {
        AccessService accessService = mock(AccessService.class);
        ApplicationService applicationService = mock(ApplicationService.class);
        when(accessService.lookupPermissions(any(), any())).thenReturn(Map.of());
        when(applicationService.extractFrom(eq("a"), any())).thenThrow(new IllegalStateException("schema is missing"));
        when(applicationService.extractFrom(eq("b"), any())).thenThrow(new IllegalStateException("schema is missing"));
        when(applicationService.extractFrom(eq("c"), any())).thenThrow(new IllegalStateException("another schema is missing"));
        ApplicationDeploymentExtractor extractor = new ApplicationDeploymentExtractor(accessService, applicationService, mock(ApplicationSchemaService.class));

        Logger logger = (Logger) LoggerFactory.getLogger(ApplicationDeploymentExtractor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            List<Application> result = extractor.<Application>extract(List.of(item("a"), item("b"), item("c")), mock(ProxyContext.class));

            assertTrue(result.isEmpty());
        } finally {
            logger.detachAppender(appender);
        }

        List<ILoggingEvent> warnings = appender.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertEquals(2, warnings.size());
        assertTrue(warnings.get(0).getFormattedMessage().contains("/a"));
        assertTrue(warnings.get(1).getFormattedMessage().contains("/c"));
    }

    private static Pair<ResourceItemMetadata, String> item(String content) {
        ResourceItemMetadata metadata = mock(ResourceItemMetadata.class);
        when(metadata.getDescriptor()).thenReturn(mock(ResourceDescriptor.class));
        when(metadata.getUrl()).thenReturn("applications/bucket/" + content);
        return Pair.of(metadata, content);
    }
}
