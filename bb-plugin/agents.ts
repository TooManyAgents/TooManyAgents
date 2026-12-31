import type { BbPluginApi } from "@get-bb/plugin-sdk";
import type { MinecraftWorlds } from "./minecraft.js";
import { heldBy, type MinecraftThreads } from "./threads.js";
import type { MinecraftProjects, ProviderState } from "./projects.js";
import { changes } from "./notices.js";
import {
  ApiError,
  describe,
  notFound,
  object,
  type Agent,
  type Args,
  type Json,
  type ObjectValue,
  type Session,
  type Sdk,
  type SpawnOptions,
  working,
} from "./protocol.js";

// The UI sends character choices alongside BB choices; keep that translation out of Java.
const characterFields = new Set(["name", "mob", "mode", "behavior", "reflex", "swim", "behaviors", "idleScript", "keepGoing", "modder"]);

/** BB's permission modes, least access first. */
const PERMISSION_MODES = ["accept-edits", "auto", "full"] as const;

/** The most access these modes allow without going past the one wanted, if any. */
function atMost(wanted: string, modes: readonly string[]) {
  return PERMISSION_MODES.slice(0, PERMISSION_MODES.indexOf(wanted as (typeof PERMISSION_MODES)[number]) + 1).reverse().find((mode) => modes.includes(mode));
}

const executionFields = ["providerId", "model", "reasoningLevel", "serviceTier", "permissionMode"] as const;
function split(request: ObjectValue) {
  const settings: ObjectValue = {},
    draft: ObjectValue = {};
  for (const [key, value] of Object.entries(request)) {
    if (value == null || (value === "" && key !== "idleScript") || key === "initialTask" || key === "color") continue;
    (characterFields.has(key) ? settings : draft)[key] = value;
  }
  return { settings, draft };
}
const inputText = (text: string, mentions: Json[] = []) => ({ type: "text" as const, text, mentions });
// What the game tells an agent; the player doesn't see it.
const gameText = (texts: string[]) => ({ ...inputText(texts.join("\n\n")), visibility: "agent-only" as const });
// What the game tells an agent that its player sees too: the in-game chat shows it as the game's, by its tags.
const gameMessage = (texts: string[]) => inputText(`<game>${texts.join("\n\n")}</game>`);
/** Whether part of a message is such a note from the game, and not the player's words. */
export const fromGame = (part: { type: string; text?: string }) =>
  part.type === "text" && !!part.text?.startsWith("<game>") && part.text.endsWith("</game>");

/** Why a provider can't run on a machine, and the one thing to do about it, short enough for a toast. */
async function notReady(bb: BbPluginApi, state: ProviderState | undefined, providerId: string, host: { id: string; name: string; local: boolean }) {
  const name = state?.displayName ?? providerId;
  if (state?.status === "unauthenticated" || state?.status === "expired") {
    const why = state.status === "expired" ? `${name}'s sign-in on ${host.name} expired.` : `${name} isn't signed in on ${host.name}.`;
    // BB's local command signs in with a browser; the other works over a remote terminal. Some providers name theirs only in their hint.
    const login = (host.local && state.localLoginCommand) || state.loginCommand
      || (await bb.sdk.system.executionOptions({ hostId: host.id })).providers.find((row) => row.id === providerId)?.strings?.signInHint?.match(/`([^`]+)`/)?.[1];
    return login ? `${why} Run '${login}' ${host.local ? "in a terminal" : "there"}.` : `${why} Sign in to it there.`;
  }
  if (state?.status === "not_installed")
    return `${name} isn't installed on ${host.name}.${state.canInstall ? " Install it from BB's settings." : ""}`;
  if (state?.status === "unsupported_version")
    return `${name} is too old on ${host.name}.${state.canUpdate ? " Update it from BB's settings." : ""}`;
  return state?.statusMessage ?? `${name} isn't set up on ${host.name}. Choose another provider.`;
}

/** One orchestration path for the Minecraft UI and the embodied-agent CLI. */
export function minecraftAgents(
  bb: BbPluginApi,
  worlds: MinecraftWorlds,
  threads: MinecraftThreads,
  projects: MinecraftProjects,
) {
  const starting = new Set<string>();

  /**
   * An agent's own options, such as Antigravity's Mode, as the player last picked them for each provider. BB's app
   * remembers them per browser; here a pick carries over to every new agent of that provider, under a station's pins
   * and a draft's own picks. A start drops each one its model doesn't offer.
   */
  type AgentOptions = Record<string, string | boolean>;
  const optionsKey = (providerId: string) => `agent-options:${providerId}`;
  async function rememberedOptions(providerId: string) {
    return await bb.storage.kv.get<AgentOptions>(optionsKey(providerId)) ?? {};
  }
  async function rememberOptions(providerId: string, chosen: AgentOptions) {
    await bb.storage.kv.set(optionsKey(providerId), { ...await rememberedOptions(providerId), ...chosen });
  }

  /** Changes a started agent's own options; its agent takes them at its next turn. */
  async function setOptions(agent: Agent, chosen: AgentOptions) {
    if (!agent.threadId) throw new ApiError("agent_not_started", "This agent hasn't started yet.");
    await bb.sdk.threads.update({ threadId: agent.threadId, sessionOptions: chosen });
    await rememberOptions((await bb.sdk.threads.get({ threadId: agent.threadId })).providerId, chosen);
  }

  async function get(live: Session, agentId: string) {
    const agent = (await worlds.agents(live)).find((row) => row.agentId === agentId);
    if (!agent) throw new ApiError("agent_missing", "This agent is unavailable");
    return agent;
  }

  /**
   * BB's own defaults for a project: the choices BB remembers there, else the default provider's default model. Without a
   * project, just the latter. The permission mode is the project's as is; whoever uses it fits it to their provider.
   */
  async function projectDefaults(projectId?: string): Promise<ObjectValue> {
    const saved = projectId ? await bb.sdk.projects.defaultExecutionOptions({ projectId }) : undefined;
    const configured = saved?.providerId || (await bb.sdk.system.config()).generalSettings.defaultProviderId;
    const catalog = await bb.sdk.system.executionOptions(configured ? { providerId: configured } : {});
    const providerId = configured || catalog.providers.find((row) => row.available)?.id;
    if (!providerId) throw new ApiError("provider_unavailable", "No BB provider is available.");
    const model = [...catalog.models, ...catalog.selectedOnlyModels].find((row) => row.model === saved?.model)
      ?? catalog.models.find((row) => row.isDefault);
    return {
      providerId,
      ...(saved?.model || model ? { model: saved?.model || model!.model } : {}),
      ...(saved?.reasoningLevel || model ? { reasoningLevel: saved?.reasoningLevel || model!.defaultReasoningEffort } : {}),
      serviceTier: saved?.serviceTier || "default",
      permissionMode: saved?.permissionMode || "auto",
    };
  }

  /**
   * Catch invalid pinned or explicit models before a station is claimed. BB remains authoritative at start.
   * askedMode: the caller chose the permission mode. Otherwise one the provider lacks gives way to the closest with less access.
   */
  async function validateExecution(choices: Partial<SpawnOptions>, hostId: string, askedMode: boolean) {
    if (!choices.providerId) return;
    const catalog = await bb.sdk.system.executionOptions({
      providerId: choices.providerId,
      ...(choices.environment?.type === "reuse" ? { environmentId: choices.environment.environmentId } : { hostId }),
    });
    const provider = catalog.providers.find((row) => row.id === choices.providerId);
    if (!provider?.available || catalog.modelLoadError)
      throw new ApiError("provider_unavailable", catalog.modelLoadError?.detail ?? "The selected provider is unavailable.");
    const models = [...catalog.models, ...catalog.selectedOnlyModels];
    const model = choices.model ? models.find((row) => row.model === choices.model) : models.find((row) => row.isDefault);
    if (!model) throw new ApiError("invalid_model", `Unknown model ${choices.model ?? "(default)"} for ${choices.providerId}.`);
    choices.model = model.model;
    choices.reasoningLevel ??= model.defaultReasoningEffort;
    choices.serviceTier ||= "default";
    choices.permissionMode ??= "auto";
    if (model.supportedReasoningEfforts.length && !model.supportedReasoningEfforts.some((row) => row.reasoningEffort === choices.reasoningLevel))
      throw new ApiError("invalid_reasoning_level", `The model does not support ${choices.reasoningLevel} reasoning.`);
    const tiers = model.supportedServiceTiers ?? provider.serviceTiers ?? [];
    if (choices.serviceTier && choices.serviceTier !== "default" && !tiers.some((row) => row.id === choices.serviceTier))
      throw new ApiError("invalid_service_tier", "The model does not support this service tier.");
    const modes = provider.capabilities.permissionModes;
    if (choices.permissionMode && !modes.includes(choices.permissionMode)) {
      const lower = askedMode ? undefined : atMost(choices.permissionMode, modes);
      if (!lower) throw new ApiError("invalid_permission_mode", "The provider does not support this permission mode.");
      choices.permissionMode = lower as SpawnOptions["permissionMode"];
    }
    return model;
  }

  /** The picks a model takes. BB refuses a value it doesn't offer, or a change to one it fixes. */
  function offered(model: Awaited<ReturnType<typeof validateExecution>>, chosen: AgentOptions) {
    const result: AgentOptions = {};
    for (const option of model?.sessionOptions ?? []) {
      const value = chosen[option.id];
      if (option.type === "boolean" ? typeof value === "boolean" && !(option.fixed && value !== option.value) : option.values.some((row) => row.id === value))
        result[option.id] = value;
    }
    return result;
  }

  /** known: the world's metadata, when the caller has just read it. */
  async function station(live: Session, idOrName: string, known?: ObjectValue) {
    const world = known ?? await projects.metadata(live);
    const rows = (Array.isArray(world.stations) ? world.stations : []).map((row) => object(row));
    const named = (row: ObjectValue) => typeof row.name === "string" && row.name.toLowerCase() === idOrName.trim().toLowerCase();
    // Other players' stations may share a name with this player's own.
    const found = rows.find((row) => row.id === idOrName) ?? rows.find((row) => named(row) && row.mine === true) ?? rows.find(named);
    if (!found) throw new ApiError("station_missing", `No station is named ${idOrName}.`);
    // One placed by a command has no owner.
    if (found.mine !== true)
      throw new ApiError("station_not_yours", found.owner ? `Station ${found.name} is another player's; you can only spawn at stations of the player who spawned you.`
        : `Station ${found.name} has no owner, so no agent can spawn at it. Ask your player to break it and place it again.`);
    if (!found.projectId)
      throw new ApiError("station_without_project", `Station ${found.name} has no project yet.`);
    return found;
  }

  /** world: the world's metadata, when the caller has just read it. */
  async function start(live: Session, agent: Agent, message: ObjectValue, world?: ObjectValue) {
    if (starting.has(agent.agentId))
      throw new ApiError("already_starting", "This agent's conversation is already starting");
    starting.add(agent.agentId);
    try {
      const { mode: _mode, ...request } = message;
      const instructions = await bb.storage.kv.get<string>(`instructions:${agent.agentId}`);
      // Its instructions, which say who it is, are built from what the game last reported: this agent and the world's player.
      worlds.agentRecords.set(agent.agentId, agent);
      world ??= agent.minecraftAccess ? await projects.metadata(live).catch(() => undefined) : undefined;
      if (instructions && Array.isArray(request.input)) request.input = [gameText([instructions]), ...request.input];
      const selection = await projects.ownFolder(live, agent.agentId, await projects.selection(live, {
        ...agent.draft,
        ...request,
      } as Partial<SpawnOptions>, undefined, undefined, world));
      const model = await validateExecution(selection, (await projects.hostOf(selection.projectId!, selection.environment!)).id, !!request.permissionMode);
      // A pick the model doesn't take leaves the one remembered for it.
      if (selection.providerId)
        selection.sessionOptions = { ...offered(model, await rememberedOptions(selection.providerId)), ...offered(model, selection.sessionOptions as AgentOptions ?? {}) };
      const thread = await threads.start(live, agent.agentId, selection as SpawnOptions);
      await bb.storage.kv.delete(`instructions:${agent.agentId}`);
      return thread;
    } finally {
      starting.delete(agent.agentId);
    }
  }

  /**
   * A stationed agent takes the station's project, mob, instructions and pinned BB choices; BB's project
   * defaults fill the rest. BB resolves other children's blank choices from their parent; independent spawns use
   * project defaults. Explicit choices win.
   */
  async function create(
    live: Session,
    request: ObjectValue,
    caller?: { threadId: string; signal: AbortSignal },
  ) {
    // spawnAt is where a summoning bow's cast landed; newAgentId is the id the player's draft chose, which its ghost's look follows.
    const { worktree, machine, stationId, spawnAt, newAgentId, ...choicesRequest } = request;
    // Read once for the whole spawn.
    const world = await projects.metadata(live);
    const atStation = typeof stationId === "string" && stationId ? await station(live, stationId, world) : undefined;
    if (atStation) {
      if (choicesRequest.projectId && choicesRequest.projectId !== atStation.projectId)
        throw new ApiError("station_project", `Station ${atStation.name} belongs to another project.`);
      choicesRequest.projectId = atStation.projectId;
    }
    // A station's machine applies unless the spawn names its own environment.
    const pinned = typeof atStation?.machine === "string" && atStation.machine && !choicesRequest.environment ? atStation.machine : undefined;
    if (pinned && machine && machine !== pinned)
      throw new ApiError("station_machine", `Station ${atStation!.name} runs its agents on another machine.`);
    const { settings, draft } = split(choicesRequest);
    const selected = await projects.selection(
      live,
      draft as Partial<SpawnOptions>,
      // A station's checkout or worktree is the draft's default.
      typeof worktree === "boolean" ? worktree : typeof atStation?.worktree === "boolean" && !choicesRequest.environment ? atStation.worktree : undefined,
      typeof machine === "string" && machine ? machine : pinned,
      world,
    );
    const { input, prompt, ...choices } = selected as SpawnOptions & ObjectValue;
    // BB resolves a loose child's blank choices from its parent, as for any child thread.
    const inherits = !atStation && !!choices.parentThreadId;
    // Only a provider set up on the agent's machine can run it. A chosen one must be; a station's or default gives way.
    const host = await projects.hostOf(selected.projectId, selected.environment!);
    let states = await projects.providerStates(host.id);
    const ready = (providerId: string) => states.some((row) => row.providerId === providerId && row.status === "ready");
    // That answer may be minutes old, and a provider it lacks may have been signed in since: a no is asked again, once.
    let asked = false;
    const isReady = async (providerId: string) => {
      if (!ready(providerId) && !asked) {
        asked = true;
        states = await projects.providerStates(host.id, true);
      }
      return ready(providerId);
    };
    const stationReady = !atStation?.providerId || await isReady(atStation.providerId as string);
    for (const key of executionFields)
      if (!choices[key] && atStation?.[key] && (stationReady || choices.providerId === atStation.providerId)) choices[key] = atStation[key] as never;
    // A station's pinned agent options, under the draft's own picks, for the provider they were pinned for.
    if (atStation?.sessionOptions && (!choices.providerId || choices.providerId === atStation.providerId))
      choices.sessionOptions = { ...atStation.sessionOptions as AgentOptions, ...choices.sessionOptions };
    const askedMode = !!choices.permissionMode;
    if (choices.providerId && !(await isReady(choices.providerId)))
      throw new ApiError("provider_not_set_up", await notReady(bb, states.find((row) => row.providerId === choices.providerId), choices.providerId, host));
    if (!inherits) {
      const defaults = await projectDefaults(selected.projectId);
      if (!choices.providerId && !(await isReady(defaults.providerId as string))) {
        const first = states.find((row) => row.status === "ready");
        if (!first) throw new ApiError("provider_not_set_up", `No provider is set up on ${host.name}.`);
        choices.providerId = first.providerId;
      }
      // A different provider must choose its own model/effort/tier rather than inherit another provider's values,
      // and another model its own effort and tier.
      const sameProvider = !choices.providerId || choices.providerId === defaults.providerId;
      for (const key of executionFields) {
        const inherited = key === "permissionMode" || key === "providerId" ? true
          : key === "model" ? sameProvider : sameProvider && (!choices.model || choices.model === defaults.model);
        if (!choices[key] && defaults[key] && inherited) choices[key] = defaults[key] as never;
      }
    }
    // Validate a child's explicit choices without filling its blanks.
    await validateExecution((inherits ? { ...choices } : choices) as Partial<SpawnOptions>, host.id, askedMode);
    const args = {
      settings,
      projectId: selected.projectId,
      ...(atStation ? { stationId: atStation.id as string } : {}),
      ...(spawnAt && !atStation ? { spawnAt } : {}),
      ...(newAgentId && !caller ? { newAgentId } : {}),
      draft: choices as ObjectValue,
    };
    const agent = (
      caller
        ? await worlds.toolCallback(live, caller, "body.create", {
            ...args,
            agentId: (await worlds.caller(caller.threadId)).agent.agentId,
          })
        : await worlds.callback(live, "body.create", args)
    ) as Agent;
    if (typeof atStation?.instructions === "string" && atStation.instructions)
      await bb.storage.kv.set(`instructions:${agent.agentId}`, atStation.instructions);
    caller?.signal.throwIfAborted();
    const task = typeof request.initialTask === "string" ? request.initialTask : prompt;
    const first = input ?? (task ? [inputText(task)] : []);
    const thread = first.length ? await start(live, agent, { input: first }, world) : undefined;
    // A spawn BB can't start yet, most often at a concurrency limit, must not pass for one that's working.
    const held = thread ? heldBy(thread, await bb.sdk.threads.queuedMessages.list({ threadId: thread.id }).catch(() => [])) : "";
    return {
      agentId: agent.agentId,
      name: agent.name,
      body: agent.body,
      threadId: thread?.id ?? "",
      heldBy: held,
      thread,
    };
  }

  // Told of each message the game sends an agent, by its thread: a call waiting on a task returns to hear it.
  const messageListeners = new Set<(threadId: string) => void>();
  function onMessage(listener: (threadId: string) => void) { messageListeners.add(listener); }

  async function send(live: Session, agent: Agent, message: ObjectValue) {
    const input: ObjectValue[] = [
      inputText(
        String(message.text ?? ""),
        // Commands, skills and @ mentions, as ranges of the player's text.
        Array.isArray(message.mentions) ? message.mentions : [],
      ),
    ];
    if (Array.isArray(message.images))
      for (const path of message.images) input.push({ type: "localImage", path });
    // What comes with the player's words that they don't see, as that these were spoken.
    if (message.note) input.push(gameText([String(message.note)]));
    const modes = new Set(["auto", "queue-if-active", "steer-if-active", "start", "steer"]);
    const delivery = String(message.delivery ?? "");
    const send: ObjectValue = {
      input,
      mode: modes.has(delivery) ? delivery : delivery === "queue" ? "queue-if-active" : "auto",
    };
    for (const key of ["model", "reasoningLevel", "serviceTier", "permissionMode"])
      if (message[key]) send[key] = message[key];
    if (!agent.threadId) return start(live, agent, send);
    const threadId = agent.threadId;
    const sent = await inOrder(agent, () => withWaiting(agent, input, () => threads.withImages(agent.projectId, send, (prepared) =>
      bb.sdk.threads.send({ ...prepared, threadId } as Args<Sdk["threads"]["send"]>))));
    // A queued message isn't shown to the agent until its turn ends.
    if (send.mode !== "queue-if-active") for (const listener of messageListeners) listener(agent.threadId);
    return sent;
  }

  /**
   * Sends input to an agent's conversation, after what waited for its next message (quietNotice). What waited is
   * forgotten once sent, unless a newer one took its place meanwhile.
   */
  async function withWaiting<T>(agent: Agent, input: ObjectValue[], send: () => Promise<T>) {
    const key = `notice:${agent.threadId}`;
    const waiting = await bb.storage.kv.get<string>(key);
    if (waiting) input.unshift(gameText([waiting]));
    const sent = await send();
    if (waiting && (await bb.storage.kv.get<string>(key)) === waiting) await bb.storage.kv.delete(key);
    return sent;
  }

  // What is sent to each agent's conversation goes out one at a time, in the order given, whether or not anyone waits for it.
  const sending = new Map<string, Promise<unknown>>();

  function inOrder<T>(agent: Agent, send: () => Promise<T>): Promise<T> {
    const sent = (sending.get(agent.agentId) ?? Promise.resolve()).catch(() => undefined).then(send);
    sending.set(agent.agentId, sent);
    const forget = () => { if (sending.get(agent.agentId) === sent) sending.delete(agent.agentId); };
    sent.then(forget, forget);
    return sent;
  }

  /**
   * Tells an agent what happened to it in the game, as its own message: an idle agent starts a turn, and a working one
   * hears it in its running turn (steer-if-supported) or after it (queue-if-active). Its player sees it too, unless hidden.
   */
  function notice(agent: Agent, texts: string[], mode: "steer-if-supported" | "queue-if-active", hidden = false): Promise<void> {
    if (!agent.threadId || !texts.length) return Promise.resolve();
    return inOrder(agent, async () => {
      const input: ObjectValue[] = [hidden ? gameText(texts) : gameMessage(texts)];
      await withWaiting(agent, input, () => bb.sdk.threads.send({ threadId: agent.threadId, input, mode } as Args<Sdk["threads"]["send"]>));
    });
  }

  /**
   * News from the game, never worth a turn of its own: a working agent hears it now, or after its turn where its
   * provider can't take a message mid-turn without stopping it; an idle one with whatever next starts its turn from
   * the game, its player's message or a notice, after any news that waited before it. One whose turn is being stopped
   * (stopping) isn't told now either, since that would start the turn its player just stopped.
   */
  async function quietNotice(agent: Agent, texts: string[], stopping = false) {
    if (!agent.threadId || !texts.length) return;
    const status = (await bb.sdk.threads.get({ threadId: agent.threadId })).status;
    if (working(status) && !stopping) return notice(agent, texts, "steer-if-supported", true);
    const key = `notice:${agent.threadId}`;
    return inOrder(agent, async () => {
      const waiting = await bb.storage.kv.get<string>(key);
      let news = [...(waiting ? [waiting] : []), ...texts].join("\n\n");
      // An agent left idle for long keeps only the latest news: the store takes 256 KB, and old news is of no use to it.
      while (news.length > 20_000 && news.includes("\n\n")) news = news.slice(news.indexOf("\n\n") + 2);
      await bb.storage.kv.set(key, news);
    });
  }
  bb.events.on("thread.deleted", ({ thread }) => bb.storage.kv.delete(`notice:${thread.id}`));

  /** self: the agent changed itself, so it needs no notice. */
  async function settings(live: Session, agent: Agent, request: ObjectValue, self = false) {
    if (request.stationId != null) throw new ApiError("invalid_request", "stationId is not an agent setting.");
    const { settings, draft: patch } = split(request);
    if (agent.threadId && (patch.permissionMode || patch.serviceTier))
      throw new ApiError(
        "composer_setting",
        "Choose permissions and speed in the message composer; BB saves them when you send.",
      );
    if (Object.keys(settings).length) {
      await worlds.callback(live, "body.settings", { agentId: agent.agentId, settings });
      // Compared with what Java kept, which can differ from the request; a lost notice doesn't undo the change.
      // It reaches a working agent mid-turn: its body has already changed. The change is done without waiting for BB to deliver it.
      if (agent.minecraftAccess && !self)
        void quietNotice(agent, changes(agent.settings, (await get(live, agent.agentId)).settings, live.minecraft))
          .catch((error) => bb.log.warn(`Could not tell agent ${agent.agentId} about its changes: ${describe(error)}`));
    }
    if (Object.keys(patch).length) {
      if (agent.threadId)
        await bb.sdk.threads.update({ ...patch, threadId: agent.threadId } as Args<
          Sdk["threads"]["update"]
        >);
      else await worlds.callback(live, "body.draft", { agentId: agent.agentId, patch });
    }
  }

  async function archive(live: Session, agent: Agent, archived: boolean) {
    if (agent.threadId) {
      // Java keeps the binding and owns archive/restore of this disconnected body.
      // Only confirmed BB absence permits this; a foreign live conversation is refused upstream.
      if (await worlds.threadMissing(agent.threadId)) return { localArchive: true };
      await (archived
        ? bb.sdk.threads.archive({ threadId: agent.threadId })
        : bb.sdk.threads.unarchive({ threadId: agent.threadId }));
      await threads.sync(live, agent.agentId, agent.threadId);
    } else
      await worlds.callback(live, "body.sync", {
        agentId: agent.agentId,
        threadId: "",
        state: archived ? "suspended" : "present",
        running: false,
      });
  }

  // BB's events keep each conversation current, so the game's five-second sync rereads every one only on its sixth pass
  // and whenever the game attaches anew, to catch what the events missed. A conversation this BB doesn't have is
  // synced once per attachment: the world keeps its binding, since another BB may have it.
  const passes = new Map<string, { attachment: string; count: number; missing: Set<string> }>();

  async function sync(live: Session) {
    const rows = await projects.list(live);
    const attachment = `${live.worldSessionId}:${live.connectionId}`;
    const previous = passes.get(live.worldId);
    const pass = previous?.attachment === attachment
      ? { ...previous, count: previous.count + 1 }
      : { attachment, count: 0, missing: new Set<string>() };
    passes.set(live.worldId, pass);
    if (pass.count % 6) return { projects: rows };
    const bodies = (await worlds.agents(live)).filter((agent) => agent.threadId && !pass.missing.has(agent.threadId));
    await Promise.all(bodies.map(async (agent) => {
      try {
        const identity = await worlds.adopt(agent.threadId).catch((error) => {
          // Ownership below tells a missing conversation apart.
          if (!notFound(error)) bb.log.warn(`Could not move conversation ${agent.threadId}: ${describe(error)}`);
          return undefined;
        });
        const ownership = await worlds.ownership(live, agent, identity);
        if (ownership !== "foreign") await threads.sync(live, agent.agentId, agent.threadId);
        // Once the game has been told it's unavailable.
        if (ownership === "missing") pass.missing.add(agent.threadId);
      } catch (error) {
        // One unavailable conversation must not disconnect the entire world's healthy agents.
        bb.log.warn(`Could not sync conversation ${agent.threadId}: ${describe(error)}`);
      }
    }));
    return { projects: rows };
  }
  return { get, create, send, onMessage, notice, quietNotice, settings, archive, sync, projectDefaults, station, rememberedOptions, rememberOptions, setOptions };
}
export type MinecraftAgents = ReturnType<typeof minecraftAgents>;
