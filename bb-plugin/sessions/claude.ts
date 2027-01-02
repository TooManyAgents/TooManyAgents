import { createReadStream } from "node:fs";
import { glob } from "node:fs/promises";
import { homedir } from "node:os";
import { basename, join } from "node:path";
import { createInterface } from "node:readline";
import { forkSession, getSessionInfo, listSessions, type SDKSessionInfo } from "@anthropic-ai/claude-agent-sdk";
import type { AgentSession, Part, Turn } from "./contract.js";
import { brief, briefArguments, oneLine } from "./text.js";

const session = (info: SDKSessionInfo): AgentSession => ({
  providerId: "claude-code", id: info.sessionId, title: oneLine(info.summary), folder: info.cwd ?? "", at: info.lastModified,
});

/** Every session that isn't archived. Of folders, only their own: the SDK would add those of the whole repository around each. */
export async function list(folders: string[] | null): Promise<AgentSession[]> {
  const [found] = await Promise.all([Promise.all((folders ?? [undefined]).map((dir) => listSessions({ dir, includeWorktrees: false }))), findFiles()]);
  return found.flat().filter(({ archived }) => !archived).map(session);
}

const conversations = new Map<string, { at: number; is: boolean }>();
const PROGRAMS = ["sdk-cli", "sdk-ts", "sdk-py"];

/**
 * Whether a session is worth going on with, rather than a script's one question. Claude Code marks those the same as sessions
 * of an app that runs agents, so any that a program started is, unless it has one message, answered without a tool and none of BB's.
 */
export async function conversation({ id, at }: AgentSession) {
  const known = conversations.get(id);
  if (known?.at === at) return known.is;
  let asked = 0, is = false;
  for await (const line of lines(id)) {
    if (line.includes("mcp__bb-bridge__")) { is = true; break; }
    const entry = parse(line);
    if (!entry || entry.type !== "user" && entry.type !== "assistant" || entry.isMeta || entry.isSidechain || entry.isCompactSummary) continue;
    const said = parts(entry, new Map());
    if (!PROGRAMS.includes(entry.entrypoint ?? "")) is = true;
    else if (entry.type === "user") is = said.length > 0 && ++asked > 1;
    // StructuredOutput is how a script gets its answer as JSON.
    else is = said.some((part) => part.kind === "command" || part.kind === "tool" && part.name !== "StructuredOutput");
    if (is) break;
  }
  conversations.set(id, { at, is });
  return is;
}

// Where each session's file is, as there can be thousands in hundreds of folders.
let files = new Map<string, string>();
async function findFiles() {
  const found = new Map<string, string>();
  for await (const file of glob(join(process.env.CLAUDE_CONFIG_DIR ?? join(homedir(), ".claude"), "projects", "*", "*.jsonl"))) found.set(basename(file, ".jsonl"), file);
  files = found;
}

/** The lines of a session's file; none if it has no file. */
async function* lines(id: string) {
  if (!files.has(id)) await findFiles();
  const file = files.get(id);
  if (!file) return;
  const input = createReadStream(file);
  try { yield* createInterface({ input, crlfDelay: Infinity }); }
  // Reading may stop early, which leaves the file open.
  finally { input.destroy(); }
}

/** Only messages and what comes with them have a uuid. The last line may still be being written. */
function parse(line: string): Entry | undefined {
  if (!line.includes('"uuid"')) return undefined;
  try { return JSON.parse(line); } catch { return undefined; }
}

/** Continuing works on a copy, so the session in the terminal stays as it was. A copy keeps Claude's prompt cache. */
export async function take(id: string) {
  return (await forkSession(id)).sessionId;
}

type Block = { type: string; text?: string; id?: string; name?: string; input?: unknown; tool_use_id?: string; content?: unknown; is_error?: boolean };
/** A line of a session's file. What follows a compaction has no parentUuid, but logicalParentUuid. */
type Entry = { type: string; subtype?: string; entrypoint?: string; uuid?: string; parentUuid?: string | null; logicalParentUuid?: string; timestamp?: string; effort?: string;
  isSidechain?: boolean; isMeta?: boolean; isCompactSummary?: boolean; message?: { id?: string; model?: string; content?: string | Block[] };
  attachment?: { type: string; snapshot?: { additionalWorkingDirectories?: string[] } } };

/** Reads the session's own file, as the SDK leaves out what came before a compaction and the folders it was given beside its own. */
export async function read(id: string) {
  const info = await getSessionInfo(id);
  if (!files.has(id)) await findFiles();
  if (!info || !files.has(id)) throw new Error("Claude Code no longer has this session.");
  const parents = new Map<string, string | undefined>();
  const said: { uuid: string; message: string; at: number; parts: Part[] }[] = [];
  const running = new Map<string, Extract<Part, { kind: "command" | "tool" }>>();
  let model: string | null = null, effort: string | null = null, extra: string[] = [], last: string | undefined;
  for await (const line of lines(id)) {
    const entry = parse(line);
    if (!entry?.uuid || entry.isSidechain) continue;
    parents.set(entry.uuid, entry.parentUuid ?? entry.logicalParentUuid);
    if (entry.attachment?.type === "environment") extra = entry.attachment.snapshot?.additionalWorkingDirectories ?? [];
    if (entry.type !== "user" && entry.type !== "assistant" && entry.subtype !== "compact_boundary") continue;
    last = entry.uuid;
    // Claude Code writes its own notices, such as an API error, as messages of a made-up model.
    if (entry.type === "assistant" && entry.message?.model && !entry.message.model.startsWith("<")) {
      model = entry.message.model;
      effort = entry.effort ?? effort;
    }
    if (entry.isMeta || entry.isCompactSummary) continue;
    said.push({ uuid: entry.uuid, message: entry.message?.id ?? "", at: Date.parse(entry.timestamp ?? "") || info.lastModified, parts: parts(entry, running) });
  }
  // Going back in a session leaves what was said since in its file, off the line to its last message.
  const line = new Set<string>();
  for (let at = last; at && !line.has(at); at = parents.get(at)) line.add(at);
  // A reply that ran several tools at once has them beside that line.
  const replies = new Set(said.filter((row) => row.message && line.has(row.uuid)).map((row) => row.message));
  const turns: Turn[] = [];
  for (const { at, parts } of said.filter((row) => line.has(row.uuid) || replies.has(row.message)))
    for (const part of parts) {
      if (part.kind === "player" || !turns.length) turns.push({ startedAt: at, endedAt: at, parts: [] });
      const turn = turns[turns.length - 1]!;
      turn.parts.push(part);
      turn.endedAt = at;
    }
  return { session: session(info), extra, busy: false, model, effort, turns };
}

/** What an entry shows. A tool's output, an entry of its own, goes to the running tool. */
function parts({ type, message }: Entry, running: Map<string, Extract<Part, { kind: "command" | "tool" }>>): Part[] {
  if (type === "system") return [{ kind: "compacted" }];
  const content = message?.content;
  return (typeof content === "string" ? [{ type: "text", text: content }] : content ?? []).flatMap((block: Block): Part[] => {
    if (block.type === "text") {
      const text = type === "user" ? typed(block.text ?? "") : (block.text ?? "").trim();
      return text ? [{ kind: type === "user" ? "player" : "agent", text }] : [];
    }
    if (block.type === "tool_use") {
      const input = (block.input ?? {}) as Record<string, unknown>;
      const part = (block.name === "Bash" || block.name === "PowerShell") && typeof input.command === "string"
        ? { kind: "command" as const, command: input.command, output: "", failed: false }
        : { kind: "tool" as const, name: block.name ?? "", arguments: briefArguments(input), output: "", failed: false };
      running.set(block.id ?? "", part);
      return [part];
    }
    const part = block.type === "tool_result" ? running.get(block.tool_use_id ?? "") : undefined;
    if (part) {
      part.output = brief(typeof block.content === "string" ? block.content
        : (Array.isArray(block.content) ? block.content as Block[] : []).map((row) => row.type === "text" ? row.text : `[${row.type}]`).join("\n"));
      part.failed = block.is_error === true;
    }
    return [];
  });
}

/** What the player typed, without what Claude Code puts around it or writes in their name. */
function typed(text: string) {
  const command = /<command-name>(.*?)<\/command-name>/s.exec(text);
  if (command) return `${command[1]} ${/<command-args>(.*?)<\/command-args>/s.exec(text)?.[1] ?? ""}`.trim();
  const own = text.replace(/<(system-reminder|local-command-\w+|task-notification|ide_\w+)>.*?<\/\1>/gs, "").trim();
  return own.startsWith("[Request interrupted by user") ? "" : own;
}
