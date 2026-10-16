import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { z } from "zod";
import type { MinecraftWorlds } from "./minecraft.js";
import { ApiError, describe, object, string, type Session, type SpawnOptions } from "./protocol.js";

/** BB project/workspace choices for a world. The save owns only its project ID and folder. */
// Minecraft dye names. "No project" is always white and the world's own project black.
const DYES = ["red", "orange", "yellow", "lime", "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink"];

export function minecraftProjects(bb: BbPluginApi, worlds: MinecraftWorlds) {
  const creating = new Map<string, Promise<string>>();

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
    const id = projectId === "minecraft" ? await ensureWorldProject(live) : projectId;
    const project = name === undefined
      ? await bb.sdk.projects.get({ projectId: id })
      : await bb.sdk.projects.update({ projectId: id, name: string(name, "name") });
    if (selectedColor !== undefined) await bb.storage.kv.set(`project-color:${id}`, selectedColor);
    if (folders !== undefined) await moveFolders(id, project.sources, folders);
    return project;
  }

  // BB keeps one folder per computer for each project. A row without an id is this computer's first folder.
  async function moveFolders(projectId: string, sources: { id: string; path: string }[], value: unknown) {
    if (!Array.isArray(value)) throw new ApiError("invalid_request", "folders must be a list");
    for (const row of value) {
      const folder = object(row, "folder");
      const path = string(folder.path, "folder path").trim();
      if (folder.id === undefined) {
        const { primaryHostId } = await bb.sdk.system.config();
        if (!primaryHostId) throw new ApiError("host_unavailable", "BB local host daemon is unavailable");
        await bb.sdk.projects.sources.add({ projectId, type: "local_path", hostId: primaryHostId, path });
        continue;
      }
      const id = string(folder.id, "folder id");
      const source = sources.find((source) => source.id === id);
      if (!source) throw new ApiError("folder_missing", "That folder was removed in BB");
      if (source.path !== path) await bb.sdk.projects.sources.update({ projectId, sourceId: id, type: "local_path", path });
    }
  }

  async function create(name: string, folder: string, value: unknown) {
    const selectedColor = color(value);
    const { primaryHostId } = await bb.sdk.system.config();
    if (!primaryHostId) throw new ApiError("host_unavailable", "BB local host daemon is unavailable");
    const project = await bb.sdk.projects.create({ name, source: { type: "local_path", hostId: primaryHostId, path: folder } });
    if (selectedColor !== undefined) await bb.storage.kv.set(`project-color:${project.id}`, selectedColor);
    return project;
  }

  async function metadata(live: Session) {
    const world = object(await worlds.callback(live, "world_metadata", {}));
    if (typeof world.worldProjectId === "string" && world.worldProjectId)
      worlds.worldProjects.set(live.worldId, world.worldProjectId);
    return world;
  }

  async function ensureWorldProject(live: Session): Promise<string> {
    const world = await metadata(live);
    if (world.worldProjectId) return string(world.worldProjectId, "world project");
    const previous = creating.get(live.worldId);
    if (previous) return previous;
    const work = (async () => {
      const folder = object(await worlds.callback(live, "world.workspace", {}));
      const path = string(folder.path, "workspace path");
      const { primaryHostId } = await bb.sdk.system.config();
      if (!primaryHostId)
        throw new ApiError("host_unavailable", "BB local host daemon is unavailable");
      // A project created before a lost mapping response can be found by its owned folder.
      const existing = (await bb.sdk.projects.list()).find((project) =>
        project.id === world.legacyWorldProjectId ||
        project.sources.some((source) => source.path === path && source.hostId === primaryHostId),
      );
      let project = existing;
      if (!project) {
        project = await bb.sdk.projects.create({
          name: `Too Many Agents: ${world.name}`,
          source: { type: "local_path", hostId: primaryHostId, path },
        });
        await hideInSidebar(project.id);
      }
      await worlds.callback(live, "world.project", { projectId: project.id });
      worlds.worldProjects.set(live.worldId, project.id);
      return project.id;
    })();
    creating.set(live.worldId, work);
    // Keep a failed creation until plugin reload; never silently repeat a project mutation.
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

  async function creationOptions(live: Session, projectId: string) {
    const world = await metadata(live);
    if (!projectId || projectId === "minecraft" || projectId === world.worldProjectId)
      return { worktreeAvailable: false };
    const project = await bb.sdk.projects.get({ projectId });
    const source = project.sources.find((row) => row.isDefault) ?? project.sources[0];
    if (!source) return { worktreeAvailable: false };
    const providers = await bb.sdk.environments.listProviders({ projectId, hostId: source.hostId });
    return {
      worktreeAvailable: providers.some((row) =>
        row.id === "git-worktree" && (!row.availability || row.availability.status === "available"),
      ),
    };
  }

  async function selection(live: Session, selection: Partial<SpawnOptions>, worktree?: boolean) {
    // Drafts arrive as JSON. Reject malformed native selectors before body.begin
    // records a start nonce; after spawn is dispatched its outcome may be unknown.
    if (selection.environment != null) {
      const environment = object(selection.environment, "environment");
      if (typeof environment.type !== "string" || !["reuse", "host", "project-default", "provider"].includes(environment.type))
        throw new ApiError("invalid_environment", "environment.type must be reuse, host, project-default, or provider. To reuse an environment, pass {type: 'reuse', environmentId: 'env_...'}.");
      if (environment.type === "reuse") string(environment.environmentId, "environment.environmentId");
      if (environment.type === "provider") string(environment.environmentProviderId, "environment.environmentProviderId");
    }
    const world = await metadata(live);
    const own =
      !selection.projectId ||
      selection.projectId === "minecraft" ||
      selection.projectId === world.worldProjectId;
    const projectId = own ? await ensureWorldProject(live) : selection.projectId!;
    let environment = selection.environment ?? { type: "project-default" as const };
    if (worktree !== undefined) {
      const project = await bb.sdk.projects.get({ projectId });
      const source = project.sources.find((row) => row.isDefault) ?? project.sources[0];
      if (worktree && (!source || !(await creationOptions(live, projectId)).worktreeAvailable))
        throw new ApiError("worktree_unavailable", "This project cannot create a worktree");
      if (source)
        environment = {
          type: "provider",
          environmentProviderId: worktree ? "git-worktree" : "project-checkout",
          ...(worktree ? { machine: { type: "existing" as const, hostId: source.hostId } } : {}),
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
      const project = await bb.sdk.projects.get({ projectId });
      const source = project.sources.find((row) => row.isDefault) ?? project.sources[0];
      if (!source) throw new ApiError("project_folder_missing", "This project has no folder");
      const [existing] = await bb.sdk.environments.list({
        projectId,
        environmentProviderId: "project-checkout",
        hostId: source.hostId,
        path: source.path,
      });
      environment = existing
        ? { type: "reuse", environmentId: existing.id }
        : { ...environment, machine: { type: "existing", hostId: source.hostId } };
    }
    return { ...selection, projectId, environment };
  }

  async function list(live: Session) {
    const world = await metadata(live);
    const projects = await bb.sdk.projects.list({ includePersonal: true });
    const folder = object(await worlds.callback(live, "world.workspace", {}));
    const path = string(folder.path, "workspace path");
    const own = projects.find((project) => project.id === world.worldProjectId)
      ?? projects.find((project) => project.id === world.legacyWorldProjectId)
      ?? projects.find((project) => project.sources.some((source) => source.path === path));
    if (own) {
      if (world.worldProjectId !== own.id) await worlds.callback(live, "world.project", { projectId: own.id });
      worlds.worldProjects.set(live.worldId, own.id);
      const source = own.sources.find((row) => row.isDefault);
      if (source && source.path !== path)
        await bb.sdk.projects.sources.update({
          projectId: own.id,
          sourceId: source.id,
          type: "local_path",
          path,
        });
    }
    const rows = [
      { ...(own ?? { id: "minecraft", sources: [] }), name: "This world", kind: "world" },
      ...projects.filter(
        (project) =>
          project !== own &&
          project.kind !== "personal" &&
          // World projects own this save-relative folder, even after a rename or move.
          !project.sources.some((source) =>
            /[\\/]too-many-agents[\\/]workspace[\\/]?$/.test(source.path),
          ),
      ),
      ...projects
        .filter((project) => project.kind === "personal")
        .map((project) => ({ ...project, name: "No project" })),
    ];
    const colors = new Map<string, string>();
    for (const project of rows) {
      const stored = await bb.storage.kv.get<string>(`project-color:${project.id}`);
      if (project.kind === "world") colors.set(project.id, "black");
      else if (project.kind === "personal") colors.set(project.id, "white");
      else if (stored && DYES.includes(stored)) colors.set(project.id, stored);
    }
    for (const project of rows) {
      if (colors.has(project.id)) continue;
      const dye = unused(new Set(colors.values()));
      await bb.storage.kv.set(`project-color:${project.id}`, dye);
      colors.set(project.id, dye);
    }
    const { primaryHostId } = await bb.sdk.system.config();
    const hosts = new Map((await bb.sdk.hosts.list()).map((host) => [host.id, host.name]));
    return rows.map((project) => ({
      id: project.id,
      url: project.id === "minecraft" ? "" : new URL(`/settings/projects/${project.id}`, bb.server.loopbackBaseUrl).href,
      name: project.name,
      kind: project.kind,
      color: colors.get(project.id)!,
      folders: project.sources.map((source) => ({
        id: source.id,
        path: source.path,
        primary: source.isDefault,
        // Only this computer's folder can be chosen here; other machines' checkouts are BB's to change.
        local: source.hostId === primaryHostId,
        machine: hosts.get(source.hostId) ?? "Other computer",
      })),
      folder: (project.sources.find((row) => row.isDefault) ?? project.sources[0])?.path ?? "",
    }));
  }

  bb.onDispose(() => creating.clear());
  return { selection, list, metadata, creationOptions, create, configure };
}
export type MinecraftProjects = ReturnType<typeof minecraftProjects>;
