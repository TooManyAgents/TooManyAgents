import { existsSync, readFileSync, statSync } from "node:fs";
import { readdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { experimental_defineHostEntry } from "@get-bb/plugin-sdk/host";
import { inWorld, relativeInside } from "../paths.js";
import * as acp from "./acp.js";
import * as claude from "./claude.js";
import * as codex from "./codex.js";
import { sessionKey, sessionsContract, type AcpAgent, type AgentSession, type Turn } from "./contract.js";
import { hasTerms } from "./text.js";

/** The main folder of the repository a folder is in, also from one of its worktrees. */
function repository(folder: string): string | undefined {
  const git = join(folder, ".git"), above = dirname(folder);
  try {
    const found = statSync(git, { throwIfNoEntry: false });
    if (found?.isDirectory()) return folder;
    // A worktree has a file there, which names its place in the main folder's.
    const main = found && /^gitdir: (.+)[\\/]\.git[\\/]worktrees[\\/]/.exec(readFileSync(git, "utf8"));
    if (found) return main ? resolve(folder, main[1]!) : undefined;
  } catch { return undefined; }
  return above === folder ? undefined : repository(above);
}

const places = new Map<string, { folder: string; root: string }>();

/** Where a session can go on: in its folder, or in its repository's once Claude Code removed the worktree it made there. */
function place(session: AgentSession) {
  let found = places.get(session.folder);
  if (!found) {
    const made = existsSync(session.folder) ? null : /^(.+)[\\/]\.claude[\\/]worktrees[\\/]/.exec(session.folder);
    const folder = made ? made[1]! : session.folder;
    places.set(session.folder, found = { folder, root: repository(folder) ?? folder });
  }
  return { ...session, ...found };
}

/** Without what the agent or BB added for itself, such as thread storage, a repository's .git and folders for temporary files, and what is in another of them. */
const chosen = (extra: string[], { folder, root }: { folder: string; root: string }) => [...new Set(extra.map((path) => resolve(path)))].filter((path) =>
  existsSync(path) && !/[\\/](\.|thread-storage[\\/])|^(\/private)?(\/tmp|\/var\/folders)\//.test(path) && relativeInside(tmpdir(), path) === null
    && ![folder, root].some((own) => relativeInside(own, path) !== null || relativeInside(path, own) !== null))
  .filter((path, _, all) => !all.some((other) => other !== path && relativeInside(other, path) !== null));

// What BB takes at once, with room to spare. Of a longer conversation the latest turns show; the agent remembers it all the same.
const MOST = 8_000_000;
function latest(turns: Turn[]) {
  let first = turns.length;
  for (let size = 0; first > 0; first--) if ((size += JSON.stringify(turns[first - 1]).length) > MOST) break;
  return turns.slice(first);
}

/** Every session of every agent, the newest first, how many agents have yet to answer, and which couldn't be asked. */
interface Index { sessions: AgentSession[]; looking: number; failed: string[] }
let index: Promise<Index> | undefined;

/** Done once Claude Code and Codex have answered. The others can take seconds to start, so theirs come in after. */
async function look(within: string | null, agents: AcpAgent[]) {
  places.clear();
  const folders = within ? (await readdir(within).catch(() => [])).map((name) => join(within, name)) : null;
  const signal = AbortSignal.timeout(30_000);
  const index: Index = { sessions: [], looking: 0, failed: [] };
  async function add(name: string, asked: Promise<AgentSession[]>) {
    index.looking++;
    try {
      const found = (await asked).filter(({ folder }) => folder && (!within || relativeInside(within, folder)));
      index.sessions = [...index.sessions, ...found].sort((a, b) => b.at - a.at);
    } catch (error) {
      index.failed.push(`${name}: ${error instanceof Error ? error.message : error}`);
    }
    index.looking--;
  }
  for (const agent of agents) void add(agent.name, acp.list(agent, folders, signal));
  await Promise.all([add("Claude Code", claude.list(folders)), add("Codex", codex.list(folders, signal))]);
  return index;
}

export default experimental_defineHostEntry({
  contract: sessionsContract,
  handlers: {
    async look({ within, agents }) {
      await (index = look(within, agents));
      return {};
    },
    async list({ terms, limit, within, agents, exclude, projects }) {
      const { sessions, looking, failed } = await (index ??= look(within, agents));
      const taken = new Set(exclude), named = projects.filter(({ name }) => terms.some((term) => name.toLowerCase().includes(term)));
      const names = (session: AgentSession) => {
        if (!named.length) return [];
        const { folder, root } = place(session);
        return named.filter(({ path }) => relativeInside(path, folder) !== null || relativeInside(path, root) !== null).map(({ name }) => name);
      };
      const matching = sessions.filter((session) => !taken.has(sessionKey(session.providerId, session.id)) && !inWorld(session.folder)
        && hasTerms(terms, session.title, basename(session.folder), ...names(session)));
      // One more than asked for says whether there are more.
      const shown = [];
      for (let next = 0; next < matching.length && shown.length <= limit; next += 20) {
        const some = matching.slice(next, next + 20);
        const kept = await Promise.all(some.map((session) => session.providerId !== "claude-code" || claude.conversation(session).catch(() => false)));
        shown.push(...some.filter((_, at) => kept[at]));
      }
      return {
        sessions: shown.slice(0, limit).map(place), more: shown.length > limit, looking: looking > 0, failed,
      };
    },
    async read({ providerId, id, agent, whole }, { signal }) {
      const found = agent ? await acp.read(agent, id, signal) : providerId === "codex" ? await codex.read(id, signal) : await claude.read(id);
      places.delete(found.session.folder);
      const session = place(found.session);
      if (!existsSync(session.folder)) throw new Error(`Its folder is gone: ${session.folder}`);
      const said = found.turns.flatMap(({ parts }) => parts).filter((part) => part.kind === "agent").at(-1)?.text ?? "";
      return { ...found, said, turns: whole ? latest(found.turns) : [], session, extra: chosen(found.extra, session) };
    },
    take: async ({ providerId, id }) => ({ id: providerId === "claude-code" ? await claude.take(id) : id }),
  },
});
