import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { z } from "zod";
import type { MinecraftWorlds } from "./minecraft.js";
import { ApiError, describe, object, string, type ObjectValue, type Session, type SpawnOptions } from "./protocol.js";
import { inWorld, samePath, worldWorkspace } from "./paths.js";

// Minecraft dye names. This world's own project is always white and "No project" light gray.
const DYES = ["red", "orange", "yellow", "lime", "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink"];

type Projects = Awaited<ReturnType<BbPluginApi["sdk"]["projects"]["list"]>>;

/** The world project's name. A joined world is named for its host, so it can't be mistaken for one of this player's worlds. */
function worldProjectName(world: ObjectValue) {
  if (!world.joined) return `Too Many Agents: ${world.name}`;
  return `Too Many Agents: ${world.name} (${typeof world.host === "string" && world.host ? `${world.host}'s` : "server"})`;
}

export type ProviderState = Awaited<ReturnType<BbPluginApi["sdk"]["system"]["providerStates"]>>["providers"][number];

export async function localHost(bb: BbPluginApi) {
  const { primaryHostId } = await bb.sdk.system.config();
  if (!primaryHostId) throw new ApiError("host_unavailable", "BB local host daemon is unavailable");
  return primaryHostId;
}

export function minecraftProjects(bb: BbPluginApi, worlds: MinecraftWorlds) {
  const creating = new Map<string, Promise<string>>();
  // Each folder's extra folders, by its source. The game asks for the projects every five seconds, and BB lists these a folder at a time.
  const extraFolders = new Map<string, { at: number; folders: Promise<{ id: string; path: string }[]> }>();
  async function extraFoldersOf(projectId: string, sourceId: string) {
    const known = extraFolders.get(sourceId);
    if (known && Date.now() - known.at < 30_000) return known.folders;
    // Kept before it is answered, so that a change meanwhile drops it along with its old answer.
    const folders = bb.sdk.projects.sources.experimental_folders.list({ projectId, sourceId }).then((list) => list.map(({ id, path }) => ({ id, path })));
    const entry = { at: Date.now(), folders };
    extraFolders.set(sourceId, entry);
    folders.catch(() => { if (extraFolders.get(sourceId) === entry) extraFolders.delete(sourceId); });
    return folders;
  }

  function color(value: unknown): string | undefined {
    if (value === undefined) return undefined;
    if (typeof value !== "string" || !DYES.includes(value))
      throw new ApiError("invalid_project_color", `Choose one of ${DYES.join(", ")}`);
    return value;
  }

  // A project without a color takes a dye no other project uses, when one is left.
  function unused(taken: Set<string>) {
    const free = DYES.filter((dye) => !taken.has(dye));
    const pool = free.length ? free : DYES;
    return pool[Math.floor(Math.random() * pool.length)]!;
  }

  async function configure(live: Session, projectId: string, name: unknown, value: unknown, folders: unknown) {
    const selectedColor = color(value);
    const id = projectId === "world" ? await ensureWorldProject(live) : projectId;
    const project = name === undefined
      ? await bb.sdk.projects.get({ projectId: id })
      : await bb.sdk.projects.update({ projectId: id, name: string(name, "name") });
    if (selectedColor !== undefined) await bb.storage.kv.set(`project-color:${id}`, selectedColor);
    if (folders !== undefined) await moveFolders(id, project.sources, folders);
    return project;
  }

  /**
   * BB keeps one folder per computer for each project, each with extra folders its agents there can also use. A row
   * without an id is this computer's first folder. A row's removed and added name the extra folders to take out and put in.
   */
  async function moveFolders(projectId: string, sources: { id: string; path: string }[], value: unknown) {
    if (!Array.isArray(value)) throw new ApiError("invalid_request", "folders must be a list");
    for (const row of value) {
      const folder = object(row, "folder");
      const path = string(folder.path, "folder path").trim();
      let sourceId: string;
      if (folder.id === undefined) {
        const primaryHostId = await localHost(bb);
        sourceId = (await bb.sdk.projects.sources.add({ projectId, type: "local_path", hostId: primaryHostId, path })).id;
      } else {
        sourceId = string(folder.id, "folder id");
        const source = sources.find((source) => source.id === sourceId);
        if (!source) throw new ApiError("folder_missing", "That folder was removed in BB");
        if (source.path !== path) await bb.sdk.projects.sources.update({ projectId, sourceId, type: "local_path", path });
      }
      await moveExtraFolders(projectId, sourceId, folder.removed, folder.added);
    }
  }

  /**
   * Takes extra folders out by id and puts others in by path. Sent again after a save that failed partway, so a folder
   * already gone or already listed is skipped, and changes made in BB meanwhile stay.
   */
  async function moveExtraFolders(projectId: string, sourceId: string, removed: unknown = [], added: unknown = []) {
    const strings = (value: unknown, label: string) => {
      if (!Array.isArray(value)) throw new ApiError("invalid_request", `${label} must be a list`);
      return value.map((item) => string(item, label).trim());
    };
    const out = new Set(strings(removed, "removed folders")), paths = strings(added, "added folders");
    if (!out.size && !paths.length) return;
    const folders = bb.sdk.projects.sources.experimental_folders;
    try {
      const current = await folders.list({ projectId, sourceId });
      for (const folder of current)
        if (out.has(folder.id)) await folders.remove({ projectId, sourceId, folderId: folder.id });
      for (const path of paths)
        if (!current.some((folder) => !out.has(folder.id) && samePath(folder.path, path)))
          await folders.add({ projectId, sourceId, path });
    } finally { extraFolders.delete(sourceId); }
  }

  /**
   * The project of a folder on this computer, or what a new one there would be called: the folder's name, after the folders
   * it is in as far as needed to tell it from other projects, as BB lets two have the same name.
   */
  async function propose(folder: string) {
    if (inWorld(folder)) throw new ApiError("world_folder", "That folder belongs to a world. Choose another one.");
    const [{ primaryHostId }, projects] = await Promise.all([bb.sdk.system.config(), bb.sdk.projects.list()]);
    const found = projects.find(({ sources }) => sources.some((source) => source.hostId === primaryHostId && samePath(source.path, folder)));
    if (found) return { projectId: found.id, name: found.name };
    const taken = new Set(projects.map(({ name }) => name.toLowerCase())), parts = folder.split(/[\\/]/).filter(Boolean);
    let from = parts.length - 1;
    while (from > 0 && taken.has(parts.slice(from).join("/").toLowerCase())) from--;
    return { projectId: "", name: parts.slice(from).join("/") || folder };
  }

  /** Makes a folder a project, or gives the one it is already. Without a name it gets the proposed one. */
  async function create(name: string | undefined, folder: string, value: unknown, extra: unknown) {
    const selectedColor = color(value);
    const { name: proposed } = await propose(folder);
    const primaryHostId = await localHost(bb);
    const project = await bb.sdk.projects.create({ name: name ?? proposed, source: { type: "local_path", hostId: primaryHostId, path: folder } });
    // If BB refuses one, the project stays, as BB gives the same one when it is created again.
    await moveExtraFolders(project.id, project.sources.find((source) => source.hostId === primaryHostId)!.id, [], extra);
    if (selectedColor !== undefined) await bb.storage.kv.set(`project-color:${project.id}`, selectedColor);
    return project;
  }

  /**
   * The git repositories on this computer that aren't projects yet, the latest used first, as BB's own setup guide finds
   * them. It waits while the system asks the player whether folders may be read, so it gives up before the game does.
   */
  async function discover() {
    const primaryHostId = await localHost(bb);
    const signal = AbortSignal.timeout(60_000);
    const { repos, truncated, unreadableCount } = await bb.sdk.hosts.experimental_discoverRepos({ hostId: primaryHostId, signal }).catch((error) => {
      if (!signal.aborted) throw error;
      throw new ApiError("timed_out", "It took too long. If your computer is asking to allow access to your folders, answer it and try again.");
    });
    return {
      repos: repos.filter((repo) => !repo.projectId).map(({ path, name, lastActivityAt }) => ({ path, name, lastActivityAt: Date.parse(lastActivityAt) })),
      incomplete: truncated || unreadableCount > 0,
    };
  }

  /** Makes each repository a project, or keeps the one BB already has there, so this can be repeated. One failing doesn't stop the rest. */
  async function importRepos(repos: unknown) {
    if (!Array.isArray(repos)) throw new ApiError("invalid_request", "repos must be a list");
    const imported: string[] = [];
    const failed: { path: string; reason: string }[] = [];
    for (const path of repos) {
      try { imported.push((await create(undefined, string(path, "path"), undefined, [])).id); }
      catch (error) { failed.push({ path: String(path), reason: describe(error) }); }
    }
    return { imported, failed };
  }

  async function metadata(live: Session) {
    const world = object(await worlds.callback(live, "world_metadata", {}));
    if (typeof world.worldProjectId === "string" && world.worldProjectId)
      worlds.worldProjects.set(live.worldId, world.worldProjectId);
    if (shared(world)) worlds.sharedWorlds.add(live.worldId);
    if (typeof world.player === "string") worlds.players.set(live.worldId, world.player);
    if (world.rules && typeof world.rules === "object") worlds.rules.set(live.worldId, world.rules as Record<string, unknown>);
    return world;
  }

  /**
   * Whether other players share the world, or have: this player joined it, it's open to others, someone ever joined it
   * (shared), or another player placed something in it.
   */
  function shared(world: ObjectValue) {
    if (world.joined === true || world.published === true || world.shared === true) return true;
    const rows = ["stations", "screenLinks"].flatMap((key) => Array.isArray(world[key]) ? world[key] : []);
    // The host says which are this player's.
    return rows.some((row) => object(row).mine === false);
  }

  /**
   * This world's BB project: its saved mapping, else the project that owns its workspace folder, else a new one.
   * known: the world's metadata, when the caller has just read it; listed: BB's projects, personal ones included, likewise.
   */
  async function ensureWorldProject(live: Session, known?: ObjectValue, listed?: Projects): Promise<string> {
    const previous = creating.get(live.worldId);
    if (previous) return previous;
    const work = (async () => {
      const world = known ?? await metadata(live);
      const [folder, { primaryHostId }] = await Promise.all([worlds.callback(live, "world.workspace", {}), bb.sdk.system.config()]);
      const path = string(object(folder).path, "workspace path");
      if (!primaryHostId)
        throw new ApiError("host_unavailable", "BB local host daemon is unavailable");
      // A project created before a lost mapping response is found by its owned folder, so a retry never duplicates it.
      const projects = listed?.filter((project) => project.kind !== "personal") ?? await bb.sdk.projects.list();
      let project = projects.find((project) => project.id === world.worldProjectId)
        ?? projects.find((project) =>
          project.sources.some((source) => source.path === path && source.hostId === primaryHostId));
      if (!project) {
        project = await bb.sdk.projects.create({
          name: worldProjectName(world),
          source: { type: "local_path", hostId: primaryHostId, path },
        });
        await hideInSidebar(project.id);
      }
      if (world.worldProjectId !== project.id) await worlds.callback(live, "world.project", { projectId: project.id });
      worlds.worldProjects.set(live.worldId, project.id);
      return project.id;
    })();
    creating.set(live.worldId, work);
    // Only one lookup or creation at a time; a failure is retried by the next sync or spawn.
    work.then(() => creating.delete(live.worldId), () => creating.delete(live.worldId));
    return work;
  }

  // New worlds start in Thread list's More menu, where the user can show them again.
  async function hideInSidebar(projectId: string) {
    try {
      const { preferences } = await bb.sdk.plugins.callRpc({
        pluginId: "thread-list", method: "listPreferences", input: null,
        outputSchema: z.object({ preferences: z.object({ hiddenGroups: z.array(z.string()) }) }),
      });
      await bb.sdk.plugins.callRpc({
        pluginId: "thread-list", method: "setPreference",
        input: { key: "hiddenGroups", value: [...preferences.hiddenGroups, `project:${projectId}`] },
        outputSchema: z.unknown(),
      });
    } catch (error) {
      bb.log.warn(`Could not hide world project ${projectId} in the sidebar: ${describe(error)}`);
    }
  }

  /** A machine's name as the game shows it: "This computer" for the one BB runs on, else BB's name for it. */
  function machineName(host: { id: string; name: string }, primaryHostId: string) {
    return host.id === primaryHostId ? "This computer" : host.name;
  }

  /** BB's machines, this computer first. A world agent only ever runs on this computer. */
  async function machines() {
    const primaryHostId = await localHost(bb);
    const hosts = (await bb.sdk.hosts.list({ type: "persistent" })).filter((host) => host.lifecycle.phase === "active");
    return { primaryHostId, hosts: hosts.sort((a, b) => Number(b.id === primaryHostId) - Number(a.id === primaryHostId)) };
  }

  /** What BB takes a while to find out about a machine. An answer serves for five minutes, and a failed read is asked again. */
  function remembered<T>(read: (hostId: string) => Promise<T>) {
    const known = new Map<string, { at: number; answer: Promise<T> }>();
    return {
      ask(hostId: string, fresh = false) {
        const last = known.get(hostId);
        if (last && !fresh && Date.now() - last.at < 300_000) return last.answer;
        const answer = read(hostId);
        known.set(hostId, { at: Date.now(), answer });
        answer.catch(() => { if (known.get(hostId)?.answer === answer) known.delete(hostId); });
        return answer;
      },
      forget: () => known.clear(),
    };
  }

  // Each read runs several npm commands for every provider. BB says when one is installed or updated, or an answer has changed.
  const clis = remembered((hostId) => bb.sdk.hosts.providerCliStatus({ hostId }));
  bb.onDispose(bb.sdk.subscribe({
    event: "host:changed",
    callback: ({ changes }) => { if (changes.some((change) => change.startsWith("provider-cli-"))) clis.forget(); },
  }));
  /** The provider CLIs on a machine, and whether each has an update. */
  const providerClis = (hostId: string) => clis.ask(hostId);

  /**
   * The providers a machine can run: all of them but those BB finds missing there, or too old to run. Pickers offer these.
   * Whether each is signed in takes BB most of a second to find out, which providerStates asks ahead of a spawn.
   */
  async function installedProviders(hostId: string) {
    const [{ providers }, status] = await Promise.all([bb.sdk.system.executionOptions({ hostId }), providerClis(hostId)]);
    return providers.filter((row) => row.available).map((row) => row.id)
      .filter((id) => !status[id] || (status[id].installed && !status[id].versionUnsupported));
  }

  const readiness = remembered((hostId) => bb.sdk.system.providerStates({ hostId }).then(({ providers }) => providers));
  /**
   * Each provider on a machine as BB's settings show it: ready, or what it needs, such as a sign-in; none while it's
   * disconnected. An open draft asks ahead of its spawn: a provider signed out within the five minutes an answer serves
   * is found out only when its thread starts. fresh asks again.
   */
  const providerStates = (hostId: string, fresh = false) => readiness.ask(hostId, fresh);

  /** Every machine with its installed providers, for choices that aren't tied to a project. */
  async function machineList() {
    const { primaryHostId, hosts } = await machines();
    return {
      machines: await Promise.all(hosts.map(async (host) => ({
        id: host.id,
        name: machineName(host, primaryHostId),
        local: host.id === primaryHostId,
        connected: host.status === "connected",
        lastSeenAt: host.lastSeenAt,
        providers: host.status === "connected" ? await installedProviders(host.id).catch(() => []) : [],
      }))),
    };
  }

  /** The machine an agent with this environment runs on, named as a sentence names it. */
  async function hostOf(projectId: string, environment: NonNullable<SpawnOptions["environment"]>) {
    const { primaryHostId, hosts } = await machines();
    const id = (await environmentHost(projectId, environment, primaryHostId)) ?? primaryHostId;
    const local = id === primaryHostId;
    return { id, local, name: local ? "this computer" : hosts.find((row) => row.id === id)?.name ?? "that machine" };
  }

  /** A project's folder on a machine; without one named, this computer's folder, else the project's default. */
  function source<T extends { hostId: string; isDefault: boolean }>(sources: T[], primaryHostId: string, hostId?: string) {
    if (hostId) return sources.find((row) => row.hostId === hostId);
    return sources.find((row) => row.hostId === primaryHostId) ?? sources.find((row) => row.isDefault) ?? sources[0];
  }

  async function worktreeAvailable(projectId: string, hostId: string) {
    const providers = await bb.sdk.environments.listProviders({ projectId, hostId });
    return providers.some((row) =>
      row.id === "git-worktree" && (!row.availability || row.availability.status === "available"));
  }

  /** Every machine with whether this project is set up on it, as BB's own picker shows them. */
  async function creationOptions(live: Session, projectId: string) {
    const world = await metadata(live);
    const own = !projectId || projectId === "world" || projectId === world.worldProjectId;
    const { primaryHostId, hosts } = await machines();
    const project = own || !projectId ? null : await bb.sdk.projects.get({ projectId });
    // "No project" has no folders; BB gives each of its threads a personal workspace on any machine.
    const personal = project?.kind === "personal";
    return {
      machines: await Promise.all(hosts.filter((host) => !own || host.id === primaryHostId).map(async (host) => {
        const connected = host.status === "connected";
        const setUp = own || personal || !!project?.sources.some((row) => row.hostId === host.id);
        return {
          id: host.id,
          name: machineName(host, primaryHostId),
          local: host.id === primaryHostId,
          connected,
          lastSeenAt: host.lastSeenAt,
          setUp,
          worktree: !own && !personal && setUp && connected && await worktreeAvailable(projectId, host.id).catch(() => false),
          providers: connected ? await installedProviders(host.id).catch(() => []) : [],
        };
      })),
    };
  }

  /** The machine an environment runs on, when it names or implies one. */
  async function environmentHost(projectId: string, environment: NonNullable<SpawnOptions["environment"]>, primaryHostId: string) {
    switch (environment.type) {
      case "reuse": return (await bb.sdk.environments.get({ environmentId: environment.environmentId })).hostId;
      case "host": return environment.hostId;
      case "provider": return environment.machine?.type === "existing" ? environment.machine.hostId : undefined;
      case "project-default": return source((await bb.sdk.projects.get({ projectId })).sources, primaryHostId)?.hostId;
    }
  }

  /** World agents stay on this computer, and nothing starts on a machine BB can't reach. */
  async function checkMachine(projectId: string, own: boolean, environment: NonNullable<SpawnOptions["environment"]>) {
    const { primaryHostId, hosts } = await machines();
    const hostId = await environmentHost(projectId, environment, primaryHostId);
    if (!hostId) return;
    if (own && hostId !== primaryHostId)
      throw new ApiError("world_agent_remote", "World agents run on this computer. Choose a project to use another machine.");
    const host = hosts.find((row) => row.id === hostId);
    if (!host) throw new ApiError("machine_missing", "That machine was removed from BB.");
    if (host.status !== "connected")
      throw new ApiError("machine_disconnected", `${machineName(host, primaryHostId)} is disconnected. Reconnect it in BB, or choose another machine.`);
  }

  /** world: the world's metadata, when the caller has it; it then reflects this world's project once it is set up. */
  async function selection(live: Session, selection: Partial<SpawnOptions>, worktree?: boolean, machine?: string, world?: ObjectValue) {
    // Drafts arrive as JSON. Reject malformed native selectors before body.begin
    // records a start nonce; after spawn is dispatched its outcome may be unknown.
    if (selection.environment != null) {
      const environment = object(selection.environment, "environment");
      if (typeof environment.type !== "string" || !["reuse", "host", "project-default", "provider"].includes(environment.type))
        throw new ApiError("invalid_environment", "environment.type must be reuse, host, project-default, or provider. To reuse an environment, pass {type: 'reuse', environmentId: 'env_...'}.");
      if (environment.type === "reuse") string(environment.environmentId, "environment.environmentId");
      if (environment.type === "provider") string(environment.environmentProviderId, "environment.environmentProviderId");
    }
    world ??= await metadata(live);
    const own =
      !selection.projectId ||
      selection.projectId === "world" ||
      selection.projectId === world.worldProjectId;
    const projectId = own ? await ensureWorldProject(live, world) : selection.projectId!;
    // The game now maps this world to it, as a fresh read would show.
    if (own) world.worldProjectId = projectId;
    let environment = selection.environment ?? { type: "project-default" as const };
    if (machine && environment.type !== "project-default")
      throw new ApiError("invalid_environment", "Choose either an environment or a machine.");
    const { primaryHostId } = await machines();
    if (own && machine && machine !== primaryHostId)
      throw new ApiError("world_agent_remote", "World agents run on this computer. Choose a project to use another machine.");
    // The world's folder isn't a Git repository, so a world agent asked to work in a worktree gets a folder of its own
    // instead. It asks for the worktree until its conversation starts, when ownFolder makes the folder.
    if (own && (worktree || environment.type === "host" && environment.workspace.type === "managed-worktree")) {
      // checkMachine refuses another machine, as for any world agent.
      const hostId = environment.type === "host" ? environment.hostId : primaryHostId;
      environment = { type: "host", hostId, workspace: { type: "managed-worktree", baseBranch: { kind: "default" } } };
      await checkMachine(projectId, own, environment);
      return { ...selection, projectId, environment };
    }
    const project = await bb.sdk.projects.get({ projectId });
    if (project.kind === "personal" && environment.type === "project-default") {
      if (worktree) throw new ApiError("worktree_unavailable", "Choose a project to work in a worktree.");
      environment = { type: "host", hostId: machine || primaryHostId, workspace: { type: "personal" } };
      await checkMachine(projectId, own, environment);
      return { ...selection, projectId, environment };
    }
    const sources = project.sources;
    const folder = source(sources, primaryHostId, machine);
    if (machine && !folder) throw new ApiError("machine_not_set_up", "This project isn't set up on that machine. Add its folder in BB's project settings.");
    if (worktree !== undefined || machine) {
      if (worktree && (!folder || !(await worktreeAvailable(projectId, folder.hostId))))
        throw new ApiError("worktree_unavailable", "This project cannot create a worktree");
      if (folder)
        environment = {
          type: "provider",
          environmentProviderId: worktree ? "git-worktree" : "project-checkout",
          ...(worktree ? { machine: { type: "existing" as const, hostId: folder.hostId } } : {}),
          inputs: worktree ? { branch: { kind: "default" } } : {},
        };
    }
    if (own && environment.type === "project-default")
      environment = { type: "provider", environmentProviderId: "project-checkout", inputs: {} };
    if (
      environment.type === "provider" &&
      environment.environmentProviderId === "project-checkout" &&
      !environment.machine
    ) {
      if (!folder) throw new ApiError("project_folder_missing", "This project has no folder");
      const [existing] = await bb.sdk.environments.list({
        projectId,
        environmentProviderId: "project-checkout",
        hostId: folder.hostId,
        path: folder.path,
        limit: 1,
      });
      environment = existing
        ? { type: "reuse", environmentId: existing.id }
        : { ...environment, machine: { type: "existing", hostId: folder.hostId } };
    }
    await checkMachine(projectId, own, environment);
    return { ...selection, projectId, environment };
  }

  /** A world agent that asked for a folder of its own starts in it. The game makes one per agent, so a retry reuses it. */
  async function ownFolder(live: Session, agentId: string, selected: Partial<SpawnOptions>) {
    const environment = selected.environment;
    if (selected.projectId !== worlds.worldProjects.get(live.worldId) || environment?.type !== "host" || environment.workspace.type !== "managed-worktree")
      return selected;
    const folder = object(await worlds.callback(live, "world.ownFolder", { agentId }));
    return { ...selected, environment: { ...environment, workspace: { type: "unmanaged" as const, path: string(folder.path, "folder path") } } };
  }

  async function list(live: Session) {
    // Every world gets its project as soon as it connects. If that fails, "This world" stays as a placeholder
    // whose first spawn tries again.
    let projects = await bb.sdk.projects.list({ includePersonal: true });
    const ownId = await ensureWorldProject(live, undefined, projects).catch((error) => {
      bb.log.warn(`Could not set up this world's project: ${describe(error)}`);
      return "";
    });
    // A world project made just now isn't listed yet.
    if (ownId && !projects.some((project) => project.id === ownId)) projects = await bb.sdk.projects.list({ includePersonal: true });
    const own = projects.find((project) => project.id === ownId);
    const rows = [
      { ...(own ?? { id: "world", sources: [] }), name: "This world", kind: "world" },
      ...projects.filter(
        (project) =>
          project !== own &&
          project.kind !== "personal" &&
          // Other worlds' projects own a world workspace beside this one.
          !project.sources.some((source) => worldWorkspace(source.path)),
      ),
      ...projects
        .filter((project) => project.kind === "personal")
        .map((project) => ({ ...project, name: "No project" })),
    ];
    const [saved, { primaryHostId }, hosts, extras] = await Promise.all([
      Promise.all(rows.map((project) => bb.storage.kv.get<string>(`project-color:${project.id}`))),
      bb.sdk.system.config(),
      bb.sdk.hosts.list().then((all) => new Map(all.map((host) => [host.id, host.name]))),
      // Each folder's extra folders. One BB couldn't list is left out, so saving the project leaves them as they are.
      Promise.all(rows.map((project) => Promise.all(project.sources.map((source) =>
        extraFoldersOf(project.id, source.id).catch(() => undefined))))),
    ]);
    const colors = new Map<string, string>();
    for (const [index, project] of rows.entries()) {
      const stored = saved[index];
      if (project.kind === "world") colors.set(project.id, "white");
      else if (project.kind === "personal") colors.set(project.id, "light_gray");
      else if (stored && DYES.includes(stored)) colors.set(project.id, stored);
    }
    for (const project of rows) {
      if (colors.has(project.id)) continue;
      const dye = unused(new Set(colors.values()));
      await bb.storage.kv.set(`project-color:${project.id}`, dye);
      colors.set(project.id, dye);
    }
    return rows.map((project, index) => ({
      id: project.id,
      url: project.id === "world" || project.kind === "personal" ? "" : new URL(`/settings/projects/${project.id}`, bb.server.loopbackBaseUrl).href,
      name: project.name,
      kind: project.kind,
      color: colors.get(project.id)!,
      folders: project.sources.map((source, row) => ({
        id: source.id,
        path: source.path,
        primary: source.isDefault,
        // Only this computer's folder can be chosen here; other machines' checkouts are BB's to change.
        local: source.hostId === primaryHostId,
        machine: hosts.get(source.hostId) ?? "Other computer",
        hostId: source.hostId,
        extra: extras[index]![row],
      })),
      folder: (project.sources.find((row) => row.isDefault) ?? project.sources[0])?.path ?? "",
    }));
  }

  bb.onDispose(() => creating.clear());
  return { selection, ownFolder, list, metadata, creationOptions, machineList, providerClis, installedProviders, providerStates, hostOf, propose, create, moveExtraFolders, discover, importRepos, configure };
}
export type MinecraftProjects = ReturnType<typeof minecraftProjects>;
