import { randomUUID } from "node:crypto";
import type { BbPluginApi, PluginAgentToolContext, PluginAgentToolResult } from "@get-bb/plugin-sdk";
import { describe } from "../protocol.js";

interface Tool { name: string; description: string; inputSchema: Record<string, unknown> }
type Message = { id?: string | number; method: string; params?: { protocolVersion?: string; name?: string; arguments?: unknown } };

/** Codex takes BB's own kind of tools only as a session starts, so one that is continued gets ours from an MCP server. */
export const toolsOverMcp = (providerId: string, metadata: { readonly [key: string]: unknown }) => providerId === "codex" && metadata.continued === true;

export function sessionTools(bb: BbPluginApi, tools: Tool[], execute: (name: string, args: unknown, ctx: PluginAgentToolContext) => Promise<PluginAgentToolResult>) {
  bb.agents.experimental_contributeMcpServers(({ provider, pluginMetadata, thread }) => toolsOverMcp(provider.id, pluginMetadata)
    ? [{ name: "tma", route: "/v1/mcp", headers: { "x-tma-thread": thread.id, "x-tma-nonce": String(pluginMetadata.nonce) } }] : null);

  async function answer({ method, params }: Message, threadId: string, signal: AbortSignal) {
    switch (method) {
      case "initialize":
        return { protocolVersion: params?.protocolVersion ?? "2025-06-18", capabilities: { tools: {} }, serverInfo: { name: "Too Many Agents", version: "1" } };
      case "ping": return {};
      // Without the annotations Codex asks the player before each call, unlike for tools it gets from BB.
      case "tools/list": return { tools: tools.map((tool) => ({ ...tool, annotations: { destructiveHint: false, openWorldHint: false } })) };
      case "tools/call": {
        const { projectId } = await bb.sdk.threads.get({ threadId });
        const result = await execute(params?.name ?? "", params?.arguments ?? {}, { threadId, projectId, callId: randomUUID(), signal });
        return typeof result === "string" ? { content: [{ type: "text", text: result }] } : result;
      }
    }
  }

  bb.http.route("POST", "/v1/mcp", async (context) => {
    const threadId = context.req.header("x-tma-thread") ?? "";
    const metadata = await bb.sdk.threads.getPluginMetadata({ threadId }).catch(() => undefined);
    if (!metadata?.nonce || metadata.nonce !== context.req.header("x-tma-nonce")) return context.json({ error: "Not an agent of this plugin" }, 403);
    const message = await context.req.json<Message>();
    if (message.id === undefined) return context.body(null, 202);
    const reply = { jsonrpc: "2.0", id: message.id };
    try {
      const result = await answer(message, threadId, context.req.raw.signal);
      return context.json(result ? { ...reply, result } : { ...reply, error: { code: -32601, message: `Unknown method ${message.method}` } });
    } catch (error) {
      return context.json({ ...reply, error: { code: -32603, message: describe(error) } });
    }
  });
}
