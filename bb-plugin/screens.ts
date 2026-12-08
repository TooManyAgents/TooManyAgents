import type { BbPluginApi, PluginAgentToolContext, PluginAgentToolResult } from "@get-bb/plugin-sdk";
import type { MinecraftWorlds } from "./minecraft.js";
import { isAbsolutePath, samePath } from "./paths.js";
import { ApiError, describe, object } from "./protocol.js";
import { saveScreenSnapshot } from "./images.js";

// Java times out its own calls first (open ~15s, CDP ~30s). This only catches a game that never answers.
const CALL_TIMEOUT_MS = 60_000;

type Environment = Awaited<ReturnType<BbPluginApi["sdk"]["environments"]["get"]>>;

/**
 * The extra folders BB gives a thread in this environment besides its main one, merged as BB merges them: the project's
 * on the environment's machine, then the environment's own, leaving out those the environment's own replace.
 */
export async function extraFolders(bb: BbPluginApi, environment: Environment) {
  const main = environment.path;
  if (!main) return [];
  const project = await bb.sdk.projects.get({ projectId: environment.projectId });
  const shared = (await Promise.all(project.sources.filter((source) => source.hostId === environment.hostId).map((source) =>
    bb.sdk.projects.sources.experimental_folders.list({ projectId: project.id, sourceId: source.id })))).flat().map((folder) => folder.path);
  const own = environment.additionalPaths;
  const folders: string[] = [];
  for (const path of [...shared.filter((path) => !own.some((row) => row.replaces && samePath(row.replaces, path))), ...own.map((row) => row.path)])
    if (!samePath(main, path) && !folders.some((folder) => samePath(folder, path))) folders.push(path);
  return folders;
}

/**
 * The folders a thread's agent may show on screens, its main one first, and the machine they are on. Java asks for them
 * through the game API, pins them and confines file views to them; agent arguments never carry them.
 */
export async function environmentFolder(bb: BbPluginApi, threadId: string) {
  const thread = await bb.sdk.threads.get({ threadId });
  const environment = thread.environmentId ? await bb.sdk.environments.get({ environmentId: thread.environmentId }) : null;
  if (!environment?.path || !isAbsolutePath(environment.path))
    throw new ApiError("no_environment", "This thread has no environment folder, so it can't show files on screens.");
  // Without its extra folders, the agent still has its main one.
  const folders = await extraFolders(bb, environment).catch((error) => {
    bb.log.warn(`Could not list extra folders for ${threadId}: ${describe(error)}`);
    return [];
  });
  const { primaryHostId } = await bb.sdk.system.config();
  if (environment.hostId === primaryHostId) return { path: environment.path, folders, hostId: "", machine: "" };
  const host = await bb.sdk.hosts.get({ hostId: environment.hostId });
  return { path: environment.path, folders, hostId: host.id, machine: host.name };
}

/** Screen tools run in Minecraft's client. Java owns access, leases, paths and screen errors; this adds screenshots and transport errors. */
export function screenTools(bb: BbPluginApi, worlds: MinecraftWorlds) {
  return async function screen(tool: string, input: unknown, ctx: PluginAgentToolContext): Promise<PluginAgentToolResult> {
    const timeout = AbortSignal.timeout(CALL_TIMEOUT_MS);
    // A timeout aborts like a cancellation, so Java is told to cancel the request too.
    const signal = AbortSignal.any([ctx.signal, timeout]);
    let result: PluginAgentToolResult;
    try {
      const args = object(input);
      const { live, agent } = await abortable(() => worlds.caller(ctx.threadId, true), signal);
      // toolCallback checks the signal first, so nothing is sent after a timeout.
      result = (await worlds.toolCallback(live, { ...ctx, signal }, "screen", {
        agentId: agent.agentId,
        tool,
        arguments: args,
      })) as PluginAgentToolResult;
    } catch (error) {
      // The bridge answers 504 (no code) when its own wait ends, or 503 when interrupted; either way the call may still run.
      const unknown = (timeout.aborted && !ctx.signal.aborted) || (error instanceof ApiError
        && (error.httpStatus === 504 || error.nativeCode === "interrupted_outcome_unknown"));
      const code = unknown ? "world_unreachable"
        : error instanceof ApiError ? error.nativeCode ?? error.code : "failed";
      if (code === "world_disconnected" || code === "world_session_changed")
        return failure("unavailable", "Minecraft isn't running this world right now, so the user can't see screens. Show things in BB chat instead.");
      if (code === "world_unreachable")
        return failure("timeout", "Minecraft didn't answer in time. The outcome is unknown, so check the screen's state before acting again.");
      return failure(code, describe(error));
    }
    if (tool !== "screen_screenshot") return result;
    // Java has answered, so a failure here is about the image, never a timeout.
    try {
      return await saveScreenSnapshot(bb, ctx, result);
    } catch (error) {
      return failure(error instanceof ApiError ? error.code : "failed", describe(error));
    }
  };
}

/** Stops waiting on abort; the lookup itself has no side effects. */
function abortable<T>(lookup: () => Promise<T>, signal: AbortSignal): Promise<T> {
  signal.throwIfAborted();
  return new Promise((resolve, reject) => {
    const abort = () => reject(signal.reason);
    signal.addEventListener("abort", abort, { once: true });
    lookup().then(resolve, reject).finally(() => signal.removeEventListener("abort", abort));
  });
}

/** Same shape as Java's screen errors, which also carry details such as `candidates` or `leased`. */
function failure(code: string, message: string): PluginAgentToolResult {
  return { content: [{ type: "text", text: JSON.stringify({ error: { code, message } }) }], isError: true };
}
