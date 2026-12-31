import { z } from "zod";

/** An agent BB runs over the Agent Client Protocol, and how to start it. */
const acpAgent = z.object({ providerId: z.string(), name: z.string(), command: z.string(), args: z.array(z.string()), env: z.record(z.string(), z.string()) });
export type AcpAgent = z.infer<typeof acpAgent>;
export const isAcp = (providerId: string) => providerId.startsWith("acp-");

const part = z.discriminatedUnion("kind", [
  z.object({ kind: z.literal("player"), text: z.string() }),
  z.object({ kind: z.literal("agent"), text: z.string() }),
  z.object({ kind: z.literal("command"), command: z.string(), output: z.string(), failed: z.boolean() }),
  z.object({ kind: z.literal("tool"), name: z.string(), arguments: z.record(z.string(), z.unknown()), output: z.string(), failed: z.boolean() }),
  z.object({ kind: z.literal("compacted") }),
]);
export type Part = z.infer<typeof part>;
/** What the player asked and all the agent did about it, in order. */
const turn = z.object({ startedAt: z.number(), endedAt: z.number(), parts: z.array(part) });
export type Turn = z.infer<typeof turn>;

const session = z.object({
  providerId: z.string(),
  id: z.string(),
  title: z.string(),
  folder: z.string(),
  at: z.number(),
});
/** root: the main folder of the repository its folder is in, which may be a worktree; else the folder itself. */
const placed = session.extend({ root: z.string() });
export type AgentSession = z.infer<typeof session>;
/** Two agents can give their sessions the same id. */
export const sessionKey = (providerId: string, id: string) => `${providerId} ${id}`;

// within: only sessions run in a folder of this one. agents: the ones to ask besides Claude Code and Codex.
const where = { within: z.string().nullable(), agents: z.array(acpAgent) };
// agent: how to start it, unless it is Claude Code or Codex.
const which = z.object({ providerId: z.string(), id: z.string(), agent: acpAgent.nullable() });

/** What runs on the computer the sessions are on: BB starts it when it is first asked, and stops it when idle. */
export const sessionsContract = {
  /** Reads which sessions there are now, for list to go through. Claude Code's and Codex's are there once it is done, others as their agent answers. */
  look: { input: z.object(where), output: z.object({}) },
  /** The sessions whose title or project has every term, the newest first. exclude: those that are agents already, as sessionKey gives them. */
  list: {
    input: z.object({
      ...where, terms: z.array(z.string()), limit: z.number().int().positive(),
      exclude: z.array(z.string()), projects: z.array(z.object({ path: z.string(), name: z.string() })),
    }),
    // looking: whether some agents have yet to answer.
    output: z.object({ sessions: z.array(placed), more: z.boolean(), looking: z.boolean(), failed: z.array(z.string()) }),
  },
  read: {
    // whole: with all that was said, not just the last thing.
    input: which.extend({ whole: z.boolean() }),
    // said: what the agent said last. extra: the other folders it could use. busy: open elsewhere, so it can't go on here yet.
    output: z.object({ session: placed, said: z.string(), extra: z.array(z.string()), busy: z.boolean(), model: z.string().nullable(), effort: z.string().nullable(), turns: z.array(turn) }),
  },
  /** The session to work in: Claude's is a copy, so the one in the terminal stays as it was; any other agent's is the same one. */
  take: {
    input: which.omit({ agent: true }),
    output: z.object({ id: z.string() }),
  },
};
