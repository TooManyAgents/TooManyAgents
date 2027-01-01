import { readFile } from "node:fs/promises";
import type { BbPluginApi, PluginAgentToolContext, PluginAgentToolResult } from "@get-bb/plugin-sdk";
import { communicationNotices } from "./communication.js";
import { registerGameApi } from "./game-api.js";
import { registerTmaCli } from "./cli.js";
import { minecraftWorlds } from "./minecraft.js";
import { minecraftThreads } from "./threads.js";
import { minecraftAgents } from "./agents.js";
import { worldWorkspace } from "./paths.js";
import { minecraftProjects } from "./projects.js";
import { describe } from "./protocol.js";
import { intro } from "./notices.js";
import { gameSetup, loadDevelopment, REPOSITORY } from "./setup.js";
import { namespace } from "./stage-development.mjs";
import { minecraftScripts, WORLD_AWAY, worldGone } from "./scripts.js";
import { screenTools } from "./screens.js";
import { sessionTools, toolsOverMcp } from "./sessions/mcp.js";
import { agentSessions } from "./sessions/sessions.js";

export default async function tma(bb: BbPluginApi) {
  const worlds = minecraftWorlds(bb);
  const screen = screenTools(bb, worlds);
  const projects = minecraftProjects(bb, worlds);
  const development = await loadDevelopment(bb);
  const tools = JSON.parse(
    await readFile(new URL("./surface/tools.json", import.meta.url), "utf8"),
  ) as Array<{
    name: string;
    description: string;
    minecraft?: boolean;
    inputSchema: Record<string, unknown>;
  }>;
  // Java always receives canonical tool names; agents see this instance's names.
  const names = namespace(bb.pluginId, tools.map((tool) => tool.name));
  const instructions = names.rewrite(await readFile(new URL("./surface/agent-instructions.md", import.meta.url), "utf8"));
  // Only agents in a world other players share, or have, need to know how to live with them; world agents also meet them in the world.
  const sharedWorld = names.rewrite(await readFile(new URL("./surface/shared-world.md", import.meta.url), "utf8"));
  const sessions = agentSessions(bb, projects, development,
    (worldId) => [instructions, ...(worlds.sharedWorlds.has(worldId) ? [sharedWorld] : [])].join("\n\n"));
  const threads = minecraftThreads(bb, worlds, sessions);
  const agents = minecraftAgents(bb, worlds, threads, projects);
  const scripts = minecraftScripts(bb, worlds, agents);
  const setup = gameSetup(bb, worlds, development);
  const toolCalls = new Map<string, (args: unknown, ctx: PluginAgentToolContext) => Promise<PluginAgentToolResult>>();
  registerGameApi(bb, worlds, threads, agents, projects, sessions, setup.check, scripts.stopped,
    // A development plugin lets tools/game call each tool as an agent's thread would, without a model turn.
    development ? toolCalls : undefined);
  communicationNotices(bb, worlds);
  // Not awaited: BB is still loading this plugin, and changing plugins waits for that.
  void bbDefaults(bb).catch((error) => bb.log.warn(`Could not set BB's defaults: ${describe(error)}`));

  registerTmaCli(bb, worlds, agents, names, scripts.idleStatus);
  const sharedWorldPlaying = names.rewrite(await readFile(new URL("./surface/shared-world-playing.md", import.meta.url), "utf8"));
  const scriptingInstructions = names.rewrite(await readFile(new URL("./surface/scripting.md", import.meta.url), "utf8")).replaceAll("{repository}", REPOSITORY);
  // How to share the world's folder, for world agents that work in it rather than in a folder of their own.
  const sharedFolder = names.rewrite(await readFile(new URL("./surface/shared-folder.md", import.meta.url), "utf8"));
  // How to play, stay alive and be company, for agents with the idle tool.
  const playingInstructions = names.rewrite(await readFile(new URL("./surface/playing.md", import.meta.url), "utf8"));
  // Java's error hints use canonical tool names. Successful results are world content; leave them as they are.
  const named = (result: PluginAgentToolResult): PluginAgentToolResult =>
    typeof result === "string" || !result.isError ? result : {
      ...result,
      content: result.content.map((part) => part.type === "text" ? { ...part, text: names.rewrite(part.text) } : part),
    };

  for (const tool of tools) {
    async function run(args: unknown, ctx: PluginAgentToolContext): Promise<PluginAgentToolResult> {
      if (tool.name.startsWith("screen_")) return screen(tool.name, args, ctx);
      try {
        const { live, agent } = await worlds.caller(ctx.threadId);
        if (tool.name === "minecraft_run") return await scripts(args, ctx, live, agent.agentId);
        if (tool.name === "minecraft_idle") return await scripts.idle(args, ctx.threadId, live, agent.agentId);
        return (await worlds.toolCallback(live, ctx, "tool", {
          agentId: agent.agentId,
          tool: tool.name,
          arguments: args,
        })) as PluginAgentToolResult;
      } catch (error) {
        const away = worldGone(error);
        if (away) void scripts.cutOff(ctx.threadId);
        return {
          content: [
            {
              type: "text",
              text: `${describe(error)}. No automatic retry was attempted.${away ? ` ${WORLD_AWAY}` : ""}`,
            },
          ],
          isError: true,
        };
      }
    }
    const execute = async (args: unknown, ctx: PluginAgentToolContext) => named(await run(args, ctx));
    toolCalls.set(tool.name, execute);
    bb.agents.registerTool({
      name: names.tool(tool.name),
      description: names.rewrite(tool.description),
      parameters: tool.inputSchema,
      ...(tool.name === "minecraft_run" ? { instructions: scriptingInstructions } : {}),
      ...(tool.name === "minecraft_idle" ? { instructions: playingInstructions } : {}),
      // Antigravity finds most plugin tools by search. A body's own tools stay in its list.
      ...(tool.minecraft ? { experimental_alwaysListed: true } : {}),
      execute,
    });
  }

  // A continued session's folder is never a world's, so it has no use for the tools of a body.
  const bodiless = tools.filter((tool) => !tool.minecraft);
  sessionTools(bb, bodiless.map(({ name, description, inputSchema }) =>
    ({ name: names.tool(name), description: names.rewrite(description), inputSchema })), (name, args, ctx) => {
    const tool = bodiless.find((row) => names.tool(row.name) === name);
    if (!tool) throw new Error(`Unknown tool ${name}`);
    return toolCalls.get(tool.name)!(args, ctx);
  });

  bb.agents.configure(({ pluginMetadata, project, environment, provider }) => {
    if (typeof pluginMetadata.worldId !== "string" || typeof pluginMetadata.agentId !== "string")
      return { tools: [], skills: [] };
    // Only agents in their world's own project act in Minecraft. Java checks every call again.
    const access = project.id === worlds.worldProjects.get(pluginMetadata.worldId);
    const self = access ? worlds.agentRecords.get(pluginMetadata.agentId) : undefined;
    return {
      tools: toolsOverMcp(provider.id, pluginMetadata) ? [] : tools.filter((tool) => !tool.minecraft || access).map((tool) => names.tool(tool.name)),
      skills: ["tma-help", "tma-cli", ...(access ? ["tma-scripting"] : [])].map(names.skill),
      instructions: [
        ...(self ? [intro(self, worlds.players.get(pluginMetadata.worldId) ?? "", worlds.rules.get(pluginMetadata.worldId), worlds.games.get(pluginMetadata.worldId))] : []),
        instructions,
        ...(access && (!environment?.path || worldWorkspace(environment.path)) ? [sharedFolder] : []),
        ...(worlds.sharedWorlds.has(pluginMetadata.worldId) ? [sharedWorld, ...(access ? [sharedWorldPlaying] : [])] : []),
      ].join("\n\n"),
    };
  });
}

/** How the BB the mod brings starts out, unlike a BB the player installed. */
async function bbDefaults(bb: BbPluginApi) {
  // It never sends usage telemetry (its supervisor sets BB_TELEMETRY=false), so its settings say so too.
  const { generalSettings } = await bb.sdk.system.config();
  if (generalSettings.telemetryEnabled) await bb.sdk.system.updateGeneralSettings({ ...generalSettings, telemetryEnabled: false });
  // Few players want faster service tiers, so they start off. Only once, so they can be turned back on in BB.
  if (!await bb.storage.kv.get<boolean>("fastTiersOff")) {
    const { generalSettings } = await bb.sdk.system.config();
    await bb.sdk.system.updateGeneralSettings({ ...generalSettings, allowFastServiceTier: false });
    await bb.storage.kv.set("fastTiersOff", true);
  }
  // The game sets BB up, so BB's first-run setup guide starts done. Only once, so it can be replayed from BB's settings.
  if (!await bb.storage.kv.get<boolean>("setupGuideDone")) {
    const { generalSettings } = await bb.sdk.system.config();
    if (!generalSettings.onboardingCompletedAt) await bb.sdk.system.updateGeneralSettings({ ...generalSettings, onboardingCompletedAt: new Date().toISOString() });
    await bb.storage.kv.set("setupGuideDone", true);
  }
  // The game shows what needs the player, so BB's desktop and phone notifications start off. Only once, so they can be turned back on in BB.
  if (await bb.storage.kv.get<boolean>("notificationsOff")) return;
  await bb.sdk.plugins.disable({ pluginId: "push-notifications" });
  await bb.storage.kv.set("notificationsOff", true);
}
