package com.epam.aidial.core.server.function;

import com.epam.aidial.core.config.Config;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.data.ApiKeyData;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.security.EncryptionService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;


@ExtendWith(MockitoExtension.class)
class CollectResponseChatCompletionAttachmentsFnTest {
    @Mock
    private ProxyContext context;

    @Test
    public void testCollectAttachmentsFromResponse_ChatSingleResponse() throws JsonProcessingException {
        String response = """
                {
                  "id": "chatcmpl-7VfMTgj3ljKdGKS2BEIwloII3IoO0",
                  "object": "chat.completion",
                  "created": 1687781517,
                  "model": "gpt-35-turbo",
                  "choices": [
                    {
                      "index": 0,
                      "finish_reason": "stop",
                      "message": {
                        "role": "assistant",
                        "content": "some text",
                        "custom_content": {
                           "attachments": [
                              {
                               "type": "application/octet-stream",
                               "title": "LICENSE",
                               "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file1.txt"
                              },
                              {
                                "type": "application/octet-stream",
                                "title": "LICENSE",
                                "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file2.txt"
                              }
                           ]
                        }
                      }
                    }
                  ],
                  "usage" : {
                    "junk_string": "junk",
                    "junk_integer" : 1,
                    "junk_float" : 1.0,
                    "junk_null" : null,
                    "junk_true" : true,
                    "junk_false" : false,
                    "completion_tokens": 33,
                    "prompt_tokens": 19,
                    "total_tokens": 52
                  }
                }
                """;
        when(context.isStreamingRequest()).thenReturn(false);

        Set<String> files = new CollectResponseChatCompletionAttachmentsFn(null, context)
                .collectAttachments((ObjectNode) ProxyUtil.MAPPER.readTree(response));

        assertEquals(Set.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file1.txt",
                "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file2.txt"), files);

    }

    @Test
    public void testCollectAttachmentsFromResponse_AnnotationCitationInMessage() throws JsonProcessingException {
        String response = """
                {
                  "choices": [
                    {
                      "index": 0,
                      "finish_reason": "stop",
                      "message": {
                        "role": "assistant",
                        "content": "Here is the summary.",
                        "custom_content": {
                          "annotations": [
                            {
                              "index": 0,
                              "body": {
                                "title": "Source doc",
                                "source": {
                                  "attachment": {
                                    "type": "application/pdf",
                                    "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/docs/report.pdf"
                                  }
                                }
                              }
                            },
                            {
                              "index": 1,
                              "body": {
                                "title": "Pure annotation - no source attachment"
                              }
                            },
                            {
                              "index": 2
                            }
                          ]
                        }
                      }
                    }
                  ]
                }
                """;
        when(context.isStreamingRequest()).thenReturn(false);

        Set<String> files = new CollectResponseChatCompletionAttachmentsFn(null, context)
                .collectAttachments((ObjectNode) ProxyUtil.MAPPER.readTree(response));

        assertEquals(Set.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/docs/report.pdf"), files);
    }

    @Test
    public void testCollectAttachmentsFromResponse_AnnotationCitationInDelta() throws JsonProcessingException {
        String response = """
                {
                  "choices": [
                    {
                      "index": 0,
                      "finish_reason": "stop",
                      "delta": {
                        "role": "assistant",
                        "content": "Here is the summary.",
                        "custom_content": {
                          "annotations": [
                            {
                              "index": 0,
                              "body": {
                                "title": "Source doc",
                                "source": {
                                  "attachment": {
                                    "type": "application/pdf",
                                    "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/docs/report.pdf"
                                  }
                                }
                              }
                            }
                          ]
                        }
                      }
                    }
                  ]
                }
                """;
        when(context.isStreamingRequest()).thenReturn(true);

        Set<String> files = new CollectResponseChatCompletionAttachmentsFn(null, context)
                .collectAttachments((ObjectNode) ProxyUtil.MAPPER.readTree(response));

        assertEquals(Set.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/docs/report.pdf"), files);
    }

    @Test
    public void testCollectAttachmentsFromResponse_ChatStreamingResponse() throws JsonProcessingException {
        String response = """
                {
                  "id": "chatcmpl-7VfMTgj3ljKdGKS2BEIwloII3IoO0",
                  "object": "chat.completion",
                  "created": 1687781517,
                  "model": "gpt-35-turbo",
                  "choices": [
                    {
                      "index": 0,
                      "finish_reason": "stop",
                      "delta": {
                        "role": "assistant",
                        "content": "some text",
                        "custom_content": {
                           "attachments": [
                              {
                               "type": "application/octet-stream",
                               "title": "LICENSE",
                               "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file1.txt"
                              },
                              {
                                "type": "application/octet-stream",
                                "title": "LICENSE",
                                "url": "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file2.txt"
                              }
                           ]
                        }
                      }
                    }
                  ],
                  "usage" : {
                    "junk_string": "junk",
                    "junk_integer" : 1,
                    "junk_float" : 1.0,
                    "junk_null" : null,
                    "junk_true" : true,
                    "junk_false" : false,
                    "completion_tokens": 33,
                    "prompt_tokens": 19,
                    "total_tokens": 52
                  }
                }
                """;
        when(context.isStreamingRequest()).thenReturn(true);

        Set<String> files = new CollectResponseChatCompletionAttachmentsFn(null, context)
                .collectAttachments((ObjectNode) ProxyUtil.MAPPER.readTree(response));

        assertEquals(Set.of("files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file1.txt",
                "files/7G9WZNcoY26Vy9D7bEgbv6zqbJGfyDp9KZyEbJR4XMZt/b1/file2.txt"), files);

    }

    @Test
    public void testApplyPassesTreeThroughUnchangedWhenNoAttachments() throws JsonProcessingException {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        when(context.getApiKeyData()).thenReturn(apiKeyData);

        JsonNode tree = ProxyUtil.MAPPER.readTree("""
                {
                  "choices": [{ "index": 0, "delta": { "content": "hi" } }]
                }
                """);

        JsonNode result = new CollectResponseChatCompletionAttachmentsFn(null, context).apply(tree).result();

        assertSame(tree, result);
    }

    @Test
    public void testAccessChecksRunOnTheTaskExecutor() throws Exception {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setSourceDeployment("app");
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.isStreamingRequest()).thenReturn(false);
        when(context.getConfig()).thenReturn(new Config());
        Proxy proxy = mock(Proxy.class);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        AccessService accessService = mock(AccessService.class);
        when(proxy.getTaskExecutor()).thenReturn(executor);
        when(proxy.getEncryptionService()).thenReturn(mock(EncryptionService.class));
        when(proxy.getAccessService()).thenReturn(accessService);
        AtomicReference<Callable<?>> submitted = new AtomicReference<>();
        when(executor.submit(any(Callable.class))).thenAnswer(invocation -> {
            submitted.set(invocation.getArgument(0));
            return Future.succeededFuture(Map.of());
        });
        JsonNode tree = ProxyUtil.MAPPER.readTree("""
                {"choices": [{"index": 0, "message": {"role": "assistant", "content": "x",
                  "custom_content": {"attachments": [{"type": "text/plain", "url": "files/public/a.txt"}]}}}]}
                """);

        new CollectResponseChatCompletionAttachmentsFn(proxy, context).apply(tree);

        // the caller's thread only hands the work over; the checks run when the executor runs it
        verify(accessService, never()).hasReadAccessToContentOf(any(), any());
        submitted.get().call();
        verify(accessService).hasReadAccessToContentOf(any(), any());
    }

    @Test
    public void testOneDeploymentContextIsSharedAcrossAttachments() throws Exception {
        ApiKeyData apiKeyData = new ApiKeyData();
        apiKeyData.setPerRequestKey("per-request-key");
        apiKeyData.setSourceDeployment("app");
        ProxyContext deploymentContext = mock(ProxyContext.class);
        when(context.getApiKeyData()).thenReturn(apiKeyData);
        when(context.isStreamingRequest()).thenReturn(false);
        when(context.getConfig()).thenReturn(new Config());
        when(context.copyWith(any())).thenReturn(deploymentContext);
        Proxy proxy = mock(Proxy.class);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        AccessService accessService = mock(AccessService.class);
        when(proxy.getTaskExecutor()).thenReturn(executor);
        when(proxy.getEncryptionService()).thenReturn(mock(EncryptionService.class));
        when(proxy.getAccessService()).thenReturn(accessService);
        when(executor.submit(any(Callable.class))).thenAnswer(invocation -> {
            Callable<?> task = invocation.getArgument(0);
            return Future.succeededFuture(task.call());
        });
        JsonNode tree = ProxyUtil.MAPPER.readTree("""
                {"choices": [{"index": 0, "message": {"role": "assistant", "content": "x",
                  "custom_content": {"attachments": [{"type": "text/plain", "url": "files/public/a.txt"},
                    {"type": "text/plain", "url": "files/public/b.txt"}, {"type": "text/plain", "url": "files/public/c.txt"}]}}}]}
                """);

        new CollectResponseChatCompletionAttachmentsFn(proxy, context).apply(tree);

        verify(context, times(1)).copyWith(any());
        verify(accessService, times(3)).hasReadAccessToContentOf(any(), eq(deploymentContext));
    }
}
