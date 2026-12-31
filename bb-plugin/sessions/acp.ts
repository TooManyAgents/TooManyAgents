import type { AcpAgent, AgentSession, Part, Turn } from "./contract.js";
import { connect, NotInstalled, Refused, type Request } from "./rpc.js";
import { brief, briefArguments, oneLine } from "./text.js";

type Info = { sessionId: string; cwd: string; title?: string | null; updatedAt?: string | null; additionalDirectories?: string[] };
type Content = { type: string; text?: string; name?: string };
type Call = { toolCallId: string; title?: string | null; kind?: string | null; status?: string | null; rawInput?: unknown; rawOutput?: unknown;
  content?: { type: string; content?: Content; path?: string }[] | null };
type Update = { sessionUpdate: string; messageId?: string | null; content?: Content } & Partial<Omit<Call, "content">>;
type Chunks = { kind: "player" | "agent"; text: string; id?: string | null };
type Loaded = { models?: { currentModelId?: string } | null; configOptions?: { category?: string | null; currentValue?: unknown }[] | null } | null;

const AUTH_REQUIRED = -32000;

// BB puts an agent's instructions around its first message, for agents that take none.
const own = (text: string) => text.replace(/<system_instructions>.*?(<\/system_instructions>|$)/s, "").trim();

const session = ({ providerId }: AcpAgent, info: Info): AgentSession => ({
  providerId, id: info.sessionId, title: oneLine(own(info.title ?? "")), folder: info.cwd, at: Date.parse(info.updatedAt ?? "") || 0,
});

/** Whether it can list its sessions and give their messages. */
async function lists(request: Request) {
  const { agentCapabilities: can } = await request<{ agentCapabilities?: { loadSession?: boolean; sessionCapabilities?: { list?: object | null } } }>("initialize",
    { protocolVersion: 1, clientCapabilities: {}, clientInfo: { name: "too_many_agents", version: "1" } });
  return Boolean(can?.loadSession && can.sessionCapabilities?.list);
}

async function sessions(request: Request, cwd?: string) {
  const found: Info[] = [];
  for (let cursor: string | null | undefined; cursor !== null;) {
    const page: { sessions: Info[]; nextCursor?: string | null } = await request("session/list", { ...(cwd ? { cwd } : {}), ...(cursor ? { cursor } : {}) });
    found.push(...page.sessions);
    cursor = page.nextCursor || null;
  }
  return found;
}

export async function list(agent: AcpAgent, folders: string[] | null, signal: AbortSignal): Promise<AgentSession[]> {
  const found = await connect(agent, signal, async (request) =>
    await lists(request) ? Promise.all((folders ?? [undefined]).map((folder) => sessions(request, folder))) : []).catch((error) => {
    if (error instanceof NotInstalled || error instanceof Refused && error.code === AUTH_REQUIRED) return [];
    throw error;
  });
  return found.flat().map((info) => session(agent, info));
}

/** Has the agent open the session, which replays its messages. One that can't be opened fails here, before BB would go on in an empty one. */
export async function read(agent: AcpAgent, id: string, signal: AbortSignal) {
  const updates: Update[] = [];
  const { info, loaded } = await connect(agent, signal, async (request) => {
    const info = await lists(request) ? (await sessions(request)).find(({ sessionId }) => sessionId === id) : undefined;
    if (!info) throw new Error(`${agent.name} no longer has this session.`);
    return { info, loaded: await request<Loaded>("session/load", { sessionId: id, cwd: info.cwd, mcpServers: [] }) };
  }, ({ method, params }) => {
    const { sessionId, update } = (params ?? {}) as { sessionId?: string; update?: Update };
    if (method === "session/update" && sessionId === id && update) updates.push(update);
  });
  const option = (category: string) => {
    const value = loaded?.configOptions?.find((row) => row.category === category)?.currentValue;
    return typeof value === "string" ? value : null;
  };
  const found = session(agent, info);
  return { session: found, extra: info.additionalDirectories ?? [], busy: false, model: option("model") ?? loaded?.models?.currentModelId ?? null,
    effort: option("thought_level"), turns: turns(updates, found.at || Date.now()) };
}

/** A replay says nothing of when, so every turn has the time the session was last used. */
function turns(updates: Update[], at: number): Turn[] {
  const turns: (Chunks | Call)[][] = [];
  const calls = new Map<string, Call>();
  // The message whose chunks are coming in.
  let open: Chunks | undefined;
  const add = (row: Chunks | Call, starts: boolean) => {
    if (starts || !turns.length) turns.push([]);
    turns.at(-1)!.push(row);
  };
  for (const { sessionUpdate, messageId, content, ...rest } of updates) {
    if (sessionUpdate === "user_message_chunk" || sessionUpdate === "agent_message_chunk") {
      const kind = sessionUpdate === "user_message_chunk" ? "player" : "agent";
      if (open?.kind !== kind || open.id !== messageId) add(open = { kind, text: "", id: messageId }, kind === "player");
      open.text += text(content);
    } else if (sessionUpdate === "tool_call" || sessionUpdate === "tool_call_update") {
      const given = Object.fromEntries(Object.entries({ ...rest, content }).filter(([, value]) => value != null)) as unknown as Call;
      const call = calls.get(given.toolCallId);
      if (call) Object.assign(call, given);
      else {
        calls.set(given.toolCallId, given);
        add(given, false);
        open = undefined;
      }
    } else if (sessionUpdate === "agent_thought_chunk") open = undefined;
  }
  return turns.map((said) => ({ startedAt: at, endedAt: at, parts: said.flatMap((row): Part[] => {
    if ("toolCallId" in row) return [tool(row)];
    const text = row.kind === "player" ? own(row.text) : row.text.trim();
    return text ? [{ kind: row.kind, text }] : [];
  }) })).filter(({ parts }) => parts.length);
}

const text = (content?: Content) => content?.type === "text" ? content.text ?? "" : content ? `[${content.name ?? content.type}]` : "";

function tool({ title, kind, status, rawInput, rawOutput, content }: Call): Part {
  const shown = (content ?? []).map((row) => row.type === "content" ? text(row.content) : row.path ?? "").filter(Boolean).join("\n");
  const output = brief(shown || (typeof rawOutput === "string" ? rawOutput : rawOutput ? JSON.stringify(rawOutput) : ""));
  const input = rawInput && typeof rawInput === "object" ? rawInput as Record<string, unknown> : {};
  const failed = status === "failed";
  return kind === "execute" ? { kind: "command", command: typeof input.command === "string" ? input.command : title ?? "", output, failed }
    : { kind: "tool", name: title ?? "", arguments: briefArguments(input), output, failed };
}
