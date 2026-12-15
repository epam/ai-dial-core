package com.epam.aidial.core.server.log;

import javax.annotation.Nullable;

/**
 * The MCP call an MCP pass read from its request, for the {@code mcp} field of its analytics row (see {@link ToolTrace}).
 *
 * @param method the JSON-RPC method
 * @param tool   the tool name of a {@code tools/call}; null for other methods
 */
public record McpCall(String method, @Nullable String tool) {
}
