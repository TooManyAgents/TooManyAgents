import { createHash, randomBytes } from "node:crypto";
import { promisify } from "node:util";
import { zstdCompress } from "node:zlib";
import type { ObjectValue } from "../protocol.js";
import type { Turn } from "./contract.js";

const compress = promisify(zstdCompress);
const FRAME_BYTES = 1024 * 1024;

/** An id as BB makes them. */
export const bbId = (kind: "thr" | "evt" | "creq") =>
  `${kind}_${Array.from(randomBytes(kind === "evt" ? 20 : 10), (byte) => "23456789abcdefghijkmnpqrstuvwxyz"[byte & 31]).join("")}`;

/** A conversation to make in BB, held by an agent's own session that BB didn't start. */
export interface Conversation {
  threadId: string;
  projectId: string;
  environmentId: string;
  providerId: string;
  sessionId: string;
  title: string;
  pluginId: string;
  metadata: ObjectValue;
  model: string;
  turns: Turn[];
}

/**
 * A BB thread file (format 1, as `bb thread export` writes it), which BB's import makes a thread of: the row itself,
 * whose agent it is, its messages so far, and what BB's search finds it by. BB resumes the session when the thread gets its next message.
 */
export async function threadFile(conversation: Conversation): Promise<Uint8Array> {
  const { threadId, projectId, providerId, title } = conversation;
  const now = Date.now();
  const header = await compress(line({ kind: "header", format: "bb.thread", formatVersion: 1, projectName: null, archivedAt: null,
    threadId, projectId, providerId, title, createdAt: now, exportedAt: now }));
  const frames: Buffer[] = [];
  const table: object[] = [];
  let offset = header.length, sequence = 0, rows = 0, rawBytes = 0;
  let pending: Buffer[] = [], size = 0, events = 0;
  async function flush() {
    const frame = await compress(Buffer.concat(pending));
    table.push({ offset, compressedBytes: frame.length, rawBytes: size, rows: events, firstSequence: events ? sequence - events + 1 : 0,
      lastSequence: events ? sequence : 0, sha256: createHash("sha256").update(frame).digest("hex") });
    frames.push(frame);
    offset += frame.length;
    rows += events;
    rawBytes += size;
    pending = [];
    size = events = 0;
  }
  for (const record of records(conversation, now)) {
    const text = line(record);
    pending.push(text);
    size += text.length;
    if ("sequence" in record) { sequence = record.sequence as number; events++; }
    if (size >= FRAME_BYTES) await flush();
  }
  if (pending.length) await flush();
  // The table of frames is itself a zstd frame that readers skip, found from the end of the file.
  const seek = Buffer.from(JSON.stringify({ formatVersion: 1, frames: table, headerBytes: header.length, lastSequence: sequence, rawBytes, rows, threadId }));
  const lengths = Buffer.alloc(12);
  lengths.writeUInt32LE(0x184d2a5e, 0);
  lengths.writeUInt32LE(seek.length + 12, 4);
  lengths.writeUInt32LE(seek.length, 8);
  return Buffer.concat([header, ...frames, lengths.subarray(0, 8), seek, lengths.subarray(8), Buffer.from("BBHSEEK1")]);
}

const line = (value: object) => Buffer.from(`${JSON.stringify(value)}\n`);

function* records({ threadId, projectId, environmentId, providerId, sessionId, title, pluginId, metadata, model, turns }: Conversation, now: number): Generator<object> {
  let sequence = 0;
  const event = (type: string, data: object, at: number, turnId: string | null = null, item?: { id: string; type: string; [field: string]: unknown }) => ({
    kind: "event", id: bbId("evt"), threadId, environmentId, providerThreadId: sessionId, scopeKind: turnId ? "turn" : "thread", turnId,
    itemId: item?.id ?? null, itemKind: item?.type ?? null, parentToolCallId: null, sequence: ++sequence, type, createdAt: at,
    data: { ...data, ...(item ? { item } : {}), providerThreadId: sessionId },
  });
  yield { kind: "row", table: "threads", values: {
    id: threadId, project_id: projectId, environment_id: environmentId, provider_id: providerId, title, title_fallback: title, status: "idle",
    status_changed_at: now, latest_attention_at: now, last_read_at: now, origin_plugin_id: pluginId, created_at: now, updated_at: now,
  } };
  yield { kind: "row", table: "thread_plugin_metadata", values: { thread_id: threadId, plugin_id: pluginId, metadata_json: JSON.stringify(metadata) } };
  const events: object[] = [event("thread/identity", {}, now)], searched: object[] = [];
  const find = (kind: "title" | "user_message" | "assistant_message", text: string) => {
    const key = kind === "title" ? kind : `event:${sequence}`;
    if (text.trim()) searched.push({ kind: "row", table: "thread_search_segments", values: { id: `${threadId}:${kind}:${key}`, thread_id: threadId, source_kind: kind,
      source_key: key, source_seq: kind === "title" ? null : sequence, text: text.trim(), created_at: now, updated_at: now } });
  };
  find("title", title);
  for (const [index, { startedAt, endedAt, parts }] of turns.entries()) {
    const turnId = `${sessionId}-${index}`;
    let started = false, items = 0;
    for (const part of parts) {
      const requestId = bbId("creq");
      if (part.kind === "player") events.push(event("client/turn/requested", {
        direction: "outbound", source: "tell", initiator: "user", requestId, senderThreadId: null, originPluginId: pluginId,
        input: [{ type: "text", text: part.text, mentions: [] }], target: started ? { kind: "auto", expectedTurnId: turnId } : { kind: "new-turn" },
        execution: { model, serviceTier: "default", permissionMode: "auto", reasoningLevel: "medium", source: "client/turn/requested" },
        request: { method: "turn/start", params: {} },
      }, startedAt));
      if (part.kind === "player") find("user_message", part.text);
      if (!started) events.push(event("turn/started", {}, startedAt, turnId));
      started = true;
      if (part.kind === "player") { events.push(event("turn/input/accepted", { clientRequestId: requestId }, startedAt, turnId)); continue; }
      const id = `${turnId}-${items++}`, status = "failed" in part && part.failed ? "failed" : "completed";
      events.push(event("item/completed", {}, endedAt, turnId, part.kind === "agent" ? { type: "agentMessage", id, text: part.text }
        : part.kind === "command" ? { type: "commandExecution", id, command: part.command, cwd: "", status, approvalStatus: null, aggregatedOutput: part.output }
        : part.kind === "tool" ? { type: "toolCall", id, server: providerId, tool: part.name, arguments: part.arguments, status, result: part.output }
        : { type: "contextCompaction", id }));
      if (part.kind === "agent") find("assistant_message", part.text);
    }
    events.push(event("turn/completed", { status: "completed" }, endedAt, turnId));
  }
  // Every row comes before the first event.
  yield* searched;
  yield* events;
}
