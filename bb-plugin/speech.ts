import type { BbPluginApi } from "@get-bb/plugin-sdk";
import type { Thread } from "./protocol.js";

export type Speech = { kind: "working" | "reply"; text: string; id?: string } | null;

/**
 * What an embodied agent is saying: the latest message of the turn in progress, then an unread final reply.
 * Java puts a pending approval or question first.
 */
export function agentSpeech(bb: BbPluginApi) {
  // Each thread's latest top-level assistant message in its latest turn, read incrementally.
  type Reply = { text: string; replyId: number; completedAt: number };
  const said = new Map<string, Reply & { seq: number; ended: boolean; before?: Reply }>();

  async function latestMessage(threadId: string) {
    let known = said.get(threadId);
    if (!known) {
      const [start] = await bb.sdk.threads.events.list({ threadId, types: ["turn/started"], order: "desc", limit: "1" });
      known = { seq: start ? start.seq - 1 : 0, text: "", ended: false, replyId: 0, completedAt: 0 };
    }
    for (;;) {
      const events = await bb.sdk.threads.events.list({
        threadId,
        types: ["turn/started", "turn/completed", "item/completed"],
        afterSeq: String(known.seq),
        limit: "100",
      });
      for (const event of events) {
        known.seq = event.seq;
        if (event.type === "turn/started") {
          known.before = { text: known.text, replyId: known.replyId, completedAt: known.completedAt };
          Object.assign(known, { text: "", ended: false, replyId: 0, completedAt: 0 });
        } else if (event.type === "turn/completed") {
          known.ended = true;
          // Woken to carry on, an agent with nothing more answers "done": its reply is still the one before.
          if (event.data.status === "completed" && /^\W*done\W*$/i.test(known.text) && known.before) Object.assign(known, known.before);
          else {
            known.replyId = event.data.status === "completed" ? event.seq : 0;
            known.completedAt = event.createdAt;
          }
        }
        else if (event.type === "item/completed" && event.data.item.type === "agentMessage" && !event.data.item.parentToolCallId)
          known.text = event.data.item.text;
      }
      if (events.length < 100) break;
    }
    said.set(threadId, known);
    return known;
  }

  async function speech(thread: Thread): Promise<Speech> {
    if (thread.status === "active") {
      // A thread turns active before its new turn is recorded; the previous turn's reply is stale by then.
      const latest = await latestMessage(thread.id);
      return { kind: "working", text: latest.ended ? "" : latest.text };
    }
    if (thread.status !== "idle" || thread.latestAttentionAt <= (thread.lastReadAt ?? 0)) return null;
    const final = await reply(thread.id);
    return final ? { kind: "reply", text: final.text, id: final.id } : null;
  }

  async function reply(threadId: string) {
    const latest = await latestMessage(threadId);
    // A stopped turn or a new turn's commentary is not a final reply.
    return latest.replyId && latest.text.trim() ? { id: String(latest.replyId), createdAt: latest.completedAt, text: latest.text } : null;
  }

  return { speech, reply, forget: (threadId: string) => said.delete(threadId) };
}
