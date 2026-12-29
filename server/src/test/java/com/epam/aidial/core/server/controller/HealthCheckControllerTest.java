package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RedissonClient;
import org.redisson.api.redisnode.RedisCluster;
import org.redisson.api.redisnode.RedisNodes;

import java.util.concurrent.Callable;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HealthCheckControllerTest {

    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RedisCluster redisNodes;
    @Mock
    private AsyncTaskExecutor taskExecutor;
    @Mock
    private HttpServerRequest request;
    @Mock
    private HttpServerResponse response;

    private HealthCheckController controller;

    @BeforeEach
    void setUp() {
        // Run the blocking call inline, the way AsyncTaskExecutor completes its Future.
        when(taskExecutor.submit(any())).thenAnswer(invocation -> {
            Callable<?> call = invocation.getArgument(0);
            try {
                return Future.succeededFuture(call.call());
            } catch (Exception e) {
                return Future.failedFuture(e);
            }
        });
        when(redissonClient.getRedisNodes(RedisNodes.CLUSTER)).thenReturn(redisNodes);
        when(request.response()).thenReturn(response);
        when(response.setStatusCode(anyInt())).thenReturn(response);
        controller = new HealthCheckController(redissonClient, taskExecutor);
    }

    @Test
    void returns200WhenAllNodesAnswerPing() {
        when(redisNodes.pingAll()).thenReturn(true);

        controller.handle(request);

        verify(response).setStatusCode(200);
    }

    @Test
    void returns500WhenNodeDoesNotAnswerPing() {
        when(redisNodes.pingAll()).thenReturn(false);

        controller.handle(request);

        verify(response).setStatusCode(500);
    }

    @Test
    void returns500WhenPingThrows() {
        when(redisNodes.pingAll()).thenThrow(new IllegalStateException("boom"));

        controller.handle(request);

        verify(response).setStatusCode(500);
    }
}
