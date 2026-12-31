import type { AgentSession, Part, Turn } from "./contract.js";
import { connect, NotInstalled, type Request } from "./rpc.js";
import { brief, briefArguments, oneLine } from "./text.js";

type Item = { type: string; text?: string; content?: { type: string; text?: string }[]; command?: string; aggregatedOutput?: string | null;
  status?: string; server?: string; tool?: string; arguments?: unknown; result?: unknown; error?: unknown; contentItems?: unknown; changes?: { path: string }[] };
type Thread = { id: string; name: string | null; preview: string; cwd: string; updatedAt: number; recencyAt: number | null; model: string | null;
  reasoningEffort: string | null; parentThreadId: string | null; ephemeral: boolean;
  turns: { items: Item[]; startedAt: number | null; completedAt: number | null }[] };

type Opened = { runtimeWorkspaceRoots?: string[]; sandbox?: { writableRoots?: string[] } };

const session = (thread: Thread): AgentSession => ({
  providerId: "codex", id: thread.id, title: oneLine(thread.name || thread.preview), folder: thread.cwd, at: (thread.recencyAt ?? thread.updatedAt) * 1000,
});

/** Asks Codex's own app server, which runs only for this. */
const ask = <T>(signal: AbortSignal, run: (request: Request) => Promise<T>) => connect({ name: "Codex", command: "codex", args: ["app-server"], env: {} }, signal, async (request, notify) => {
  await request("initialize", { clientInfo: { name: "too_many_agents", title: null, version: "1" }, capabilities: { experimentalApi: true } });
  notify("initialized");
  return run(request);
});

/** Every session that isn't archived. */
export async function list(folders: string[] | null, signal: AbortSignal): Promise<AgentSession[]> {
  const threads = await ask(signal, async (request) => {
    const page = (more: object) => request<{ data: Thread[]; nextCursor: string | null }>("thread/list", {
      limit: 100, sortKey: "updated_at", sourceKinds: ["cli", "vscode", "appServer"], ...(folders ? { cwd: folders } : {}), ...more,
    });
    // Codex checks the latest against their files, in case its index misses some. The rest come from the index alone, which is far quicker.
    const found = new Map((await page({})).data.map((thread) => [thread.id, thread]));
    for (let cursor: string | null | undefined; cursor !== null;) {
      const { data, nextCursor } = await page({ cursor, useStateDbOnly: true });
      for (const thread of data) if (!found.has(thread.id)) found.set(thread.id, thread);
      cursor = nextCursor;
    }
    return [...found.values()];
  }).catch((error) => {
    if (error instanceof NotInstalled) return [];
    throw error;
  });
  return threads.filter((thread) => !thread.parentThreadId && !thread.ephemeral).map(session);
}

export async function read(id: string, signal: AbortSignal) {
  const { thread, opened, busy } = await ask(signal, async (request) => {
    // Only one Codex at a time can have a session open. Opening it changes nothing until a message, and Codex can't read
    // the turns of a session from before it kept an index of them until then.
    const opened = await request<Opened>("thread/resume", { threadId: id, excludeTurns: true }).catch((error: Error) => {
      if (/active writer/i.test(error.message)) return null;
      throw error;
    });
    const { thread } = await request<{ thread: Thread }>("thread/read", { threadId: id, includeTurns: true });
    return { thread, opened, busy: !opened };
  });
  const extra = [...opened?.runtimeWorkspaceRoots ?? [], ...opened?.sandbox?.writableRoots ?? []];
  return { session: session(thread), extra, busy, model: thread.model, effort: thread.reasoningEffort, turns: turns(thread) };
}

function turns(thread: Thread): Turn[] {
  return thread.turns.map(({ items, startedAt, completedAt }) => {
    const start = (startedAt ?? thread.updatedAt) * 1000;
    return { startedAt: start, endedAt: completedAt ? completedAt * 1000 : start, parts: items.flatMap((item) => part(item) ?? []) };
  }).filter((turn) => turn.parts.length);
}

function part(item: Item): Part | undefined {
  const failed = item.status === "failed" || item.status === "declined";
  switch (item.type) {
    case "userMessage": {
      const text = (item.content ?? []).map((row) => row.type === "text" ? row.text : `[${row.type}]`).join("\n").trim();
      return text ? { kind: "player", text } : undefined;
    }
    case "agentMessage": return item.text?.trim() ? { kind: "agent", text: item.text } : undefined;
    case "commandExecution": return { kind: "command", command: item.command ?? "", output: brief(item.aggregatedOutput ?? ""), failed };
    case "fileChange": return { kind: "tool", name: "apply_patch", arguments: { files: (item.changes ?? []).map((change) => change.path) }, output: "", failed };
    case "mcpToolCall": case "dynamicToolCall": {
      const output = item.error ?? item.result ?? item.contentItems;
      return { kind: "tool", name: item.tool ?? "", arguments: briefArguments(item.arguments), output: output ? brief(JSON.stringify(output)) : "", failed };
    }
    case "contextCompaction": return { kind: "compacted" };
  }
}
