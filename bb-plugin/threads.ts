import { randomUUID } from "node:crypto";
import { setTimeout as delay } from "node:timers/promises";
import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { git } from "./git.js";
import { imageUploads } from "./images.js";
import type { MinecraftWorlds } from "./minecraft.js";
import { continued, type AgentSessions } from "./sessions/sessions.js";
import { agentSpeech } from "./speech.js";
import { describe, working, type ObjectValue, type Session, type SpawnOptions, type Thread } from "./protocol.js";

function activity(thread: Thread, hasPendingInteraction: boolean, held: string): "wants_you" | "working" | "idle" {
  if (hasPendingInteraction || thread.status === "error" ||
      thread.latestAttentionAt > (thread.lastReadAt ?? 0)) return "wants_you";
  // A held turn isn't work: nothing runs until BB lets it start.
  if (!held && working(thread.status)) return "working";
  return "idle";
}

type Including<T, K extends PropertyKey> = T extends unknown ? (K extends keyof T ? T : never) : never;
type ThreadWithEnvironment = Including<Awaited<ReturnType<BbPluginApi["sdk"]["threads"]["get"]>>, "environment">;
type Environment = NonNullable<ThreadWithEnvironment["environment"]> & { machine: string };
type QueuedMessage = Awaited<ReturnType<BbPluginApi["sdk"]["threads"]["queuedMessages"]["list"]>>[number];

/** Why BB holds a thread's next turn when the cause lies outside the thread, such as a concurrency limit; "" otherwise. */
export function heldBy(thread: Pick<Thread, "status">, queued: QueuedMessage[]): string {
  if (thread.status === "active") return "";
  for (const { waitingOn } of queued) {
    // As BB's own CLI shows it: "concurrency-limit: 10 of 10 running on host ...".
    if (waitingOn?.kind === "plugin") return `${waitingOn.pluginId}: ${waitingOn.reason}`;
    if (waitingOn?.kind === "host-offline") return `${waitingOn.hostName} is offline`;
  }
  return "";
}

/** Translate native BB state once, into the view and physical state Minecraft needs. */
export function minecraftThreads(bb: BbPluginApi, worlds: MinecraftWorlds, sessions: AgentSessions) {
  const withImages = imageUploads(bb);
  const speech = agentSpeech(bb);
  const gitApi = git(bb);
  const pending = new Map<string, Promise<void>>();
  const waiting = new Map<string, { live: Session; agentId: string; next: Promise<void> }>();
  let disposed = false;
  const statuses = new Map<string, { until: number; value: ReturnType<typeof gitApi.status> }>();

  /** A thread with its environment and that environment's machine name, as BB's own thread view reads it, "This computer" for BB's own. */
  async function getThread(threadId: string) {
    const [got, { primaryHostId }] = await Promise.all([bb.sdk.threads.get({ threadId, include: "environment,host" }), bb.sdk.system.config()]);
    const { environment = null, environmentHostName = null, host: _, ...thread } = got as ThreadWithEnvironment;
    const machine = environment?.hostId === primaryHostId ? "This computer" : environmentHostName ?? "";
    return { thread: thread as Thread, environment: environment && { ...environment, machine } };
  }

  // Share one live workspace read across threads and streaming events for five seconds.
  function gitStatus(environmentId: string) {
    const cached = statuses.get(environmentId);
    if (cached && cached.until > Date.now()) return cached.value;
    const value = gitApi.status(environmentId);
    statuses.set(environmentId, { until: Date.now() + 5_000, value });
    return value;
  }

  async function readEnvironment(environment: Environment) {
    const status = await gitStatus(environment.id).catch(() => null);
    const workspace = status?.outcome === "available" ? status.workspace : null;
    const isGitRepo = workspace !== null || environment.isGitRepo;
    const tree = workspace?.workingTree;
    return {
      id: environment.id, path: environment.path,
      machine: environment.machine,
      isWorktree: environment.isWorktree && isGitRepo,
      isGitRepo,
      branchName: workspace ? workspace.branch.currentBranch : environment.branchName,
      // Uncommitted changes, as BB's details panel lists them.
      changes: tree && tree.fileCount ? {
        insertions: tree.insertions, deletions: tree.deletions, total: tree.fileCount,
        files: tree.files.slice(0, 40).map(({ path, insertions, deletions, status }) => ({ path, insertions, deletions, status })),
      } : null,
    };
  }

  async function read(thread: Thread, withEnvironment: Environment | null) {
    const threadId = thread.id;
    const [executionOptions, interactions, queuedMessages, environment] = await Promise.all([
      bb.sdk.threads.defaultExecutionOptions({ threadId }),
      bb.sdk.threads.interactions.list({ threadId }),
      bb.sdk.threads.queuedMessages.list({ threadId }),
      withEnvironment && readEnvironment(withEnvironment),
    ]);
    const hasPendingInteraction = interactions.some((interaction) => interaction.status === "pending");
    const queuedWork = queuedMessages.some((message) => message.failureReason != null)
      ? "failed" : queuedMessages.length ? "waiting" : "none";
    const held = heldBy(thread, queuedMessages);
    return {
      thread,
      environment,
      executionOptions,
      interactions,
      queuedMessages,
      parentThreadId: thread.parentThreadId ?? "",
      status: thread.status,
      hasPendingInteraction,
      latestAttentionAt: thread.latestAttentionAt,
      lastReadAt: thread.lastReadAt,
      queuedWork,
      // Says what a held turn waits for instead of looking busy.
      heldBy: held,
      activity: activity(thread, hasPendingInteraction, held),
      canSteer: working(thread.status),
      conversationArchived: thread.archivedAt != null,
      taskTitle: thread.title ?? thread.titleFallback ?? "",
      providerId: thread.providerId,
      // What it says is decoration; failing to read it must not look like a lost connection.
      speech: thread.deletedAt != null || thread.archivedAt != null
        ? null : await speech.speech(thread).catch(() => null),
    };
  }

  function sync(live: Session, agentId: string, threadId: string): Promise<void> {
    // A sync that hasn't started yet reads everything once it does, so later requests for the same body join it.
    const queued = waiting.get(threadId);
    if (queued?.live === live && queued.agentId === agentId) return queued.next;
    const previous = pending.get(threadId) ?? Promise.resolve();
    const next = previous
      .catch(() => undefined)
      .then(async () => {
        if (waiting.get(threadId)?.next === next) waiting.delete(threadId);
        if (disposed) return;
        let update;
        let thread: Thread | undefined;
        try {
          // Minecraft trusts a finished turn only if it was read after the body's latest physical work.
          const observedAt = Date.now();
          const got = await getThread(threadId);
          thread = got.thread;
          const view = { ...(await read(thread, got.environment)), observedAt };
          update = {
            view: thread.deletedAt != null ? { ...view, status: "disconnected", error: "This conversation is unavailable in BB." } : view,
            state:
              view.thread.deletedAt != null
                ? "deleted"
                : view.conversationArchived
                  ? "suspended"
                  : "present",
            running: view.thread.status === "active",
            projectId: view.thread.projectId,
          };
        } catch (error) {
          // A missing conversation leaves its saved binding intact, just like an offline BB.
          update = { state: "disconnected", view: { error: describe(error) } };
        }
        if (!disposed) await worlds.callback(live, "body.sync", { agentId, threadId, ...update });
      });
    waiting.set(threadId, { live, agentId, next });
    pending.set(threadId, next);
    void next
      .finally(() => {
        if (pending.get(threadId) === next) pending.delete(threadId);
      })
      .catch(() => undefined);
    return next;
  }

  // BB won't start a thread in a folder while another thread's environment there is still being prepared,
  // so threads in a project's checkout start one at a time, each once the last one's environment is ready.
  const checkouts = new Map<string, Promise<void>>();

  function oneAtATime<T extends { id: string }>(projectId: string, spawn: () => Promise<T>) {
    const created = (checkouts.get(projectId) ?? Promise.resolve()).then(spawn);
    const ready = created.then((thread) => environmentReady(thread.id)).catch(() => undefined);
    checkouts.set(projectId, ready);
    void ready.then(() => { if (checkouts.get(projectId) === ready) checkouts.delete(projectId); });
    return created;
  }

  /** While BB prepares a new thread's environment, the thread is starting; a stuck one is waited on for a minute. */
  async function environmentReady(threadId: string) {
    for (const until = Date.now() + 60_000; Date.now() < until; await delay(250))
      if ((await bb.sdk.threads.get({ threadId })).status !== "starting") return;
  }

  async function start(
    live: Session,
    agentId: string,
    spawn: SpawnOptions,
  ) {
    const nonce = randomUUID();
    const session = continued(spawn.session);
    const bound = async (threadId: string) => {
      worlds.identities.set(threadId, { worldId: live.worldId, agentId });
      await worlds.callback(live, "body.bind", { agentId, threadId, nonce });
    };
    const begin = () => withImages(spawn.projectId, spawn as unknown as ObjectValue, async (prepared) => {
      const pluginMetadata = { worldId: live.worldId, agentId, nonce };
      // Uploads and reading a session can fail without starting a thread; record the nonce only at the mutation boundary.
      const record = () => worlds.callback(live, "body.begin", { agentId, nonce });
      if (session) {
        const threadId = await sessions.start(session, prepared as unknown as SpawnOptions, pluginMetadata, record);
        // Before its first message, so the player can send that again if BB refuses it.
        await bound(threadId);
        try {
          return await sessions.send(threadId, session, prepared as unknown as SpawnOptions, live.worldId);
        } catch (error) {
          void sync(live, agentId, threadId).catch(() => undefined);
          throw error;
        }
      }
      await record();
      return bb.sdk.threads.spawn({
        ...(prepared as unknown as SpawnOptions),
        executionInputSources: Object.fromEntries(
          ["providerId", "model", "reasoningLevel", "serviceTier", "permissionMode"]
            .filter((key) => prepared[key] != null && prepared[key] !== "")
            .map((key) => [key, "explicit" as const]),
        ),
        pluginMetadata,
      });
    });
    // A worktree or personal workspace is a folder of its own.
    const environment = spawn.environment;
    const checkout = environment?.type === "reuse" ||
      (environment?.type === "provider" && environment.environmentProviderId === "project-checkout");
    const created = await (checkout ? oneAtATime(spawn.projectId, begin) : begin());
    if (!session) await bound(created.id);
    // A missed record is repaired on the next world sync.
    await worlds.register(created.id).catch((error) => bb.log.warn(`Could not record conversation ${created.id}: ${describe(error)}`));
    await sync(live, agentId, created.id);
    return created;
  }

  async function changed(threadId: string) {
    const identity = await worlds.identify(threadId);
    if (!identity) return;
    let live;
    try {
      live = worlds.session(identity.worldId);
    } catch {
      return;
    }
    await sync(live, identity.agentId, threadId);
  }

  async function bind(threadId: string, worldId?: string) {
    const metadata = await bb.sdk.threads.getPluginMetadata({ threadId });
    if (
      typeof metadata.nonce !== "string" ||
      typeof metadata.worldId !== "string" ||
      typeof metadata.agentId !== "string"
    )
      return;
    if (worldId && metadata.worldId !== worldId) return;
    let live;
    try {
      live = worlds.session(metadata.worldId);
    } catch {
      return;
    }
    worlds.identities.set(threadId, { worldId: metadata.worldId, agentId: metadata.agentId });
    // Java accepts only the nonce it saved before this start.
    await worlds.callback(live, "body.bind", {
      agentId: metadata.agentId,
      threadId,
      nonce: metadata.nonce,
    });
    await sync(live, metadata.agentId, threadId);
  }

  async function reconnect(worldId: string) {
    for (const archived of [false, true]) {
      for (let offset = 0; ; offset += 100) {
        const rows = await bb.sdk.threads.list({
          originPluginId: bb.pluginId,
          archived,
          includeHidden: true,
          limit: 100,
          offset,
        });
        await Promise.all(rows.map((thread) => bind(thread.id, worldId)));
        if (rows.length < 100) break;
      }
    }
  }

  // Only this plugin's spawns carry an agent's metadata, and spawning one makes it the thread's origin.
  bb.events.on("thread.created", ({ thread }) => thread.originPluginId === bb.pluginId ? bind(thread.id) : undefined);
  bb.events.on("thread.deleted", ({ thread }) => {
    speech.forget(thread.id);
  });
  for (const event of [
    "thread.active",
    "thread.idle",
    "thread.failed",
    "thread.archived",
    "thread.unarchived",
    "thread.deleted",
    "experimental_thread.parentChanged",
    "interaction.pending",
  ] as const)
    bb.events.on(event, ({ thread }) => changed(thread.id));
  bb.events.on("experimental_thread.events", ({ thread }) => changed(thread.id));
  for (const event of ["message.queued", "message.dispatched", "message.cancelled"] as const)
    bb.events.on(event, ({ entry }) => changed(entry.threadId));
  bb.onDispose(() => {
    disposed = true;
    statuses.clear();
  });
  return { sync, start, withImages, reconnect };
}
export type MinecraftThreads = ReturnType<typeof minecraftThreads>;
