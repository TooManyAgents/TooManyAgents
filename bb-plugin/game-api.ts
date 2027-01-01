import type { BbPluginApi, PluginAgentToolContext, PluginAgentToolResult } from "@get-bb/plugin-sdk";
import { z } from "zod";
import { fromGame, type MinecraftAgents } from "./agents.js";
import type { MinecraftProjects } from "./projects.js";
import type { MinecraftWorlds } from "./minecraft.js";
import type { MinecraftThreads } from "./threads.js";
import { chatAssets } from "./chat-assets.js";
import { composerSuggestions } from "./composer.js";
import { environmentFolder } from "./screens.js";
import { remoteFiles } from "./remote-files.js";
import { terminalScreens } from "./terminals.js";
import { playsWith } from "./notices.js";
import { searchThreads } from "./search.js";
import { continued, type AgentSessions } from "./sessions/sessions.js";
import {
  ApiError,
  MINECRAFT_VERSIONS,
  PROTOCOL,
  MAX_BODY_BYTES,
  describe,
  loopbackUrl,
  object,
  optional,
  string,
  uuid,
  working,
  type Args,
  type Minecraft,
  type ObjectValue,
  type Sdk,
} from "./protocol.js";

type Listed = Awaited<ReturnType<Sdk["providers"]["models"]>>;

/**
 * A provider's models with every one's reasoning levels. BB learns some models' levels only when asked about that model,
 * as its own model picker does on choosing one; a model that doesn't answer in time keeps what BB listed. Only a caller
 * that asks with discover: true waits for this.
 */
async function discoverReasoning(bb: BbPluginApi, listed: Listed, data: ObjectValue): Promise<Listed> {
  const unknown = typeof data.providerId === "string" && data.providerId && data.discover === true
    ? listed.models.filter((row) => row.reasoningDiscovery === "unknown") : [];
  if (!unknown.length) return listed;
  const where = optional(data, "providerId", "hostId", "environmentId");
  const found = await Promise.all(unknown.map((row) => {
    let timer: Parameters<typeof clearTimeout>[0];
    return Promise.race([
      bb.sdk.system.executionOptions({ ...where, selectedModel: row.model } as Args<Sdk["system"]["executionOptions"]>)
        .then((options) => [...options.models, ...options.selectedOnlyModels].find((model) => model.model === row.model && model.reasoningDiscovery !== "unknown"))
        .catch(() => undefined),
      new Promise<undefined>((resolve) => { timer = setTimeout(resolve, 10_000); }),
    ]).finally(() => clearTimeout(timer));
  }));
  const known = new Map(found.flatMap((model) => (model ? [[model.model, model] as const] : [])));
  return { ...listed, models: listed.models.map((row) => known.get(row.model) ?? row) };
}

/**
 * How many turns the player asked for in this plugin's conversations finished, counting no further than `enough`.
 * A turn counts once for every ten minutes it worked, so one long build counts as much as several quick asks.
 * Time it spent waiting on the player, for an approval or an answer, isn't work.
 * The player's messages are the ones they can see, other than the game's notes, and other agents' name their sender.
 * Helpers an agent started work for their parent, so their threads don't count.
 */
async function finishedPlayerTurns(bb: BbPluginApi, enough: number): Promise<number> {
  let count = 0;
  for (const archived of [false, true]) {
    for (let offset = 0; ; offset += 100) {
      const rows = await bb.sdk.threads.list({ originPluginId: bb.pluginId, archived, limit: 100, offset });
      for (const thread of rows) {
        if (thread.parentThreadId) continue;
        // Whether the player asked for the turn under way, when it started, and how long it has waited on them.
        let asked = false, startedAt = 0, waited = 0;
        const waiting = new Map<string, number>();
        for (let after = 0; ;) {
          const events = await bb.sdk.threads.events.list({
            threadId: thread.id,
            afterSeq: String(after),
            types: ["client/turn/requested", "client/turn/rejected", "turn/started", "system/interaction/lifecycle", "turn/completed"],
            order: "asc",
            limit: "100",
          });
          for (const event of events) {
            // What a continued session was asked before it became an agent.
            if (event.createdAt < thread.createdAt) continue;
            if (event.type === "client/turn/requested")
              asked ||= !event.data.senderThreadId && event.data.input.some((part) => part.visibility !== "agent-only" && !fromGame(part));
            // A request BB turned away started nothing, unless it came into a turn already under way.
            else if (event.type === "client/turn/rejected") asked &&= startedAt > 0;
            else if (event.type === "turn/started") startedAt = event.createdAt;
            else if (event.type === "system/interaction/lifecycle") {
              const { id, status } = event.data.interaction;
              if (status === "pending") { if (!waiting.has(id)) waiting.set(id, event.createdAt); }
              else if (waiting.has(id)) { waited += event.createdAt - waiting.get(id)!; waiting.delete(id); }
            }
            else if (event.type === "turn/completed") {
              if (asked && event.data.status === "completed") {
                for (const since of waiting.values()) waited += event.createdAt - since;
                const worked = event.createdAt - (startedAt || event.createdAt) - waited;
                count += Math.max(1, Math.ceil(worked / 600_000));
                if (count >= enough) return count;
              }
              asked = false;
              startedAt = waited = 0;
              waiting.clear();
            }
          }
          if (events.length < 100) break;
          after = events[events.length - 1].seq;
        }
      }
      if (rows.length < 100) break;
    }
  }
  return count;
}

/** The game a world says it runs in, refused when this plugin doesn't play that version. A version's hotfixes, 26.3.1 for 26.3, play as it does. */
function minecraft(value: unknown): Minecraft {
  const game = object(value, "minecraft");
  const version = string(game.version, "minecraft.version");
  if (!MINECRAFT_VERSIONS.some((plays) => version === plays || version.startsWith(`${plays}.`)))
    throw new ApiError("unsupported_minecraft_version",
      `This game is Minecraft ${version}. Supported versions are ${MINECRAFT_VERSIONS.join(", ")}.`);
  return { version, resourcePack: object(game.resourcePack, "minecraft.resourcePack"),
    kubejs: typeof game.kubejs === "string" ? game.kubejs : null };
}

/** Why BB could not transcribe, as the player reads it. BB's own words carry an HTTP status and the service's internals. */
function voiceFailure(error: unknown): string {
  const status = Number(/^HTTP (\d+)/.exec(describe(error))?.[1]);
  // No service is on, signed in or chosen.
  if (status === 501) return "No voice service is ready. Open BB from Mod settings and choose one under AI services.";
  if (status === 504) return "Transcribing took too long. Try again.";
  return "BB's voice service could not transcribe that. Try again.";
}

const SIDE_CHAT_PLUGIN = "side-chat";
// What a side chat's panel does with its fork. Anything that syncs the agent's own view stays with the agent.
const SIDE_CHAT_OPS = new Set([
  "agent.message", "agent.stop", "agent.retry", "agent.queue.steer", "agent.queue.cancel", "agent.queue.hold", "agent.queue.release",
  "agent.queue.update", "timeline", "timeline.summary", "chat.asset", "chat.locate", "interaction.resolve",
  "interaction.respond", "interaction.cancel", "composer.commands", "composer.mentions", "sidechat.view", "sidechat.toMain",
]);

/** The Java UI adapter. BB validates and executes the native operations. */
export function registerGameApi(
  bb: BbPluginApi,
  worlds: MinecraftWorlds,
  threads: MinecraftThreads,
  agents: MinecraftAgents,
  projects: MinecraftProjects,
  sessions: AgentSessions,
  checkVersion: (data: ObjectValue) => void,
  stopScript: (threadId: string) => Promise<void>,
  devTools?: Map<string, (args: unknown, ctx: PluginAgentToolContext) => Promise<PluginAgentToolResult>>,
) {
  const chat = chatAssets(bb);
  const composer = composerSuggestions(bb);
  const terminals = terminalScreens(bb);
  const files = remoteFiles(bb);
  async function dispatch(data: ObjectValue): Promise<unknown> {
    checkVersion(data);
    const op = string(data.op, "op");
    const live = () => {
      const session = worlds.session(uuid(data.worldId, "worldId"));
      if (session.worldSessionId !== data.worldSessionId || session.connectionId !== data.connectionId)
        throw new ApiError("world_session_changed", "Minecraft world session changed");
      return session;
    };
    const owner =
      typeof data.agentId === "string" ? await agents.get(live(), data.agentId) : undefined;
    if (owner?.threadId) {
      const ownership = await worlds.ownership(live(), owner);
      if (ownership === "foreign")
        throw new ApiError("thread_not_owned", "This agent's conversation belongs to another Too Many Agents plugin instance. Close the game using it there, then reconnect.");
      if (ownership === "missing" && op !== "agent.archive")
        throw new ApiError("thread_missing", "This agent's conversation no longer exists in BB.");
    }
    // A side chat is BB's hidden fork of the agent's conversation; its operations act on the fork instead.
    const sideChatId = typeof data.sideChatId === "string" ? data.sideChatId : undefined;
    if (sideChatId !== undefined) {
      if (!owner?.threadId || !SIDE_CHAT_OPS.has(op))
        throw new ApiError("invalid_request", `${op} doesn't apply to a side chat`);
      const side = await bb.sdk.threads.get({ threadId: sideChatId });
      if (side.lifecycleOwnerThreadId !== owner.threadId || side.visibility !== "hidden")
        throw new ApiError("invalid_request", "That side chat doesn't belong to this agent.");
    }
    else if (op === "sidechat.view" || op === "sidechat.toMain")
      throw new ApiError("invalid_request", "A side chat is required");
    const agent = owner && sideChatId ? { ...owner, threadId: sideChatId } : owner;
    const requireAgent = () => {
      if (!agent) throw new ApiError("agent_missing", "A Minecraft agent is required");
      return agent;
    };
    const threadId = () => string(agent?.threadId ?? data.threadId, "threadId");
    // Java pins and confines every file screen; agents never call these directly.
    const player = () => {
      if (data.agentId !== undefined) throw new ApiError("invalid_request", "File screens are read by Minecraft, not agents.");
      return data;
    };
    switch (op) {
      // A draft's choices: only providers installed on its machine are available.
      case "catalog": {
        const catalog = await discoverReasoning(bb, await bb.sdk.providers.models(
          optional(data, "providerId", "hostId", "environmentId") as Args<
            Sdk["providers"]["models"]
          >,
        ), data);
        // A new agent starts with the options last chosen for its provider, where its model lets them change.
        if (typeof data.providerId === "string" && data.providerId) {
          const chosen = await agents.rememberedOptions(data.providerId);
          for (const model of [...catalog.models, ...catalog.selectedOnlyModels])
            for (const option of model.sessionOptions ?? []) {
              const value = chosen[option.id];
              if (option.type === "boolean" ? typeof value === "boolean" && !option.fixed : option.values.some((row) => row.id === value))
                option.value = value as never;
            }
        }
        const config = await bb.sdk.system.config();
        // While BB's faster service tiers are off it runs every turn at the default tier, so there is no choice to offer.
        if (!config.generalSettings.allowFastServiceTier)
          for (const model of [...catalog.models, ...catalog.selectedOnlyModels]) model.supportedServiceTiers = [];
        if (data.environmentId) return catalog;
        const hostId = typeof data.hostId === "string" && data.hostId ? data.hostId : config.primaryHostId;
        // Its spawn asks who is signed in, which takes BB a second: ask now, while the player writes.
        if (hostId) void projects.providerStates(hostId).catch(() => undefined);
        const installed = hostId ? await projects.installedProviders(hostId).catch(() => null) : null;
        return installed ? { ...catalog, providers: catalog.providers.map((row) => ({ ...row, available: row.available && installed.includes(row.id) })) } : catalog;
      }
      case "machines":
        return projects.machineList();
      case "world.sync":
        return agents.sync(live());
      case "agent.create":
        return agents.create(live(), object(data.request));
      case "agent.message":
        return agents.send(live(), requireAgent(), object(data.message));
      // BB's side chat plugin forks the conversation at the message replied to, or at its latest turn.
      case "sidechat.create":
        return bb.sdk.plugins.callRpc({
          pluginId: SIDE_CHAT_PLUGIN,
          method: "createSideChat",
          input: {
            sourceThreadId: threadId(),
            anchorText: typeof data.anchorText === "string" ? data.anchorText : "",
            ...(typeof data.sourceSeqEnd === "number" ? { sourceSeqEnd: data.sourceSeqEnd } : {}),
          },
          outputSchema: z.object({ threadId: z.string() }),
        });
      case "sidechat.view": {
        const side = await bb.sdk.threads.get({ threadId: threadId() });
        const [executionOptions, interactions, queuedMessages] = await Promise.all([
          bb.sdk.threads.defaultExecutionOptions({ threadId: side.id }),
          bb.sdk.threads.interactions.list({ threadId: side.id }),
          bb.sdk.threads.queuedMessages.list({ threadId: side.id }),
        ]);
        return {
          threadId: side.id,
          status: side.status,
          providerId: side.providerId,
          executionOptions,
          interactions,
          queuedMessages,
          canSteer: working(side.status),
          latestAttentionAt: side.latestAttentionAt,
          conversationArchived: side.archivedAt != null,
        };
      }
      case "sidechat.toMain":
        return bb.sdk.threads.send({
          threadId: string(owner?.threadId, "threadId"),
          mode: "queue-if-active",
          input: [{ type: "text", text: string(data.text, "text"), mentions: [] }],
          senderThreadId: threadId(),
        });
      case "agent.settings":
        return agents.settings(live(), requireAgent(), object(data.settings));
      // News from the game, and in settings what its player changed about how it plays: its game mode or its reflexes.
      case "agent.notice": {
        const texts = [...(data.text ? [string(data.text, "text")] : []), ...(data.settings ? [playsWith(object(data.settings))] : [])];
        // What the agent must act on now, as being hurt or a pack of its that failed, joins its running turn or starts one.
        return data.wake ? agents.notice(requireAgent(), texts, "steer-if-supported") : agents.quietNotice(requireAgent(), texts);
      }
      // Sends a failed turn again: its message if the agent never got it, otherwise a request to carry on.
      case "agent.retry":
        return bb.sdk.threads.retry({ threadId: threadId(), turnRequestId: string(data.turnRequestId, "turnRequestId") });
      case "agent.queue.steer":
        return bb.sdk.threads.queuedMessages.send({
          threadId: threadId(),
          queuedMessageId: string(data.messageId, "messageId"),
          mode: "steer",
        });
      case "agent.queue.cancel":
        return bb.sdk.threads.queuedMessages.delete({
          threadId: threadId(),
          queuedMessageId: string(data.messageId, "messageId"),
        });
      // An edit holds its message, and the ones behind it, until it is saved or released.
      case "agent.queue.hold":
        return bb.sdk.threads.queuedMessages.experimental_holdForEdit({
          threadId: threadId(),
          queuedMessageId: string(data.messageId, "messageId"),
        });
      case "agent.queue.release":
        return bb.sdk.threads.queuedMessages.experimental_releaseEditHold({
          threadId: threadId(),
          queuedMessageId: string(data.messageId, "messageId"),
        });
      case "agent.queue.update":
        return bb.sdk.threads.queuedMessages.update({
          threadId: threadId(),
          queuedMessageId: string(data.messageId, "messageId"),
          expectedUpdatedAt: Number(data.expectedUpdatedAt),
          input: data.input,
        } as Args<Sdk["threads"]["queuedMessages"]["update"]>);
      case "system.config":
        return bb.sdk.system.config();
      // BB's own setting, shared with the BB app: Enter steers a working agent, or queues behind its turn.
      case "system.steerOnEnter": {
        const { generalSettings } = await bb.sdk.system.config();
        return bb.sdk.system.updateGeneralSettings({ ...generalSettings, steerActiveThreadOnEnter: data.steer === true });
      }
      case "project.executionOptions": {
        const id = data.projectId === "world" ? (await projects.metadata(live())).worldProjectId : data.projectId;
        // Before this world has a project, or for a folder that isn't one yet, BB's own defaults.
        return agents.projectDefaults(id ? string(id, "projectId") : undefined);
      }
      case "project.creationOptions":
        return projects.creationOptions(live(), string(data.projectId, "projectId"));
      case "usage":
        return bb.sdk.system.usageLimits(optional(data, "providerId", "hostId"));
      case "turns.finished":
        return { count: await finishedPlayerTurns(bb, typeof data.enough === "number" ? data.enough : 1) };
      // Installed provider CLIs with an update, as BB counts them. BB itself comes with the mod and updates with it.
      case "updates": {
        const hosts = (await bb.sdk.hosts.list()).filter((host) => host.type !== "ephemeral" && host.status === "connected");
        const providers = new Set<string>();
        for (const host of hosts) {
          const status = await bb.sdk.hosts.providerCliStatus({ hostId: host.id }).catch(() => ({}));
          for (const [id, cli] of Object.entries(status))
            if (cli.installed && (cli.needsUpdate || cli.versionUnsupported)) providers.add(id);
        }
        return { providers: [...providers], url: new URL("/settings/updates", bb.server.loopbackBaseUrl).href };
      }
      case "backend.status":
        return {
          protocol: PROTOCOL,
          runtimeVersion: (await bb.sdk.system.version()).currentVersion,
          providers: await bb.sdk.providers.catalog(),
        };
      case "project.create":
        return projects.create(data.name === undefined ? undefined : string(data.name, "name"), string(data.folder, "folder"), data.color, data.extra);
      case "project.propose":
        return projects.propose(string(data.folder, "folder"));
      case "project.discover":
        return projects.discover();
      case "project.import":
        return projects.importRepos(data.repos);
      case "agent.search":
        return { said: Object.fromEntries(await searchThreads(bb, String(data.query ?? ""))) };
      // Sessions to continue as agents: looked for only when the player asks.
      case "session.search":
        return sessions.list(live().worldId, String(data.query ?? ""), typeof data.limit === "number" ? data.limit : 20, data.fresh === true);
      case "session.open":
        return sessions.open(continued(object(data.session, "session"))!);
      case "project.at":
        return sessions.project(data.projectId, string(data.folder, "folder"), data.extra);
      case "project.configure":
        return projects.configure(live(), string(data.projectId, "projectId"), data.name, data.color, data.folders);
      case "project.remove":
        return bb.sdk.projects.delete({
          projectId: string(data.projectId, "projectId"),
        });
      // Attaching is idempotent; Java repeats it to notice a restarted plugin.
      case "session.attach": {
        if (data.protocol !== PROTOCOL)
          throw new ApiError(
            "protocol_mismatch",
            "Too Many Agents plugin protocol changed; rebuild and restart the mod.",
          );
        const worldId = uuid(data.worldId, "worldId");
        const joined = await worlds.attach({
          worldId,
          connectionId: uuid(data.connectionId, "connectionId"),
          worldSessionId: uuid(data.worldSessionId, "worldSessionId"),
          callbackUrl: loopbackUrl(data.callbackUrl),
          callbackToken: string(data.callbackToken, "callbackToken"),
          minecraft: minecraft(data.minecraft),
        });
        if (joined) {
          const attached = worlds.session(worldId);
          // Conversations may have moved between plugin instances since this world was last open.
          worlds.identities.clear();
          await projects.metadata(attached);
          // Only an agent whose start was cut off waits for its conversation to be found; finding it reads every one.
          if ((await worlds.agents(attached)).some(agent => agent.startNonce)) await threads.reconnect(worldId);
        }
        return { protocol: PROTOCOL };
      }
      case "session.detach": {
        worlds.detach(uuid(data.worldId, "worldId"), string(data.worldSessionId, "worldSessionId"), string(data.connectionId, "connectionId"));
        return {};
      }
      case "agent.markRead": {
        const current = requireAgent();
        const result = await bb.sdk.threads.markRead({ threadId: threadId() });
        // Push BB's confirmed read state instead of waiting for the fallback sync.
        await threads.sync(live(), current.agentId, threadId());
        return result;
      }
      case "agent.markUnread": {
        const current = requireAgent();
        const result = await bb.sdk.threads.markUnread({ threadId: threadId() });
        await threads.sync(live(), current.agentId, threadId());
        return result;
      }
      // A draft's pick, which new agents of that provider then start with.
      case "options.remember":
        await agents.rememberOptions(string(data.providerId, "providerId"), object(data.sessionOptions, "sessionOptions") as Record<string, string | boolean>);
        return {};
      case "agent.options":
        await agents.setOptions(requireAgent(), object(data.sessionOptions, "sessionOptions") as Record<string, string | boolean>);
        return {};
      case "agent.stop":
        if (agent && !agent.threadId) return {};
        await stopScript(threadId());
        return bb.sdk.threads.stop({ threadId: threadId() });
      case "composer.commands":
      case "composer.mentions": {
        // A draft in this world names its project "world".
        const projectId = data.projectId === "world" ? (await projects.metadata(live())).worldProjectId : data.projectId;
        return composer[op === "composer.commands" ? "commands" : "mentions"](agent, { ...data, projectId: projectId ?? "" });
      }
      case "agent.environment":
        return environmentFolder(bb, string(requireAgent().threadId, "threadId"));
      case "files.open": return files.open(player());
      case "files.list": return files.list(player());
      case "files.read": return files.read(player());
      case "files.versions": return files.versions(player());
      case "files.search": return files.search(player());
      case "files.changes": return files.changes(player());
      case "files.diff": return files.diff(player());
      case "terminal.create":
        return terminals.create(live, data);
      case "terminal.access":
        return terminals.access(live, data, agent);
      case "terminal.output":
        return terminals.output(live, data);
      case "terminal.input":
        return terminals.input(live, data);
      case "terminal.resize":
        return terminals.resize(live, data);
      case "terminal.describe":
        return terminals.describe(data);
      case "agent.archive":
        return agents.archive(live(), requireAgent(), data.archived === true);
      case "timeline":
        return bb.sdk.threads.timeline({
          ...(data.query === undefined ? {} : object(data.query, "query")),
          threadId: threadId(),
        } as Args<Sdk["threads"]["timeline"]>);
      case "chat.asset":
        return data.kind === "mermaid"
          ? chat.diagram(string(data.source, "source"), Number(data.pixels))
          : data.kind === "page"
            ? chat.page(threadId(), string(data.source, "source"))
            : chat.image(threadId(), string(data.source, "source"));
      case "chat.locate":
        return chat.locate(threadId(), string(data.target, "target"));
      // The player's speech, transcribed by whichever voice service they chose in BB.
      case "voice.transcribe": {
        // Named, because Codex's transcription fails on audio that arrives without a file name.
        const file = new File([Buffer.from(string(data.audio, "audio"), "base64")], "voice.wav", { type: "audio/wav" });
        return bb.sdk.system.transcribeVoice({ file, prompt: typeof data.prompt === "string" ? data.prompt : undefined })
          .catch((error) => { throw new ApiError("voice_failed", voiceFailure(error)); });
      }
      case "timeline.summary":
        return bb.sdk.threads.timelineTurnSummaryDetails({
          ...object(data.query, "query"),
          threadId: threadId(),
        } as Args<Sdk["threads"]["timelineTurnSummaryDetails"]>);
      case "interaction.resolve":
        return bb.sdk.threads.interactions.resolve({
          threadId: threadId(),
          interactionId: string(data.interactionId, "interactionId"),
          resolution: data.resolution,
        } as Args<Sdk["threads"]["interactions"]["resolve"]>);
      case "interaction.respond":
        return bb.sdk.threads.interactions.respond({
          threadId: threadId(),
          interactionId: string(data.interactionId, "interactionId"),
          value: data.value!,
        });
      case "interaction.cancel":
        return bb.sdk.threads.interactions.cancel({
          threadId: threadId(),
          interactionId: string(data.interactionId, "interactionId"),
        });
      // tools/game's tool calls in a development game (Java sends them only there): the tool runs as its agent's own call.
      case "dev.tool": {
        const run = devTools?.get(string(data.tool, "tool"));
        if (!run) throw new ApiError("unknown_operation", `Unknown operation ${op}`);
        const thread = await bb.sdk.threads.get({ threadId: string(requireAgent().threadId, "threadId") });
        return run(data.arguments ?? {}, { threadId: thread.id, projectId: thread.projectId, callId: "dev", signal: new AbortController().signal });
      }
      default:
        throw new ApiError("unknown_operation", `Unknown operation ${op}`);
    }
  }
  // BB's default route check refuses web pages, as BB's own API does; other local programs can already use that API.
  bb.http.route("POST", "/v1/rpc", async (context) => {
    try {
      if (Number(context.req.header("content-length") ?? 0) > MAX_BODY_BYTES)
        throw new ApiError("request_too_large", "Request exceeds 16 MiB");
      const raw = await context.req.text();
      if (Buffer.byteLength(raw) > MAX_BODY_BYTES)
        throw new ApiError("request_too_large", "Request exceeds 16 MiB");
      return context.json({
        ok: true,
        result: await dispatch(object(JSON.parse(raw))),
      });
    } catch (error) {
      return context.json(
        {
          ok: false,
          error: {
            code: error instanceof ApiError ? error.code : "bb_error",
            message: describe(error),
          },
        },
        error instanceof ApiError ? 409 : 502,
      );
    }
  });
}
