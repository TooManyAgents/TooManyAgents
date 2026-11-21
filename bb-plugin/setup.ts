import { readFile } from "node:fs/promises";
import { randomUUID, createHash } from "node:crypto";
import type { BbPluginApi } from "@get-bb/plugin-sdk";
import type { MinecraftWorlds } from "./minecraft.js";
import { ApiError, describe, type ObjectValue } from "./protocol.js";
import manifest from "./package.json" with { type: "json" };

export const MOD_VERSION = manifest.version;
export function bbInstanceId(bb: BbPluginApi) {
  return createHash("sha256").update(bb.server.experimental_dataDir).digest("hex");
}

export type Development = { client: string; fingerprint: string; bugReports: string } | null;

/** A development client's plugin is a staged copy with development.json; the packaged `tma` plugin has none. */
export async function loadDevelopment(bb: BbPluginApi): Promise<Development> {
  let data;
  try {
    data = JSON.parse(await readFile(new URL("./development.json", import.meta.url), "utf8"));
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
    if (bb.pluginId !== "tma") throw new Error("Install development plugins through tools/dev; this copy was not staged.");
    return null;
  }
  if (data.pluginId !== bb.pluginId || typeof data.client !== "string" || typeof data.fingerprint !== "string"
      || typeof data.bugReports !== "string")
    throw new Error("development.json was staged for another plugin.");
  return { client: data.client, fingerprint: data.fingerprint, bugReports: data.bugReports };
}

/** What a game asks this plugin before connecting, and before replacing it with another version. */
export function gameSetup(bb: BbPluginApi, worlds: MinecraftWorlds, development: Development) {
  // This identity survives restarts and plugin replacement; a new generation marks each start of the plugin.
  const instanceId = bbInstanceId(bb);
  let updatingUntil = 0;
  let preparing = false;
  const generation = randomUUID();
  // Every plugin instance in one BB shares instanceId; games ask for theirs by pluginId.
  const identity = () => ({ instanceId, generation, pluginId: bb.pluginId, pluginVersion: MOD_VERSION, development });
  bb.http.route("GET", "/v1/setup", async ctx => {
    const plugin = (await bb.sdk.plugins.list()).plugins.find(plugin => plugin.id === bb.pluginId);
    return ctx.json({ ...identity(), pluginRoot: plugin?.rootDir, games: await worlds.activeGames() });
  });
  bb.http.route("POST", "/v1/setup/prepare", async ctx => {
    try {
      if (preparing || updatingUntil > Date.now()) throw new Error("Another Minecraft installation is updating this plugin. Retry shortly.");
      // Close the attach race before checking sessions, including asynchronous probes.
      preparing = true;
      try {
        if ((await worlds.activeGames(true)).length) throw new Error("Another Minecraft game is connected to this BB. Close that game before replacing the plugin.");
        updatingUntil = Date.now() + 120_000;
      } finally { preparing = false; }
      return ctx.json({ ok: true, ...identity() });
    } catch (error) { return ctx.json({ ok: false, error: describe(error) }, 409); }
  });
  return {
    check(data: ObjectValue) {
      if (data.op === "hello") return;
      if (data.bbInstanceId !== instanceId)
        throw new ApiError("bb_instance_changed", "This request belongs to a different BB instance.");
      if (data.modVersion !== MOD_VERSION)
        throw new ApiError("version_mismatch", `Too Many Agents mod ${String(data.modVersion ?? "unknown")} and plugin ${MOD_VERSION} must match. Open Mod settings.`);
      // A development game names the exact staged bundle it was launched against.
      if ((data.developmentFingerprint ?? null) !== (development?.fingerprint ?? null))
        throw new ApiError("plugin_changed", "This Too Many Agents plugin is not the one this game was set up for. Open Mod settings.");
      if ((preparing || updatingUntil > Date.now()) && data.op !== "session.detach")
        throw new ApiError("plugin_updating", "The Too Many Agents plugin is being updated. Retry shortly.");
    },
  };
}
