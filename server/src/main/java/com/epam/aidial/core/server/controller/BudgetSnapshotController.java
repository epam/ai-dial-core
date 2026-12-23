package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.openapi.annotations.ApiExtension;
import com.epam.aidial.core.openapi.annotations.ApiOperation;
import com.epam.aidial.core.openapi.annotations.ApiResponse;
import com.epam.aidial.core.openapi.annotations.ApiSchema;
import com.epam.aidial.core.server.Proxy;
import com.epam.aidial.core.server.ProxyContext;
import com.epam.aidial.core.server.config.MergedConfigStore;
import com.epam.aidial.core.server.data.BudgetSnapshot;
import com.epam.aidial.core.server.limiter.budget.BudgetSnapshotBuilder;
import com.epam.aidial.core.server.security.AccessService;
import com.epam.aidial.core.server.util.ProxyUtil;
import com.epam.aidial.core.server.vertx.AsyncTaskExecutor;
import com.epam.aidial.core.storage.http.HttpStatus;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * The budgets, caps and packages of the running config, for admins and the readers of {@code access.budgetReader.rules}. The body can hold
 * tens of thousands of budgets, so it is built and serialized off the event loop.
 */
@Slf4j
@RequiredArgsConstructor
public class BudgetSnapshotController implements Controller {

    private final ProxyContext context;
    private final AccessService accessService;
    private final MergedConfigStore mergedConfigStore;
    private final AsyncTaskExecutor taskExecutor;

    @Override
    @ApiOperation(
            method = "GET",
            path = "/v1/admin/spending-limits",
            operationId = "getSpendingLimitsSnapshot",
            tags = {"Admin"},
            responses = {
                    @ApiResponse(code = 200, description = "The budgets, caps and packages of the config this instance holds in memory",
                            body = @ApiSchema(implementation = BudgetSnapshot.class)),
                    @ApiResponse(code = 403),
                    @ApiResponse(code = 500)
            },
            extensions = {
                    @ApiExtension(name = "x-preview", value = "true")
            }
    )
    public Future<?> handle() {
        if (!accessService.hasExplicitAdminAccess(context) && !accessService.hasBudgetReaderAccess(context)) {
            context.respond(HttpStatus.FORBIDDEN, "Forbidden");
            return Future.succeededFuture();
        }
        taskExecutor.submit(() -> Buffer.buffer(ProxyUtil.MAPPER.writeValueAsBytes(
                        BudgetSnapshotBuilder.build(mergedConfigStore.getState(), System.currentTimeMillis()))))
                .onSuccess(body -> context.putHeader(HttpHeaders.CONTENT_TYPE, Proxy.HEADER_CONTENT_TYPE_APPLICATION_JSON)
                        .respond(HttpStatus.OK.getCode(), body))
                .onFailure(error -> {
                    log.error("Failed to build the budget snapshot", error);
                    context.respond(HttpStatus.INTERNAL_SERVER_ERROR);
                });
        return Future.succeededFuture();
    }
}
