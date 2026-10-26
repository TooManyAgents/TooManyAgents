import type { BbPluginApi } from "@get-bb/plugin-sdk";
import type { MinecraftAgents } from "./agents.js";
import type { MinecraftProjects } from "./projects.js";
import type { MinecraftWorlds } from "./minecraft.js";
import type { MinecraftThreads } from "./threads.js";
import { chatAssets } from "./chat-assets.js";
import { composerSuggestions } from "./composer.js";
import { environmentFolder } from "./screens.js";
import { terminalScreens } from "./terminals.js";
import { MOD_VERSION, type Development } from "./discovery.js";
import {
  ApiError,
  PROTOCOL,
  MAX_BODY_BYTES,
  describe,
  loopbackUrl,
  object,
  optional,
  string,
  uuid,
  type Args,
  type ObjectValue,
  type Sdk,
} from "./protocol.js";

/** The Java UI adapter. BB validates and executes the native operations. */
export function registerGameApi(
  bb: BbPluginApi,
  worlds: MinecraftWorlds,
  threads: MinecraftThreads,
  agents: MinecraftAgents,
  projects: MinecraftProjects,
  checkVersion: (data: ObjectValue) => void,
  development: Development,
) {
  const chat = chatAssets(bb);
  const composer = composerSuggestions(bb);
  const terminals = terminalScreens(bb);
  async function dispatch(data: ObjectValue): Promise<unknown> {
    checkVersion(data);
    const op = string(data.op, "op");
    const live = () => {
      const session = worlds.session(uuid(data.worldId, "worldId"));
      if (session.worldSessionId !== data.worldSessionId || session.connectionId !== data.connectionId)
        throw new ApiError("world_session_changed", "Minecraft world session changed");
      return session;
    };
    const agent =
      typeof data.agentId === "string" ? await agents.get(live(), data.agentId) : undefined;
    if (agent?.threadId) {
      const ownership = await worlds.ownership(live(), agent);
      if (ownership === "foreign")
        throw new ApiError("thread_not_owned", "This body's conversation belongs to another Too Many Agents plugin instance. Close the game using it there, then reconnect.");
      if (ownership === "missing" && op !== "agent.archive")
        throw new ApiError("thread_missing", "This body's conversation no longer exists in BB.");
    }
    const requireAgent = () => {
      if (!agent) throw new ApiError("agent_missing", "A Minecraft agent is required");
      return agent;
    };
    const threadId = () => string(agent?.threadId ?? data.threadId, "threadId");
    switch (op) {
      case "hello":
        return {
          protocol: PROTOCOL,
          pluginId: bb.pluginId,
          pluginVersion: MOD_VERSION,
          development,
          runtimeVersion: (await bb.sdk.system.version()).currentVersion,
        };
      case "catalog":
        return bb.sdk.providers.models(
          optional(data, "providerId", "hostId", "environmentId") as Args<
            Sdk["providers"]["models"]
          >,
        );
      case "world.sync":
        return agents.sync(live());
      case "agent.create":
        return agents.create(live(), object(data.request));
      case "agent.message":
        return agents.send(live(), requireAgent(), object(data.message));
      case "agent.settings":
        return agents.settings(live(), requireAgent(), object(data.settings));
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
      case "project.executionOptions": {
        const world = await projects.metadata(live());
        const id =
          !data.projectId || data.projectId === "minecraft" ? world.worldProjectId : data.projectId;
        return id ? (data.station === true ? agents.projectDefaults : agents.draftDefaults)(string(id, "projectId")) : {};
      }
      case "project.creationOptions":
        return projects.creationOptions(live(), string(data.projectId, "projectId"));
      case "usage":
        return bb.sdk.system.usageLimits(optional(data, "providerId", "hostId"));
      // Installed provider CLIs with an update, as BB's sidebar badge counts them.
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
        return projects.create(string(data.name, "name"), string(data.folder, "folder"), data.color);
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
        });
        if (joined) {
          // Conversations may have moved between plugin instances since this world was last open.
          worlds.identities.clear();
          await projects.metadata(worlds.session(worldId));
          await threads.reconnect(worldId);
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
      case "agent.stop":
        return agent && !agent.threadId ? {} : bb.sdk.threads.stop({ threadId: threadId() });
      case "composer.commands":
      case "composer.mentions": {
        // A draft in this world names its project "minecraft".
        const projectId = data.projectId === "minecraft" ? (await projects.metadata(live())).worldProjectId : data.projectId;
        return composer[op === "composer.commands" ? "commands" : "mentions"](agent, { ...data, projectId: projectId ?? "" });
      }
      case "agent.environment":
        return environmentFolder(bb, string(requireAgent().threadId, "threadId"));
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
      case "chat.open":
        return chat.open(threadId(), string(data.target, "target"));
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
      default:
        throw new ApiError("unknown_operation", `Unknown operation ${op}`);
    }
  }
  // BB's default route check refuses web pages, as BB's own API does; other local programs can already use that API.
  bb.http.route("POST", "/v1/rpc", async (context) => {
    try {
      if (Number(context.req.header("content-length") ?? 0) > MAX_BODY_BYTES)
        throw new ApiError("request_too_large", "Request exceeds 1 MiB");
      const raw = await context.req.text();
      if (Buffer.byteLength(raw) > MAX_BODY_BYTES)
        throw new ApiError("request_too_large", "Request exceeds 1 MiB");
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
