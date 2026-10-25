import type { BbPluginApi } from "@get-bb/plugin-sdk";
import type { Agent, Args, ObjectValue, Sdk } from "./protocol.js";

// What BB's own composer offers after "/", "$" and "@": the same lists, ranked the same way.
const LIMIT = 8;

/** Exact, prefix, substring, then letters in order; null when the text doesn't match at all. */
export function matchRank(texts: string[], query: string) {
  const needle = query.trim().toLowerCase();
  if (!needle) return 0;
  const values = texts.map((text) => text.trim().toLowerCase());
  if (values.some((text) => text === needle)) return 0;
  if (values.some((text) => text.startsWith(needle))) return 1;
  if (values.some((text) => text.includes(needle))) return 2;
  const inOrder = (text: string) => {
    let at = 0;
    for (const letter of text) if (letter === needle[at] && ++at === needle.length) return true;
    return false;
  };
  return values.some(inOrder) ? 3 : null;
}

function ranked<T>(items: T[], texts: (item: T) => string[], query: string) {
  return items
    .map((item, index) => ({ item, index, rank: matchRank(texts(item), query) }))
    .filter((entry): entry is { item: T; index: number; rank: number } => entry.rank !== null)
    .sort((a, b) => a.rank - b.rank || a.index - b.index);
}

export function composerSuggestions(bb: BbPluginApi) {
  /** The agent's project and environment, or a draft's chosen project. */
  async function scope(agent: Agent | undefined, data: ObjectValue) {
    if (agent?.threadId) {
      const thread = (await bb.sdk.threads.get({ threadId: agent.threadId })) as unknown as ObjectValue;
      return { projectId: String(thread.projectId ?? agent.projectId), environmentId: String(thread.environmentId ?? ""), threadId: agent.threadId };
    }
    return { projectId: String(data.projectId || agent?.projectId || ""), environmentId: "", threadId: "" };
  }

  /** The provider's triggers, its commands and skills, and its goal action. Java filters as the player types. */
  async function commands(agent: Agent | undefined, data: ObjectValue) {
    const provider = String(data.providerId ?? "");
    const where = await scope(agent, data);
    const catalog = (await bb.sdk.providers.catalog()) as unknown as ObjectValue[];
    const info = (catalog.find((entry) => entry.id === provider)?.info ?? {}) as ObjectValue;
    const actions = (info.composerActions ?? []) as ObjectValue[];
    const triggers = actions.filter((action) => action.kind === "skills").map((action) => String(action.trigger));
    if (!where.projectId || !provider || !triggers.length) return { triggers, commands: [] };
    const listed = (await bb.sdk.projects.commands({
      projectId: where.projectId,
      provider,
      ...(where.environmentId ? { environmentId: where.environmentId } : {}),
    } as Args<Sdk["projects"]["commands"]>)).commands as unknown as ObjectValue[];
    // A new conversation has nothing to compact yet.
    const commands = listed.filter((command) => where.threadId || !(command.source === "command" && command.origin === "builtin" && command.name === "compact"));
    // Plan mode is left out on purpose; goal is offered like any other command.
    for (const action of actions) {
      const command = action.command as ObjectValue | undefined;
      if (action.kind !== "goal" || !command || commands.some((entry) => entry.name === command.name)) continue;
      commands.unshift({ name: command.name, trigger: command.trigger, source: "command", origin: "user", description: "Set a goal for this agent", argumentHint: null });
    }
    return { triggers, commands };
  }

  /** Workspace paths, threads and projects matching what follows "@", grouped like BB's own menu. */
  async function mentions(agent: Agent | undefined, data: ObjectValue) {
    const query = String(data.query ?? "").trim();
    if (!query) return { groups: [] };
    const where = await scope(agent, data);
    const [paths, threads, projects] = await Promise.all([
      where.projectId
        ? bb.sdk.projects.paths({
            projectId: where.projectId,
            query,
            limit: String(LIMIT),
            includeDirectories: "true",
            includeFiles: "true",
            ...(where.environmentId ? { environmentId: where.environmentId } : {}),
          } as Args<Sdk["projects"]["paths"]>).then((result) => (result.paths as unknown as ObjectValue[]), () => [])
        : Promise.resolve([]),
      bb.sdk.threads.list({ limit: 300 } as Args<Sdk["threads"]["list"]>).then((rows) => rows as unknown as ObjectValue[], () => []),
      bb.sdk.projects.list().then((result) => {
        const value = result as unknown as ObjectValue;
        return [...((value.projects ?? []) as ObjectValue[]), ...(value.personalProject ? [value.personalProject as ObjectValue] : [])];
      }, () => [] as ObjectValue[]),
    ]);
    const names = new Map(projects.map((project) => [String(project.id), String(project.name ?? "")]));
    const title = (thread: ObjectValue) => String(thread.title || thread.titleFallback || thread.id).trim();

    const groups = [
      {
        key: "threads",
        label: "Threads",
        items: ranked(threads.filter((thread) => thread.id !== where.threadId && thread.visibility !== "hidden"), (thread) => [title(thread), String(thread.id)], query)
          .slice(0, LIMIT)
          .map(({ item, rank }) => ({
            rank,
            label: title(item),
            detail: item.projectId !== where.projectId ? (names.get(String(item.projectId)) ?? "") : "",
            replacement: `thread:${item.id}`,
            resource: { kind: "thread", threadId: item.id, projectId: item.projectId, label: title(item) },
          })),
      },
      {
        key: "projects",
        label: "Projects",
        items: ranked(projects, (project) => [String(project.name ?? ""), String(project.id)], query)
          .slice(0, LIMIT)
          .map(({ item, rank }) => ({
            rank,
            label: String(item.name || item.id),
            detail: "",
            replacement: `project:${item.id}`,
            resource: { kind: "project", projectId: item.id, label: String(item.name || item.id) },
          })),
      },
      {
        key: "paths",
        label: "Workspace",
        items: paths.map((path) => {
          const folder = path.kind === "directory";
          const value = folder && !String(path.path).endsWith("/") ? `${path.path}/` : String(path.path);
          return {
            rank: matchRank([String(path.name), String(path.path)], query) ?? 4,
            label: value,
            detail: "",
            folder,
            replacement: value,
            resource: { kind: "path", source: "workspace", entryKind: folder ? "directory" : "file", path: path.path, label: path.name },
          };
        }),
      },
    ];
    // A query with a slash is looking for a file, so paths lead; otherwise the closest match leads.
    const order = query.includes("/") ? ["paths", "threads", "projects"] : ["threads", "projects", "paths"];
    return {
      groups: groups
        .filter((group) => group.items.length)
        .map((group) => ({ ...group, best: Math.min(...group.items.map((item) => item.rank)) }))
        .sort((a, b) => a.best - b.best || order.indexOf(a.key) - order.indexOf(b.key))
        .map(({ key, label, items }) => ({ key, label, items: items.map(({ rank: _rank, ...item }) => item) })),
    };
  }

  return { commands, mentions };
}
