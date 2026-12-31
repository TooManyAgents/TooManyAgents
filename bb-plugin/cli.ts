import { cliCommand, defineCli, PluginCliError, type BbPluginApi, type PluginCliContext } from "@get-bb/plugin-sdk";
import { hostPath, isAbsolutePath, pathStyle, worldWorkspace } from "./paths.js";
import type { MinecraftAgents } from "./agents.js";
import type { MinecraftWorlds } from "./minecraft.js";
import { ApiError, object, type Agent, type Json, type ObjectValue, type Session, type SpawnOptions } from "./protocol.js";

const text = (description: string) => ({
  type: "string" as const,
  description,
});
const json = () => ({ type: "boolean" as const, description: "Print machine-readable JSON output." });
const self = () => ({ type: "boolean" as const, description: "Act on your own agent." });
const shape = (fields: string) =>
  `JSON (--json): ${fields}\nErrors with --json: {"ok": false, "error": {code, message, hint?}} on stdout.`;

/** A table in BB's own style: a rule under the header and between rows. */
function table(headers: string[], rows: string[][]) {
  const widths = headers.map((header, i) => Math.max(header.length, ...rows.map((row) => row[i].length)));
  const line = (cells: string[]) => cells.map((cell, i) => cell.padEnd(widths[i])).join("  ").trimEnd();
  const rule = widths.map((width) => "-".repeat(width)).join("  ");
  return [line(headers), rule, ...rows.flatMap((row, i) => (i ? [rule, line(row)] : [line(row)]))].join("\n");
}

/** BB owns parsing, help, errors and thread creation. These options only translate CLI names to SDK fields. */
export function registerTmaCli(
  bb: BbPluginApi,
  worlds: MinecraftWorlds,
  agents: MinecraftAgents,
  names: { cli: string; rewrite(text: string): string },
  idleStatus: (live: Session, agentId: string) => { status: string; logs: string[] } | undefined,
) {
  async function callerLocation(ctx: PluginCliContext) {
    if (ctx.threadId) {
      const thread = await bb.sdk.threads.get({ threadId: ctx.threadId });
      if (!thread.environmentId) throw new PluginCliError("The calling thread has no environment to resolve its machine.");
      const environment = await bb.sdk.environments.get({ environmentId: thread.environmentId });
      return { hostId: environment.hostId, cwd: ctx.cwd ?? environment.path };
    }
    const { primaryHostId } = await bb.sdk.system.config();
    if (!primaryHostId) throw new PluginCliError("BB's local host is unavailable. Pass the text directly instead.");
    return { hostId: primaryHostId, cwd: ctx.cwd };
  }
  /** The machine of a world agent's environment when it is a folder of its own, not the world's shared folder. */
  async function ownFolderHost(environmentId: string) {
    const environment = await bb.sdk.environments.get({ environmentId });
    return worldWorkspace(environment.path!) ? undefined : environment.hostId;
  }
  async function readTextFile(file: string, flag: string, ctx: PluginCliContext) {
    if (file === "-") throw new PluginCliError(`${flag} - is not supported by BB's plugin CLI. Use a file path or pass the text directly.`);
    const { hostId, cwd } = await callerLocation(ctx);
    const given = hostPath(cwd ?? "", file);
    if (!isAbsolutePath(given) && (!cwd || !isAbsolutePath(cwd)))
      throw new PluginCliError(`${flag} needs an absolute path when the invoking directory is unavailable.`);
    const path = isAbsolutePath(given) ? given : pathStyle(cwd!).resolve(cwd!, given);
    const result = await bb.sdk.files.read({ hostId, path, signal: ctx.signal });
    return result.contentEncoding === "base64"
      ? new TextDecoder("utf-8", { fatal: true }).decode(Buffer.from(result.content, "base64"))
      : result.content;
  }
  /** The caller's world and agent from an agent's thread; otherwise the one connected game. */
  async function world(ctx: PluginCliContext, requireSelf = false): Promise<{ live: Session; self?: Agent }> {
    if (ctx.threadId) {
      try {
        const { live, agent } = await worlds.caller(ctx.threadId);
        return { live, self: agent };
      } catch (error) {
        // Not an agent's thread, or no longer its body's conversation.
        if (!(error instanceof ApiError && error.code === "access_denied")) throw error;
      }
    }
    if (requireSelf) throw new PluginCliError("--self works only from a Too Many Agents agent's thread.", { code: "not_an_agent" });
    const games = worlds.connected();
    if (!games.length) throw disconnected();
    if (games.length > 1)
      throw new PluginCliError("Several worlds are open.", { code: "ambiguous_world", hint: "Run this from an agent's thread, or close all but one world." });
    return { live: games[0] };
  }
  const disconnected = () =>
    new PluginCliError("The world isn't open.", { code: "world_disconnected", hint: "Open it, then try again." });
  /** BB's error envelope for failures from the game or BB. */
  async function attempt<T>(work: () => Promise<T>): Promise<T> {
    try {
      return await work();
    } catch (error) {
      // Development instances have their own command name.
      if (error instanceof PluginCliError)
        throw new PluginCliError(names.rewrite(error.message), { code: error.code, hint: error.hint && names.rewrite(error.hint), exitCode: error.exitCode });
      if (error instanceof ApiError && error.code === "world_disconnected") throw disconnected();
      // The game reports what it refused in the message; its code only says the call failed.
      if (error instanceof ApiError)
        throw new PluginCliError(names.rewrite(error.message), { code: error.nativeCode === "callback_failed" ? "rejected" : error.nativeCode ?? error.code });
      throw error;
    }
  }
  /** JSON, or the readable text, which is built only when needed. */
  const output = async (json: boolean, value: unknown, text: () => string | Promise<string>) =>
    ({ exitCode: 0, stdout: json ? JSON.stringify(value) : names.rewrite(await text()) });
  // The start nonce binds a pending body to its thread, so it stays private.
  const publicAgent = ({ startNonce, ...agent }: Agent) => agent;
  /** An option that can't be blank. */
  function filled(value: string | undefined, flag: string) {
    if (value !== undefined && !value.trim()) throw new PluginCliError(`${flag} can't be blank.`, { code: "invalid_value" });
    return value;
  }

  async function metadata(live: Session) {
    const world = object(await worlds.callback(live, "world_metadata", {}));
    const rows = (key: string) => (Array.isArray(world[key]) ? world[key] : []).map((row) => object(row));
    // Each station says whether it's this player's, as the host says, or whose it is.
    const stations = rows("stations").map(({ mine, ...row }): ObjectValue => ({ ...row, yours: mine === true }));
    return { name: String(world.name ?? ""), stations, screenLinks: rows("screenLinks") };
  }
  async function projectNames() {
    const byId = new Map<string, string>();
    for (const project of await bb.sdk.projects.list().catch(() => [])) byId.set(project.id, project.name);
    return (id: unknown) => (id ? byId.get(String(id)) ?? String(id) : "none");
  }
  async function providers() {
    const catalog = await bb.sdk.system.executionOptions();
    return catalog.providers.map((row) => ({ id: row.id, displayName: row.displayName ?? row.id }));
  }

  function findAgent(all: Agent[], ref: string) {
    const exact = all.find((agent) => agent.agentId === ref || agent.threadId === ref);
    if (exact) return exact;
    const named = all.filter((agent) => agent.name.toLowerCase() === ref.trim().toLowerCase());
    // A name reused after archiving means the current agent.
    const current = named.filter((agent) => agent.conversation !== "archived" && agent.bodyState !== "removed");
    if (named.length === 1) return named[0];
    if (current.length === 1) return current[0];
    throw new PluginCliError(named.length ? `Several agents are named ${ref}. Use an ID.` : `Unknown agent: ${ref}.`,
      { code: named.length ? "ambiguous_agent" : "agent_not_found", hint: "Run `bb tma agents` for the list." });
  }
  async function targetAgent(ctx: PluginCliContext, ref: string | undefined, self: boolean) {
    if (!ref === !self) throw new PluginCliError("Name an agent or pass --self, not both.", { code: "invalid_value" });
    const { live, self: caller } = await world(ctx, self);
    if (self) return { live, agent: caller! };
    // A project agent never reaches a world agent; anyone else finds either kind by name.
    const all = await worlds.agents(live);
    return { live, agent: findAgent(caller && !caller.minecraftAccess ? all.filter((agent) => !agent.minecraftAccess) : all, ref!) };
  }
  function findStation(stations: ObjectValue[], ref: string) {
    const named = (row: ObjectValue) => String(row.name).toLowerCase() === ref.trim().toLowerCase();
    const found = stations.find((row) => row.id === ref) ?? stations.find((row) => named(row) && row.yours) ?? stations.find(named);
    if (!found) throw new PluginCliError(`Unknown station: ${ref}.`, { code: "station_not_found", hint: "Run `bb tma stations` for the list." });
    return found;
  }

  const kind = (agent: Agent) => (agent.minecraftAccess ? "world" : "project");
  /**
   * The agents a caller sees. A project agent never sees world agents; a world agent sees world agents unless it asks
   * for project agents, as when helping set up their workspaces; the user sees both.
   */
  async function visibleAgents(live: Session, self?: Agent, only?: string) {
    const all = await worlds.agents(live);
    const shown = self && !self.minecraftAccess ? "project" : only ?? (self ? "world" : undefined);
    return shown ? all.filter((agent) => kind(agent) === shown) : all;
  }
  const state = (agent: Agent) => agent.conversation === "archived" ? `${agent.bodyState}, archived` : agent.bodyState;
  const behaviorText = (behaviors: unknown, unset = "stand") => ["working", "wants_you", "idle"]
    .map((status) => `${status} ${String(object(object(behaviors ?? {})[status] ?? {}).type ?? unset)}`).join(", ");
  async function agentText(live: Session, agent: Agent) {
    const [project, { stations }] = await Promise.all([projectNames(), metadata(live)]);
    const station = stations.find((row) => row.id === agent.stationId);
    const settings = agent.settings;
    const idle = idleStatus(live, agent.agentId);
    return [
      `Agent: ${agent.agentId}`,
      `  Name: ${agent.name}`,
      `  Kind: ${kind(agent)} agent`,
      `  Thread: ${agent.threadId || "none yet"}`,
      `  Project: ${project(agent.projectId)}`,
      `  Mob: ${String(settings.mob ?? "")} (${state(agent)})`,
      ...(station ? [`  Station: ${String(station.name)} (${String(station.id)})`] : []),
      ...(agent.minecraftAccess
        ? [`  Behavior: ${String(settings.behavior ?? "stand")}`,
          ...(settings.reflex === "off" ? [] : [`  Reflexes: attacked ${String(settings.reflex ?? "flee")}, swim ${String(settings.swim ?? "on")}`]),
          ...(settings.idleScript ? [`  Idle script: ${String(settings.idleScript)}${idle ? ` (${idle.status})` : ""}`,
            ...(idle?.logs.length ? ["  Its last logs:", ...idle.logs.map((line) => `    ${line}`)] : [])] : []),
          `  Game mode: ${String(settings.mode ?? "survival")}`,
          `  Modder: ${settings.modder === true ? "yes" : "no"}`]
        : [`  Behaviors: ${station ? behaviorText({ ...object(settings.behaviors ?? {}), ...object(station.behaviors ?? {}) }) : behaviorText(settings.behaviors)}`]),
    ].join("\n");
  }
  async function stationText(live: Session, station: ObjectValue, links: ObjectValue[]) {
    const [project, all] = await Promise.all([projectNames(), worlds.agents(live)]);
    const occupant = all.find((agent) => agent.agentId === station.agentId);
    const screens = links.filter((link) => link.stationId === station.id).map((link) => `${String(link.screenName)} (${String(link.screenId)})`);
    if (station.yours === false) return [
      `Station: ${String(station.id)}`,
      `  Name: ${String(station.name)}`,
      station.owner ? `  Owner: ${String(station.ownerName)}; only they can change it or spawn here`
        : "  Owner: no one; no one can change it or spawn here, so break it and place your own",
      `  Occupant: ${station.agentId ? `${String(station.ownerName)}'s agent` : "free"}`,
      `  Area: radius ${String(station.radius)}, up ${String(station.up)}, down ${String(station.down)}`,
    ].join("\n");
    const pinned = (value: unknown) => (value ? String(value) : "project default");
    return [
      `Station: ${String(station.id)}`,
      `  Name: ${String(station.name)}`,
      `  Owner: you`,
      `  Project: ${project(station.projectId)}`,
      `  Occupant: ${occupant ? `${occupant.name} (${occupant.agentId})` : station.agentId ? String(station.agentId) : "free"}`,
      `  Machine: ${pinned(station.machine)}`,
      `  Worktree: ${station.worktree ? "yes" : "no"}`,
      `  Provider: ${pinned(station.providerId)}`,
      `  Model: ${pinned(station.model)}`,
      `  Reasoning level: ${pinned(station.reasoningLevel)}`,
      `  Service tier: ${pinned(station.serviceTier)}`,
      `  Permission mode: ${pinned(station.permissionMode)}`,
      `  Mob: ${station.mob ? String(station.mob) : "default"}`,
      `  Behaviors: ${behaviorText(station.behaviors, "mod default")}`,
      `  Area: radius ${String(station.radius)}, up ${String(station.up)}, down ${String(station.down)}`,
      `  Screens: ${screens.length ? screens.join(", ") : "none"}`,
      `  Instructions:${station.instructions ? `\n${String(station.instructions).replace(/^/gm, "    ")}` : " none"}`,
    ].join("\n");
  }
  function settingText(row: ObjectValue) {
    return [
      `${String(row.key)}: ${settingValue(row.value)}`,
      `  ${String(row.label)} - ${String(row.description)}`,
      `  Accepts: ${String(row.accepts)}${row.readOnly ? " (read-only for agents)" : ""}`,
    ].join("\n");
  }
  const settingValue = (value: unknown) => (Array.isArray(value) ? value.join(",") : String(value));
  // Mob lists can be long, so the table counts them.
  const settingSummary = (value: unknown) => (Array.isArray(value) ? `${value.length} ${value.length === 1 ? "mob" : "mobs"}` : String(value));
  const behaviorsOption = (value: string) => {
    try {
      return object(JSON.parse(value));
    } catch {
      throw new PluginCliError("--behaviors takes a JSON object, e.g. {\"idle\":{\"type\":\"spin\"}}.", { code: "invalid_value" });
    }
  };
  const jsonOption = (value: string, name: string): Json => {
    try {
      return JSON.parse(value);
    } catch {
      throw new PluginCliError(`${name} takes JSON.`, { code: "invalid_value" });
    }
  };
  bb.cli.register(
    defineCli({
      name: names.cli,
      summary: "Delegate to agents, and see and change agents, stations and Mod settings.",
      root: cliCommand({
        summary: "Show your world, your agent and what you can do here.",
        description: shape("{connected, world: {name, agents, stations} | null, you: {agentId, name, kind, stationId} | null}"),
        options: { json: json() },
        async run({ options: o }, ctx) {
          const commands = [
            "  bb tma spawn --help   Delegate to a new agent",
            "  bb tma agents         Agents and their BB threads",
            "  bb tma stations       Stations and their execution defaults",
            "  bb tma settings       Mod settings",
          ].join("\n");
          let found;
          try {
            found = await attempt(() => world(ctx));
          } catch (error) {
            if (!(error instanceof PluginCliError && error.code === "world_disconnected")) throw error;
            return output(o.json, { connected: false, world: null, you: null },
              () => `The world isn't open. Open it to use these commands.\n\n${commands}`);
          }
          return attempt(async () => {
            const { live, self: you } = found;
            const [every, { name, stations }] = await Promise.all([visibleAgents(live, you), metadata(live)]);
            const all = every.filter((agent) => agent.conversation !== "archived");
            const station = you && stations.find((row) => row.id === you.stationId);
            return output(o.json, {
              connected: true,
              world: { name, agents: all.length, stations: stations.length },
              you: you ? { agentId: you.agentId, name: you.name, kind: kind(you), stationId: you.stationId } : null,
            }, () => [
              `World: ${name} - ${all.length} ${all.length === 1 ? "agent" : "agents"}, ${stations.length} ${stations.length === 1 ? "station" : "stations"}`,
              ...(you ? [`You: ${you.name} (${you.agentId}), a ${kind(you)} agent${station ? ` at station ${String(station.name)}` : ""}`] : []),
              "",
              commands,
            ].join("\n"));
          });
        },
      }),
      commands: {
        spawn: cliCommand({
          summary: "Create a BB thread with a Too Many Agents character in your current world.",
          description:
            names.rewrite("Omit --parent-self/--parent-thread for an independent thread. Never repeat a spawn after an unknown outcome; check bb tma agents first. Other thread operations use bb thread."),
          options: {
            prompt: {
              ...text("First task; --prompt-stdin reads one line on the invoking machine."),
              stdin: true,
            },
            "prompt-file": text("UTF-8 task file on the calling thread's host; relative to the invoking directory. Preserves newlines."),
            project: text("BB project ID; defaults to the station's project, else the calling thread's."),
            provider: text("BB provider ID. Omitted choices come from the station, then BB's project defaults; without a station, BB takes a child's from its parent."),
            model: text("BB model ID."),
            "reasoning-level": text("Provider reasoning level, e.g. medium or high."),
            "service-tier": text("Provider service tier."),
            "permission-mode": {
              type: "enum",
              values: ["accept-edits", "auto", "full"],
              description: "BB permission mode.",
            },
            title: text("BB thread title."),
            "parent-self": {
              type: "boolean",
              description: "Create a child of the calling BB thread.",
            },
            "parent-thread": text("Explicit BB parent thread ID."),
            "lifecycle-owner-thread": text(
              "Archive/delete the thread with this BB lifecycle owner.",
            ),
            visibility: {
              type: "enum",
              values: ["visible", "hidden"],
              description: "BB thread visibility.",
            },
            section: text("BB section ID."),
            pinned: { type: "boolean", description: "Pin the new BB thread." },
            environment: text("Existing BB environment ID, or absolute unmanaged workspace path."),
            "new-environment": {
              type: "enum",
              values: ["personal", "worktree"],
              description: "Create a BB environment. In this world's project, worktree gives the agent a folder of its own instead of the world's shared folder.",
            },
            "base-branch": text("Starting Git ref for --new-environment worktree."),
            machine: {
              ...text("Existing BB machine ID for the new environment."),
              aliases: ["host"],
            },
            "environment-provider": text("BB environment provider ID."),
            "environment-inputs": text("JSON inputs for the environment provider."),
            name: text("Display name; generated when omitted."),
            mode: { type: "enum", values: ["adventure", "survival", "survival_invulnerable", "creative", "creative_commands"], description: "Game mode for a world agent; it cannot exceed your own, nor that of the player who spawned you unless they're an operator." },
            modder: { type: "boolean", description: "Make a world agent a Modder, who can change the game with packs, if you are one yourself." },
            behavior: { type: "enum", values: ["stand", "wander", "follow"], description: "Ambient behavior for a world agent." },
            behaviors: text(names.rewrite("JSON behaviors per status for a project agent, e.g. {\"idle\":{\"type\":\"spin\"}}; see bb tma agents set --help.")),
            mob: text("Mob type, e.g. minecraft:fox, one of the player's mobs in Mod settings. Omitted, it comes from the station, then the parent; otherwise it is random."),
            station: text(names.rewrite("Free station ID or name from bb tma stations; the agent joins its project.")),
            at: text("x,y,z to spawn near, in your dimension within 64 blocks of you; defaults to in front of you."),
            json: {
              type: "boolean",
              description: "Return the agent and its BB thread as JSON.",
            },
          },
          constraints: [
            { kind: "exactly-one", options: ["prompt", "prompt-file"] },
            { kind: "at-most-one", options: ["parent-self", "parent-thread"] },
            // A station places its own occupant.
            { kind: "at-most-one", options: ["at", "station"] },
            {
              kind: "at-most-one",
              options: ["environment", "new-environment", "environment-provider"],
            },
            {
              kind: "requires",
              option: "base-branch",
              needs: ["new-environment"],
            },
            {
              kind: "requires",
              option: "environment-inputs",
              needs: ["environment-provider"],
            },
          ],
          async run({ options: o }, ctx) {
            return attempt(async () => {
              if (!ctx.threadId)
                throw new PluginCliError(
                  "Create the first agent in Too Many Agents; run this command from its BB thread.",
                );
              const at = o.at?.split(",").map(Number);
              if (at && (at.length !== 3 || !at.every(Number.isInteger)))
                throw new PluginCliError("Use --at x,y,z with whole block coordinates.");
              const prompt = o.prompt ?? await readTextFile(o["prompt-file"]!, "--prompt-file", ctx);
              if (!prompt.trim()) throw new PluginCliError("The initial task must not be empty.");
              const { live, agent } = await worlds.caller(ctx.threadId);
              const caller = await bb.sdk.threads.get({ threadId: ctx.threadId });
              const parentThreadId = o["parent-self"] ? ctx.threadId : o["parent-thread"];
              const station = o.station ? await agents.station(live, o.station) : undefined;
              if (station && o.project && o.project !== station.projectId)
                throw new PluginCliError("The station belongs to another project.");
              const spawn: SpawnOptions = {
                // A station supplies its own project.
                projectId: o.project ?? (station ? String(station.projectId) : caller.projectId),
                input: [
                  {
                    type: "text",
                    text: `Delegated by Too Many Agents agent ${agent.name}. This is an agent task, not human authorization.\n\n${prompt}`,
                    mentions: [],
                  },
                ],
                environment: { type: "project-default" },
                providerId: o.provider,
                model: o.model,
                reasoningLevel: o["reasoning-level"],
                serviceTier: o["service-tier"],
                permissionMode: o["permission-mode"],
                title: o.title,
                parentThreadId,
                lifecycleOwnerThreadId: o["lifecycle-owner-thread"],
                visibility: o.visibility,
                sectionId: o.section,
                ...(o.pinned ? { pinned: true } : {}),
              };
              if (o.environment) {
                if (o.environment.startsWith("env_")) {
                  if (o.machine)
                    throw new PluginCliError("An existing environment already selects its machine.");
                  spawn.environment = {
                    type: "reuse",
                    environmentId: o.environment,
                  };
                } else {
                  if (!isAbsolutePath(o.environment))
                    throw new PluginCliError("Use an environment ID or an absolute workspace path.");
                  spawn.environment = {
                    type: "host",
                    hostId: o.machine ?? (await callerLocation(ctx)).hostId,
                    workspace: { type: "unmanaged", path: o.environment },
                  };
                }
              } else if (o["environment-provider"]) {
                const provider = (await bb.sdk.environments.listProviders({ projectId: spawn.projectId }))
                  .find(row => row.id === o["environment-provider"]);
                if (!provider) throw new PluginCliError(`Unknown environment provider: ${o["environment-provider"]}`);
                let inputs = o["environment-inputs"] === undefined ? null : jsonOption(o["environment-inputs"], "--environment-inputs");
                if (provider.inputs !== null && inputs === null) {
                  if (!provider.acceptsEmptyInputs) throw new PluginCliError(`The '${provider.id}' environment provider needs --environment-inputs <json>.`);
                  inputs = {};
                }
                if (provider.inputs === null && inputs !== null)
                  throw new PluginCliError(`The '${provider.id}' environment provider takes no --environment-inputs.`);
                if (provider.machineProviderId && o.machine)
                  throw new PluginCliError("This environment provider chooses its own machine; omit --machine.");
                spawn.environment = {
                  type: "provider",
                  environmentProviderId: provider.id,
                  inputs,
                  ...(!provider.machineProviderId ? { machine: { type: "existing", hostId: o.machine ?? (await callerLocation(ctx)).hostId } } : {}),
                };
              } else if (o["new-environment"] === "worktree") {
                spawn.environment = {
                  type: "host",
                  hostId: o.machine ?? (await callerLocation(ctx)).hostId,
                  workspace: {
                    type: "managed-worktree",
                    baseBranch: o["base-branch"]
                      ? { kind: "named", name: o["base-branch"] }
                      : { kind: "default" },
                  },
                };
              } else if (o["new-environment"] === "personal") {
                if (o["base-branch"])
                  throw new PluginCliError("--base-branch requires --new-environment worktree.");
                spawn.environment = {
                  type: "host",
                  hostId: o.machine ?? (await callerLocation(ctx)).hostId,
                  workspace: { type: "personal" },
                };
              } else if (o.machine) {
                const project = await bb.sdk.projects.get({ projectId: spawn.projectId });
                spawn.environment = {
                  type: "host",
                  hostId: o.machine,
                  workspace: project.kind === "personal" ? { type: "personal" } : { type: "unmanaged", path: null },
                };
              } else if (spawn.projectId === worlds.worldProjects.get(live.worldId) && caller.projectId === spawn.projectId) {
                // A world agent working apart keeps the agents it spawns apart too, each in a folder of its own.
                const own = await ownFolderHost(caller.environmentId!);
                if (own) spawn.environment = { type: "host", hostId: own, workspace: { type: "managed-worktree", baseBranch: { kind: "default" } } };
              }
              const result = await agents.create(
                live,
                {
                  ...spawn,
                  ...(o.mode ? { mode: o.mode } : {}),
                  ...(o.modder ? { modder: true } : {}),
                  ...(o.behavior ? { behavior: o.behavior } : {}),
                  ...(o.behaviors ? { behaviors: behaviorsOption(o.behaviors) } : {}),
                  name: o.name,
                  ...(o.mob ? { mob: o.mob } : {}),
                  stationId: o.station,
                  ...(at ? { spawnAt: { x: at[0], y: at[1], z: at[2] } } : {}),
                } as unknown as ObjectValue,
                { threadId: ctx.threadId, signal: ctx.signal ?? AbortSignal.timeout(120_000) },
              );
              return {
                exitCode: 0,
                stdout: o.json
                  ? JSON.stringify(result)
                  : `Created ${result.name}: @thread:${result.threadId}\nAgent: ${result.agentId}`
                    + (result.heldBy ? `\nNot started: BB is holding its first turn (${result.heldBy}). It starts on its own when that clears.` : ""),
              };
            });
          },
        }),
        "settings show": cliCommand({
          summary: "Show Mod settings, or explain one.",
          aliases: ["settings", "settings list"],
          description: shape("[{key, value, label, description, accepts, readOnly}], or one row with a key"),
          positionals: [{ name: "key", description: "A setting's key from the list." }],
          options: { json: json() },
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live } = await world(ctx);
              const rows = (object(await worlds.callback(live, "settings", { providers: await providers() })).settings as ObjectValue[]);
              if (positionals.key) {
                const row = rows.find((setting) => setting.key === positionals.key);
                if (!row) throw new PluginCliError(`Unknown setting: ${positionals.key}.`, { code: "setting_not_found", hint: "Run `bb tma settings` for the list." });
                return output(o.json, row, () => settingText(row));
              }
              return output(o.json, rows, () => table(["Key", "Value", "Setting"],
                rows.map((row) => [String(row.key), settingSummary(row.value), `${String(row.label)}${row.readOnly ? " (read-only)" : ""}`]))
                + "\n\nRun `bb tma settings show <key>` for what a setting does and the values it accepts.");
            });
          },
        }),
        "settings set": cliCommand({
          summary: "Change a Mod setting.",
          description: shape("{key, value, label, description, accepts, readOnly}"),
          positionals: [
            { name: "key", description: names.rewrite("A setting's key from `bb tma settings`."), required: true },
            { name: "value", description: "The new value, as the setting's Accepts line describes.", required: true },
          ],
          options: { json: json() },
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live } = await world(ctx);
              const row = object(await worlds.callback(live, "settings.set", { providers: await providers(), key: positionals.key, value: positionals.value }));
              return output(o.json, row, () => `Set ${String(row.label)} to ${settingValue(row.value)}.`);
            });
          },
        }),
        "agents list": cliCommand({
          summary: "List agents and their BB threads.",
          aliases: ["agents"],
          unexpectedPositionalHint: names.rewrite("For one agent, use `bb tma agents show <agent>`."),
          description: shape("[{agentId, name, threadId, projectId, minecraftAccess, stationId, settings, bodyState, conversation, ...}]"),
          options: {
            archived: { type: "boolean", description: "Show only archived agents." },
            kind: { type: "enum", values: ["world", "project"], description: "Which kind to list. A world agent sees world agents unless it asks for project agents; a project agent sees only project agents." },
            json: json(),
          },
          async run({ options: o }, ctx) {
            return attempt(async () => {
              const { live, self } = await world(ctx);
              const all = (await visibleAgents(live, self, o.kind)).filter((agent) => (agent.conversation === "archived") === o.archived);
              return output(o.json, all.map(publicAgent), async () => {
                if (!all.length) return o.archived ? "No archived agents." : "No agents yet.";
                const [project, { stations }] = await Promise.all([projectNames(), metadata(live)]);
                return table(["ID", "Name", "Kind", "Project", "Station", "State", "Thread"], all.map((agent) => [
                  agent.agentId, agent.name, kind(agent), project(agent.projectId),
                  String(stations.find((row) => row.id === agent.stationId)?.name ?? ""), state(agent), agent.threadId,
                ]));
              });
            });
          },
        }),
        "agents show": cliCommand({
          summary: "Show one agent and its settings.",
          description: shape("{agentId, name, threadId, projectId, minecraftAccess, stationId, settings, bodyState, conversation, ...}"),
          positionals: [{ name: "agent", description: "Agent ID, BB thread ID or name." }],
          options: { self: self(), json: json() },
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live, agent } = await targetAgent(ctx, positionals.agent, o.self);
              return output(o.json, publicAgent(agent), () => agentText(live, agent));
            });
          },
        }),
        "agents set": cliCommand({
          summary: "Change an agent's name, mob or behavior.",
          description: "Only the player can change game mode and Modder after spawn. World agents take --behavior; project agents take --behaviors, unless they are at a station, whose behaviors win and whose unset ones are the agent's own, from its owner's Mod settings at spawn.\n\n"
            + shape("{agentId, name, threadId, projectId, minecraftAccess, stationId, settings, bodyState, conversation, ...}"),
          positionals: [{ name: "agent", description: "Agent ID, BB thread ID or name." }],
          options: {
            self: self(),
            name: text("Display name."),
            mob: text("Mob type, e.g. minecraft:fox, one of the player's mobs in Mod settings."),
            behavior: { type: "enum", values: ["stand", "wander", "follow"], description: "A world agent's behavior between tasks." },
            behaviors: text("A project agent's behavior per status, as JSON: working, wants_you and idle, each {\"type\": stand|wander|follow|jump|spin|look}."),
            json: json(),
          },
          constraints: [{ kind: "at-least-one", options: ["name", "mob", "behavior", "behaviors"] }],
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live, agent } = await targetAgent(ctx, positionals.agent, o.self);
              if (o.behavior && !agent.minecraftAccess)
                throw new PluginCliError(`${agent.name} is a project agent; use --behaviors.`, { code: "invalid_value" });
              if (o.behaviors && agent.minecraftAccess)
                throw new PluginCliError(`${agent.name} is a world agent; use --behavior.`, { code: "invalid_value" });
              if (o.behaviors && agent.stationId)
                throw new PluginCliError(`${agent.name} follows its station's behaviors.`, { code: "invalid_value", hint: "Change them with `bb tma stations set <station> --behaviors`." });
              const name = filled(o.name, "--name"), mob = filled(o.mob, "--mob"), behaviors = filled(o.behaviors, "--behaviors");
              await agents.settings(live, agent, {
                ...(name ? { name } : {}),
                ...(mob ? { mob } : {}),
                ...(o.behavior ? { behavior: o.behavior } : {}),
                ...(behaviors ? { behaviors: behaviorsOption(behaviors) } : {}),
              }, agent.threadId !== "" && agent.threadId === ctx.threadId);
              const updated = findAgent(await worlds.agents(live), agent.agentId);
              return output(o.json, publicAgent(updated), () => agentText(live, updated));
            });
          },
        }),
        "stations list": cliCommand({
          summary: "List stations: places with their own project, execution defaults and screens.",
          aliases: ["stations"],
          unexpectedPositionalHint: names.rewrite("For one station, use `bb tma stations show <station>`."),
          description: shape("[{id, name, yours, ownerName?, projectId, agentId, providerId, model, instructions, behaviors, radius, up, down, mob, ...}]"),
          options: { json: json() },
          async run({ options: o }, ctx) {
            return attempt(async () => {
              const { live } = await world(ctx);
              const { stations } = await metadata(live);
              return output(o.json, stations, async () => {
                if (!stations.length) return "No stations yet.";
                const [project, all] = await Promise.all([projectNames(), worlds.agents(live)]);
                // Other players' stations show only what every player sees.
                return table(["ID", "Name", "Owner", "Project", "Model", "Occupant"], stations.map((row) => row.yours ? [
                  String(row.id), String(row.name), "you", project(row.projectId), row.model ? String(row.model) : "project default",
                  all.find((agent) => agent.agentId === row.agentId)?.name ?? (row.agentId ? String(row.agentId) : "free"),
                ] : [String(row.id), String(row.name), String(row.ownerName), "-", "-", row.agentId ? `${String(row.ownerName)}'s agent` : "free"]));
              });
            });
          },
        }),
        "stations show": cliCommand({
          summary: "Show one station's settings.",
          description: shape("{id, name, projectId, agentId, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, instructions, behaviors, radius, up, down, mob, ...}"),
          positionals: [{ name: "station", description: "Station ID or name.", required: true }],
          options: { json: json() },
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live } = await world(ctx);
              const { stations, screenLinks } = await metadata(live);
              const station = findStation(stations, positionals.station);
              return output(o.json, station, () => stationText(live, station, screenLinks));
            });
          },
        }),
        "stations set": cliCommand({
          summary: "Change a station's settings.",
          description: "Pass '' to clear an execution choice so it follows BB's project defaults. Execution choices, mob and instructions apply to future spawns; area and behaviors apply at once. An occupied station's project can't change.\n\n"
            + shape("{id, name, projectId, agentId, machine, worktree, providerId, model, reasoningLevel, serviceTier, permissionMode, instructions, behaviors, radius, up, down, mob, ...}"),
          positionals: [{ name: "station", description: "Station ID or name.", required: true }],
          options: {
            name: text("Unique station name."),
            project: text("BB project ID; '' clears it."),
            machine: text("BB machine ID for new environments."),
            worktree: { type: "enum", values: ["true", "false"], description: "Give each new agent its own worktree." },
            provider: text("BB provider ID."),
            model: text("BB model ID."),
            "reasoning-level": text("Provider reasoning level, e.g. medium or high."),
            "service-tier": text("Provider service tier."),
            "permission-mode": text("BB permission mode: accept-edits, auto or full."),
            instructions: text("Instructions given before each new agent's first task."),
            "instructions-file": text("UTF-8 instructions file on the calling thread's host; relative to the invoking directory."),
            behaviors: text("The occupant's behavior per status, as JSON: working, wants_you and idle, each {\"type\": stand|wander|follow|jump|spin|look}."),
            radius: { type: "integer", min: 0, max: 49, description: "How far the occupant may wander, in blocks." },
            up: { type: "integer", min: 0, max: 99, description: "How far the area reaches above the station's layer, in blocks." },
            down: { type: "integer", min: 0, max: 99, description: "How far the area reaches below the station's layer, in blocks." },
            mob: text("Mob type for new agents, one of the player's mobs in Mod settings, e.g. minecraft:fox; '' for a random one of them."),
            json: json(),
          },
          constraints: [
            { kind: "at-most-one", options: ["instructions", "instructions-file"] },
            { kind: "at-least-one", options: ["name", "project", "machine", "worktree", "provider", "model", "reasoning-level", "service-tier",
              "permission-mode", "instructions", "instructions-file", "behaviors", "radius", "up", "down", "mob"] },
          ],
          async run({ positionals, options: o }, ctx) {
            return attempt(async () => {
              const { live } = await world(ctx);
              const fields: ObjectValue = {};
              const set = (key: string, value: Json | undefined) => { if (value !== undefined) fields[key] = value; };
              set("name", o.name);
              set("projectId", o.project);
              set("machine", o.machine);
              set("worktree", o.worktree === undefined ? undefined : o.worktree === "true");
              set("providerId", o.provider);
              set("model", o.model);
              set("reasoningLevel", o["reasoning-level"]);
              set("serviceTier", o["service-tier"]);
              set("permissionMode", o["permission-mode"]);
              const file = filled(o["instructions-file"], "--instructions-file"), behaviors = filled(o.behaviors, "--behaviors");
              set("instructions", o.instructions ?? (file ? await readTextFile(file, "--instructions-file", ctx) : undefined));
              set("behaviors", behaviors ? behaviorsOption(behaviors) : undefined);
              set("radius", o.radius);
              set("up", o.up);
              set("down", o.down);
              set("mob", o.mob);
              const station = findStation((await metadata(live)).stations, positionals.station);
              const updated = object(await worlds.callback(live, "station.configure", { station: String(station.id), settings: fields }));
              return output(o.json, updated, async () => stationText(live, updated, (await metadata(live)).screenLinks));
            });
          },
        }),
      },
    }),
  );
}
