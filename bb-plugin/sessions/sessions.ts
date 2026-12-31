import { resolve } from "node:path";
import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { inWorld, relativeInside, worldWorkspace } from "../paths.js";
import { localHost, type MinecraftProjects } from "../projects.js";
import { ApiError, object, string, type ObjectValue, type SpawnOptions } from "../protocol.js";
import { searchThreads } from "../search.js";
import type { Development } from "../setup.js";
import { isAcp, sessionKey, sessionsContract, type AcpAgent } from "./contract.js";
import { hasTerms, searchTerms, words } from "./text.js";
import { bbId, threadFile } from "./thread-file.js";

/**
 * Which session a draft continues, as open gives it to the game and the game sends it back with the first message. One of an
 * agent in another world is a conversation of this BB, by its id, and can be of any provider.
 */
export interface Continued { ours: boolean; providerId: string; id: string }

export function continued(value: unknown): Continued | undefined {
  if (value == null) return undefined;
  const { ours, providerId, id } = object(value, "session");
  return { ours: ours === true, providerId: string(providerId, "session.providerId"), id: string(id, "session.id") };
}

/** How BB starts the ACP agents it comes with, which it doesn't tell plugins. Those the player added are in its settings. */
const ACP: Record<string, [command: string, ...args: string[]]> = {
  "acp-antigravity": ["agy", "acp"], "acp-fx": ["fx", "acp"], "acp-grok": ["grok", "agent", "stdio"],
  "acp-hermes-agent": ["hermes", "acp"], "acp-omp": ["omp", "acp"], "acp-opencode": ["opencode", "acp"],
};
// Claude Code and Codex again, whose sessions are read without them.
const SAME = ["acp-claude-acp", "acp-codex-acp"];

/**
 * Sessions a new agent can continue: Claude Code's, Codex's and ACP agents' that this BB didn't start, such as those from a terminal or
 * another BB on this computer, and those of project agents in other worlds. Nothing here looks for sessions unless the player asks.
 */
export function agentSessions(bb: BbPluginApi, projects: MinecraftProjects, development: Development, instructions: (worldId: string) => string) {
  const host = bb.hosts.experimental_client({ contract: sessionsContract });
  // A test client offers only sessions made for testing, never the developer's own. Their personal game, play, offers those.
  const within = development && development.client !== "play" ? resolve(bb.server.experimental_dataDir, "../../../sessions") : null;

  async function acpAgents(providers: Awaited<ReturnType<typeof bb.sdk.providers.list>>): Promise<AcpAgent[]> {
    const settings = await bb.sdk.plugins.getSettings({ pluginId: "provider-acp" }).catch(() => null);
    let added: { id: string; command: string; args?: string[]; env?: Record<string, string> }[] = [];
    // BB too goes on without them when this isn't a list.
    try { added = [JSON.parse(String(settings?.values.customAgents || "[]"))].flat(); } catch {}
    return providers.filter(({ available }) => available).flatMap(({ id, displayName }) => {
      const own = added.find((agent) => `acp-${agent.id}` === id), [command, ...args] = ACP[id] ?? [];
      if (SAME.includes(id) || !own && !command) return [];
      return [{ providerId: id, name: displayName, command: own?.command ?? command!, args: own ? own.args ?? [] : args, env: own?.env ?? {} }];
    });
  }

  /** What the host needs to read one session. */
  async function read({ providerId, id }: Continued, hostId: string, whole: boolean) {
    const agent = isAcp(providerId) ? (await acpAgents(await bb.sdk.providers.list({ hostId }))).find((agent) => agent.providerId === providerId) : null;
    if (agent === undefined) throw new ApiError("no_provider", "BB no longer has the agent this session is of.");
    return host.call("read", { providerId, id, agent, whole }, { hostId, timeoutMs: 60_000 });
  }

  // The sessions each conversation in this BB has had, reread once it changes.
  const known = new Map<string, { updatedAt: number; ids: string[] }>();

  /** This BB's own conversations, and the sessions they hold, which aren't offered as sessions of their own. */
  async function conversations() {
    const threads = (await Promise.all([false, true].map(async (archived) => {
      const found = [];
      for (let offset = 0; ; offset += 100) {
        const rows = await bb.sdk.threads.list({ archived, includeHidden: true, limit: 100, offset });
        found.push(...rows);
        if (rows.length < 100) return found;
      }
    }))).flat();
    // A few at a time: BB drops requests when asked about hundreds of threads at once.
    const left = threads.filter(({ id, updatedAt, providerId }) => (providerId === "claude-code" || providerId === "codex" || isAcp(providerId)) && known.get(id)?.updatedAt !== updatedAt);
    await Promise.all(Array.from({ length: 10 }, async () => {
      for (let thread; (thread = left.pop());) {
        const events = await bb.sdk.threads.events.list({ threadId: thread.id, types: ["thread/identity"], order: "desc", limit: "100" });
        known.set(thread.id, { updatedAt: thread.updatedAt, ids: events.flatMap((event) => "providerThreadId" in event.data ? [String(event.data.providerThreadId)] : []) });
      }
    }));
    return { threads, held: threads.flatMap(({ id, providerId }) => (known.get(id)?.ids ?? []).map((session) => sessionKey(providerId, session))) };
  }

  /** Conversations of project agents in other worlds, on this computer. An agent's side chats have no agent of their own. */
  async function elsewhere(threads: Awaited<ReturnType<typeof conversations>>["threads"], worldId: string, hostId: string, projectNames: Map<string, string>) {
    const open = threads.filter((thread) => thread.archivedAt == null && thread.visibility === "visible" && projectNames.has(thread.projectId)
      && thread.environmentHostId === hostId && thread.environmentStatus === "ready");
    const agents = new Set<string>();
    for (let at = 0; at < open.length; at += 200)
      for (const { threadId, metadata } of (await bb.sdk.threads.experimental_listPluginMetadata({ threadIds: open.slice(at, at + 200).map(({ id }) => id) })).threads)
        if (metadata.agentId && metadata.worldId !== worldId) agents.add(threadId);
    return open.filter(({ id }) => agents.has(id));
  }

  /** The folders of this computer's projects, a world's aside: main ones first, the deepest of each first. */
  async function projectFolders(hostId: string) {
    const sources = (await bb.sdk.projects.list()).flatMap((project) => project.sources
      .filter((source) => source.hostId === hostId && !worldWorkspace(source.path)).map((source) => ({ id: project.id, sourceId: source.id, path: source.path, main: true })));
    const extra = await Promise.all(sources.map(async ({ id, sourceId }) =>
      (await bb.sdk.projects.sources.experimental_folders.list({ projectId: id, sourceId }).catch(() => [])).map(({ path }) => ({ id, sourceId, path, main: false }))));
    return [...sources, ...extra.flat()].sort((a, b) => Number(b.main) - Number(a.main) || b.path.length - a.path.length);
  }
  type ProjectFolder = Awaited<ReturnType<typeof projectFolders>>[number];

  /** The project a session belongs to: the nearest one above its folder, else its repository's, else one with it as an extra folder. */
  function projectOf({ folder, root }: { folder: string; root: string }, folders: ProjectFolder[]) {
    const above = (path: string, main: boolean) => folders.find((project) => project.main === main && relativeInside(project.path, path) !== null);
    return above(folder, true) ?? above(root, true) ?? above(folder, false);
  }

  /** What a search goes through. */
  async function gather(worldId: string) {
    const hostId = await localHost(bb), providers = await bb.sdk.providers.list({ hostId }), agents = await acpAgents(providers);
    const [{ threads, held }, folders, projects] = await Promise.all([
      conversations(), projectFolders(hostId), bb.sdk.projects.list({ includePersonal: true }), host.call("look", { within, agents }, { hostId, timeoutMs: 60_000 }),
    ]);
    // An agent in another world keeps its conversation, so only a provider that can copy one will do.
    const copies = new Set(providers.filter(({ capabilities }) => capabilities.supportsFork).map(({ id }) => id));
    // World agents have conversations of their own, so theirs aren't offered.
    const names = new Map(projects.filter(({ sources }) => !sources.some(({ path }) => worldWorkspace(path))).map(({ id, name, kind }) => [id, kind === "personal" ? "No project" : name]));
    return { hostId, agents, held, folders, names, others: await elsewhere(threads.filter(({ providerId }) => copies.has(providerId)), worldId, hostId, names) };
  }
  // said: what the last query found in the conversations of other worlds, as the game asks again while agents have yet to answer.
  let gathered: { worldId: string; from: ReturnType<typeof gather>; query?: string; said?: ReturnType<typeof searchThreads>; warned?: boolean } | undefined;

  /**
   * The sessions a query finds by title or project, and those of other worlds by all that was said too; every one for a blank
   * query. The newest first, each with its project if there is one. Fresh looks for new ones, which takes longer. While
   * looking, some agents have yet to answer, so asking again can find more.
   */
  async function list(worldId: string, query: string, limit: number, fresh: boolean) {
    if (fresh || gathered?.worldId !== worldId) {
      const from = gather(worldId);
      gathered = { worldId, from };
      from.catch(() => { if (gathered?.from === from) gathered = undefined; });
    }
    const search = gathered!, terms = searchTerms(query);
    const { hostId, agents, held, folders, names, others } = await search.from;
    if (search.query !== query) {
      search.query = query;
      search.said = others.length ? searchThreads(bb, query) : Promise.resolve(new Map());
    }
    const said = await search.said!;
    const { sessions, more, looking, failed } = await host.call("list", {
      terms, limit, within, agents, exclude: held, projects: folders.map(({ id, path }) => ({ path, name: names.get(id) ?? "" })),
    }, { hostId, timeoutMs: 60_000 });
    if (!looking && !search.warned) {
      search.warned = true;
      for (const reason of failed) bb.log.warn(`Could not look for sessions of ${reason}`);
    }
    const found = [
      ...sessions.map((session) => ({ ...session, ours: false, projectId: projectOf(session, folders)?.id ?? "", said: "" })),
      ...others.flatMap((thread) => {
        const title = thread.title ?? thread.titleFallback ?? "";
        const named = hasTerms(terms, title, names.get(thread.projectId)!);
        return named || said.has(thread.id) ? [{
          ours: true, providerId: thread.providerId, id: thread.id, title, folder: thread.environmentPath ?? "", at: thread.updatedAt,
          projectId: thread.projectId, said: named ? "" : said.get(thread.id)!,
        }] : [];
      }),
    ].sort((a, b) => b.at - a.at);
    return { sessions: found.slice(0, limit), more: more || found.length > limit, looking, failed: failed.map((reason) => reason.split(":")[0]!) };
  }

  /** What a draft that continues a session starts with, and what the player sees of it. */
  async function open(chosen: Continued) {
    const hostId = await localHost(bb);
    const { model, effort, ...draft } = chosen.ours ? await openOurs(chosen.id) : await openSession(chosen, hostId);
    const catalog = await bb.sdk.system.executionOptions({ providerId: chosen.providerId, hostId });
    // Another model would have to read the whole conversation again.
    const same = [...catalog.models, ...catalog.selectedOnlyModels].find((row) => row.model === model);
    return {
      projectId: draft.projectId, providerId: chosen.providerId, ...(same ? { model: same.model, reasoningLevel: effort ?? same.defaultReasoningEffort } : {}),
      // Its folder becomes a project once its agent spawns.
      ...(draft.projectId ? {} : { newProject: { folder: draft.session.root, name: (await projects.propose(draft.session.root)).name } }),
      session: { ...chosen, ...draft.session },
    };
  }

  async function openSession(chosen: Continued, hostId: string) {
    const { session, extra, busy, model, effort, said } = await read(chosen, hostId, false);
    if (inWorld(session.folder)) throw new ApiError("world_session", "Only a project agent can continue a session.");
    const folders = await projectFolders(hostId);
    const project = projectOf(session, folders);
    const has = folders.filter((folder) => folder.id === project?.id);
    return {
      projectId: project?.id ?? "", model, effort,
      session: {
        busy, title: session.title, at: session.at, folder: session.folder, root: session.root, said: words(said),
        // The folders it could use that its project lacks.
        extra: extra.filter((path) => !has.some((folder) => relativeInside(folder.path, path) !== null || relativeInside(path, folder.path) !== null)),
      },
    };
  }

  async function openOurs(threadId: string) {
    const [thread, options, { output }] = await Promise.all([
      bb.sdk.threads.get({ threadId }), bb.sdk.threads.defaultExecutionOptions({ threadId }), bb.sdk.threads.output({ threadId }),
    ]);
    if (!thread.environmentId) throw new ApiError("no_session", "This conversation never started.");
    const { path } = await bb.sdk.environments.get({ environmentId: thread.environmentId });
    return {
      projectId: thread.projectId, model: options?.model, effort: options?.reasoningLevel,
      session: { busy: false, title: thread.title ?? thread.titleFallback ?? "", at: thread.updatedAt, folder: path ?? "", root: path ?? "", said: words(output ?? ""), extra: [] },
    };
  }

  /** The project a session's agent starts in, made now if there is none yet, with these folders added to it. */
  async function project(projectId: unknown, root: string, extra: unknown) {
    const folders = await projectFolders(await localHost(bb));
    const found = projectId ? folders.find((folder) => folder.id === projectId) : projectOf({ folder: root, root }, folders);
    if (!found) return { id: (await projects.create(undefined, root, undefined, extra)).id };
    await projects.moveExtraFolders(found.id, found.sourceId, [], extra);
    return { id: found.id };
  }

  /** Makes a conversation of this BB that goes on from a session, and gives its id. Calls record just before the conversation exists. */
  const start = (chosen: Continued, spawn: SpawnOptions, metadata: ObjectValue, record: () => Promise<unknown>) =>
    chosen.ours ? copy(chosen.id, metadata, record) : bringIn(chosen, spawn, metadata, record);

  /** Sends that conversation its first new message. */
  async function send(threadId: string, chosen: Continued, { input, model, reasoningLevel, serviceTier, permissionMode, sessionOptions }: SpawnOptions, worldId: string) {
    // A continued session keeps the instructions it started with, except Claude's, so ours come with the first message.
    const told = chosen.providerId === "codex" || isAcp(chosen.providerId)
      ? [{ type: "text" as const, text: instructions(worldId), mentions: [], visibility: "agent-only" as const }, ...input!] : input!;
    try {
      if (sessionOptions && Object.keys(sessionOptions).length) await bb.sdk.threads.update({ threadId, sessionOptions });
      const thread = await bb.sdk.threads.get({ threadId });
      await bb.sdk.threads.send({ threadId, mode: "start", model, reasoningLevel, serviceTier, permissionMode, input: told,
        executionInputSources: { model: "explicit", reasoningLevel: "explicit", serviceTier: "explicit", permissionMode: "explicit" } });
      return thread;
    } catch (error) {
      // What the player doesn't see of it waits for the next message, as a notice does. They still have their own words.
      const unseen = told.flatMap((part) => part.type === "text" && part.visibility === "agent-only" ? [part.text] : []);
      if (unseen.length) await bb.storage.kv.set(`notice:${threadId}`, unseen.join("\n\n"));
      throw error;
    }
  }

  /** Copies a conversation of this BB, so the agent that has it keeps its own. */
  async function copy(sourceThreadId: string, metadata: ObjectValue, record: () => Promise<unknown>) {
    const [source, had] = await Promise.all([bb.sdk.threads.get({ threadId: sourceThreadId }), bb.sdk.threads.getPluginMetadata({ threadId: sourceThreadId })]);
    const environment = source.environmentId ? await bb.sdk.environments.get({ environmentId: source.environmentId }) : null;
    if (source.archivedAt != null || environment?.status !== "ready") throw new ApiError("no_session", "This conversation can't be copied, as its agent was archived or its folder is gone.");
    await record();
    return (await bb.sdk.threads.fork({
      sourceThreadId, title: source.title ?? undefined, pluginMetadata: { ...metadata, ...(had.continued ? { continued: true } : {}) },
    })).id;
  }

  async function bringIn(chosen: Continued, { projectId, model }: SpawnOptions, metadata: ObjectValue, record: () => Promise<unknown>) {
    const hostId = await localHost(bb);
    // Claude's is copied. Any other session can only be one agent's.
    if (chosen.providerId !== "claude-code" && (await conversations()).held.includes(sessionKey(chosen.providerId, chosen.id)))
      throw new ApiError("session_taken", "Another agent already continues this session.");
    const { session, busy, turns } = await read(chosen, hostId, true);
    if (busy) throw new ApiError("session_open", "This session is still open in Codex. Close it there, then send this again.");
    const environmentId = await checkout(projectId!, hostId, session.folder);
    const { id: sessionId } = await host.call("take", { providerId: chosen.providerId, id: chosen.id }, { hostId, timeoutMs: 60_000 });
    const threadId = bbId("thr");
    await record();
    await bb.sdk.threads.experimental_import({ file: await threadFile({
      threadId, projectId: projectId!, environmentId, providerId: chosen.providerId, sessionId, title: session.title, pluginId: bb.pluginId,
      metadata: { ...metadata, continued: true }, model: model!, turns,
    }) });
    return threadId;
  }

  /** BB's environment for a folder as it is. A session goes on in the folder it was in, which may be a worktree or below its project's. */
  async function checkout(projectId: string, hostId: string, path: string) {
    // A worktree BB made has one of another kind.
    const [existing] = await bb.sdk.environments.list({ projectId, hostId, path, status: "ready", limit: 1 });
    return (existing ?? await bb.sdk.environments.experimental_create({ projectId, hostId, provider: { id: "project-checkout", inputs: { path } }, hold: "user", wait: true })).id;
  }

  return { list, open, project, start, send };
}
export type AgentSessions = ReturnType<typeof agentSessions>;
