import { createHash, randomUUID } from 'node:crypto';
import { appendFile, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import type { BbPluginApi, PluginAgentToolResult } from '@get-bb/plugin-sdk';
import type { MinecraftWorlds } from './minecraft.js';
import type { MinecraftAgents } from './agents.js';
import { ApiError, object, describe, type Agent, type ObjectValue, type Session } from './protocol.js';
import { MOD_VERSION, type Development } from './discovery.js';
import { closeSpare, openContext, type ScriptContext } from './scripting/runner.mjs';
import { environmentFolder } from './screens.js';
import { saveImage } from './images.js';
import { isAbsolutePath, pathStyle, relativeInside } from './paths.js';
import { createMetadataDecoder, createItemDecoder, createItemEncoder, encodeItemTransport, decodeItemTransport } from './scripting/item-wire.mjs';

// The game ends a script whose runner it stops hearing from; say what that means to the agent reading the result.
const HEARTBEAT_LAPSED = 'Minecraft heard nothing from this script for 10 s and ended it, freeing your body. The game or its connection to BB was overloaded, '
  + 'often by many scripts running at once. Blocks placed before this remain; check what landed before running again.';

// Here the plugin gave up waiting on Minecraft rather than the game ending the script.
const HEARTBEAT_UNANSWERED = 'Minecraft didn\'t answer this script\'s heartbeat for 10 s, so the script was stopped. The game or its connection to BB was overloaded, '
  + 'often by many scripts running at once. Blocks placed before this remain; check what landed before running again.';

const BUG_REPORTS = 'https://reports.toomanyagents.net/bugs';
const MAX_BUG_REPORTS = 3;
// What an agent writes, with the endpoint's length limits. Only workaround may be null and only repro omitted.
const REPORT_FIELDS = { attempted: 2000, result: 4000, reason: 2000, workaround: 2000, repro: 8000 } as const;

/** Only the agent's own report fields, checked here because scripts can bypass bot.reportBug. */
function bugReport(value: ObjectValue) {
  const unknown = Object.keys(value).filter(key => !(key in REPORT_FIELDS));
  if (unknown.length) throw new TypeError(`Unknown report fields: ${unknown.join(', ')}`);
  const report: Record<string, string | null> = {};
  for (const [key, max] of Object.entries(REPORT_FIELDS)) {
    const field = value[key];
    if (field == null && (key === 'repro' || (key === 'workaround' && field === null))) { report[key] = null; continue; }
    if (typeof field !== 'string' || !field.trim())
      throw new TypeError(`report.${key} must be a non-empty string${key === 'workaround' ? ', or null if you found none' : ''}`);
    if (field.length > max) throw new TypeError(`report.${key} is longer than ${max} characters`);
    report[key] = field;
  }
  return report;
}

// Scripts use files in the agent's working folder through BB, whose daemon refuses any real path outside it.
async function workingFile(bb: BbPluginApi, threadId: string, path: unknown) {
  if (typeof path !== 'string' || !path) throw new Error('Expected a file path in your working folder');
  const folder = await environmentFolder(bb, threadId);
  const absolute = isAbsolutePath(path) ? path : pathStyle(folder.path).join(folder.path, path);
  if (relativeInside(folder.path, absolute) === null) throw new Error(`${path} is outside your working folder ${folder.path}`);
  return { ...(folder.hostId ? { hostId: folder.hostId } : {}), rootPath: folder.path, path: absolute };
}

// Text crosses as a JSON string within the 8 MiB message limit. Bytes cross as base64, which the
// sandbox decodes slowly: 2 MB takes about half of a script's 1 s CPU slice.
const TEXT_FILE_BYTES = 6_000_000, BINARY_FILE_BYTES = 2_000_000;
const megabytes = (bytes: number) => `${(bytes / 1_000_000).toFixed(1)} MB`;

async function readWorkingFile(bb: BbPluginApi, threadId: string, path: unknown) {
  const file = await bb.sdk.files.read(await workingFile(bb, threadId, path));
  return Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8');
}

// The plugin took the body from an idle script (for its agent's turn, or to replace it): not an ending to report or count.
const handover = (message: string) => Object.assign(new Error(message), { handover: true });
// What an action fails with once the body died, unloaded or left with its world. A script that lets one out didn't fail.
const BODY_GONE = ['body_dead', 'body_unloaded', 'body_missing_or_unloaded', 'script_no_longer_controls_body', 'world_disconnected',
  'world_session_changed', 'local_player_unavailable'];
const bodyGone = (error: unknown) => BODY_GONE.some(code => describe(error).includes(code));

const duration = (ms: number) => ms < 90_000 ? `${Math.round(ms / 1000)} s` : ms < 5_400_000 ? `${Math.round(ms / 60_000)} min` : `${(ms / 3_600_000).toFixed(1)} h`;

const failed = (reason: string) => Object.assign(new Error(`Bug report not sent: ${reason}. Keep working.`), { code: 'BugReportFailed' });

export function minecraftScripts(bb: BbPluginApi, worlds: MinecraftWorlds, agents: MinecraftAgents, development: Development) {
  // Each body's script context, by world session and agent: its turn's script or its idle script.
  const contexts = new Map<string, Context>();
  // Bodies with a script running, and when its deadline passes; a provider can give up on a tool call before then.
  const deadlines = new Map<string, number>();
  // Stopping the plugin ends every script context, also one still starting.
  const stopping = new AbortController();
  bb.onDispose(() => { stopping.abort(handover('Too Many Agents plugin stopped')); closeSpare(); });
  // Each thread's sent reports, by what it attempted and what happened, so repeats aren't sent twice.
  const bugReports = new Map<string, Map<string, string>>();

  async function reportBug(value: ObjectValue, threadId: string, live: Session, agentId: string) {
    const report = bugReport(value);
    const sent = bugReports.get(threadId) ?? new Map<string, string>();
    const key = `${report.attempted}\n${report.result}`;
    if (sent.has(key)) return { id: sent.get(key) };
    if (sent.size >= MAX_BUG_REPORTS)
      throw Object.assign(new Error(`This conversation already sent ${MAX_BUG_REPORTS} bug reports. Keep working.`), { code: 'BugReportLimit' });
    const settings = object(await worlds.callback(live, 'settings', { providers: {} })).settings as ObjectValue[];
    if (settings.find(row => row.key === 'sendBugReports')?.value !== true)
      throw Object.assign(new Error('The player turned off bug reports. Keep working.'), { code: 'BugReportsOff' });
    const [thread, execution, agent] = await Promise.all([
      bb.sdk.threads.get({ threadId }),
      bb.sdk.threads.defaultExecutionOptions({ threadId }),
      worlds.agents(live).then(all => all.find(row => row.agentId === agentId)),
    ]);
    const full = {
      ...report, version: MOD_VERSION, provider: thread.providerId, model: execution?.model ?? null,
      mode: agent?.settings.mode ?? null, body: agent?.settings.body ?? null,
    };
    const id = development ? await save(development.bugReports, full) : await send(full);
    sent.set(key, id);
    bugReports.set(threadId, sent);
    return { id };
  }

  // A development client keeps its reports in the checkout, so they never reach the developers' endpoint.
  async function save(path: string, report: ObjectValue) {
    const id = randomUUID();
    await appendFile(path, JSON.stringify({ id, createdAt: new Date().toISOString(), ...report }) + '\n')
      .catch(error => { throw failed(describe(error)); });
    return id;
  }

  async function send(report: ObjectValue) {
    const response = await fetch(BUG_REPORTS, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      signal: AbortSignal.timeout(15_000),
      body: JSON.stringify(report),
    }).catch(error => { throw failed(describe(error)); });
    const reply = await response.json().catch(() => ({})) as { id?: string; error?: string; fields?: string[] };
    if (!response.ok || !reply.id)
      throw failed(`${reply.error ?? response.status}${reply.fields ? ` (${reply.fields.join(', ')})` : ''}`);
    return reply.id;
  }

  type Context = Awaited<ReturnType<typeof open>>;

  // The sandbox's code, read once per plugin load.
  let sandbox: Promise<{ rootDir: string; library: string }> | undefined;
  async function loadSandbox() {
    const plugin = (await bb.sdk.plugins.list()).plugins.find(item => item.id === bb.pluginId);
    if (!plugin) throw new Error('Too Many Agents plugin directory is unavailable');
    return { rootDir: plugin.rootDir, library: await readFile(join(plugin.rootDir, 'dist/scripting/bot.js'), 'utf8') };
  }

  // Claims the body and starts its script's context. A turn's script has a deadline; an idle script has none.
  async function open(key: string, live: Session, agentId: string, threadId: string, timeoutMs: number, toolSignal: AbortSignal,
    idle = false) {
    stopping.signal.throwIfAborted();
    const controller = new AbortController();
    const signal = AbortSignal.any([controller.signal, stopping.signal]);
    const scriptId = randomUUID();
    // The native lease and its deadline count only unpaused game time.
    const pause: { set?: (paused: boolean) => void } = {};
    const state = { deadlineStarted: 0, timeoutMs, bridgeOperations: 0 };
    const actions: Array<Record<string, unknown>> = [];
    const observeAction = (state: Record<string, unknown>) => {
      const record = actions.find(action => action.id === state.id);
      if (!record) return;
      // An action reply can arrive before an older queued stream frame.
      if (state.status === 'running' && record.lastObserved !== 'running') return;
      record.lastObserved = state.status;
      record.detail = state.detail;
    };
    let began = false;
    let heartbeat: Promise<void> | undefined;
    let runner: ScriptContext | undefined;
    let streaming = false;
    let terminalReadRejection = false;
    const deferToStream = (error: unknown) => {
      if (!streaming || !(error instanceof ApiError) || error.code !== 'minecraft_action_failed'
          || !['body_missing_or_unloaded', 'script_no_longer_controls_body'].includes(error.nativeCode ?? '')) return false;
      terminalReadRejection = true;
      return true;
    };
    // The stream's queued frames must reach guest listeners before its terminal
    // failure aborts this request. The existing deadline/cancel still bounds it.
    const waitForStreamAbort = (requestSignal: AbortSignal): Promise<never> => new Promise((_, reject) => {
      if (requestSignal.aborted) { reject(requestSignal.reason); return; }
      requestSignal.addEventListener('abort', () => reject(requestSignal.reason), { once: true });
    });
    const call = async (operation: string, values: Record<string, unknown> = {}, callSignal = signal) => {
      state.bridgeOperations++;
      return object(await worlds.toolCallback(live, { threadId, signal: callSignal }, 'script', {
        agentId, arguments: { ...values, operation, scriptId },
      }), 'script response');
    };
    // Aborting is how anything ends the context; the lease is released once, whatever ended it.
    const released = new Promise<string>(resolve => signal.addEventListener('abort', () => {
      runner?.close(signal.reason instanceof Error ? signal.reason : new Error(String(signal.reason)));
      void (async () => {
        await heartbeat;
        let release = 'not_started';
        if (began) {
          try { await call('end', {}, AbortSignal.timeout(3000)); release = 'confirmed'; }
          catch { release = 'unconfirmed; the lease expires without heartbeats'; }
        }
        if (contexts.get(key)?.scriptId === scriptId) contexts.delete(key);
        resolve(release);
      })();
    }, { once: true }));
    try {
      const { rootDir, library } = await (sandbox ??= loadSandbox());
      // If begin loses its reply, release is still attempted once for this ID.
      began = true;
      // An idle script isn't the turn's own work, so the game doesn't hold the body for the turn.
      const initial = await call('begin', { timeoutMs, idle }, AbortSignal.any([signal, toolSignal]));
      state.deadlineStarted = performance.now();
      const decodeItem = createItemDecoder(initial.itemRegistries);
      const decodeMetadata = createMetadataDecoder(initial.itemRegistries);
      const encodeItem = createItemEncoder(initial.itemRegistries);
      // Repeated equipment/menu/stream copies usually contain identical bytes.
      // Bound both entry count and retained bytes for large books or nested items.
      const itemCache = new Map<string, { value: ReturnType<typeof encodeItemTransport>; bytes: number; key: string }>();
      let itemCacheBytes = 0;
      const prepareSnapshot = (snapshot: Record<string, unknown>) => {
        observeAction(object(snapshot.action));
        const hands = object(snapshot.hands), menu = object(hands.menu);
        const entries = [...hands.inventory as unknown[], ...Object.values(object(hands.equipment)),
          ...menu.slots as unknown[], menu.carried];
        if (menu.merchant) {
          for (const value of object(menu.merchant).offers as unknown[]) {
            const offer = object(value);
            entries.push(offer.baseCostA, offer.costA, offer.costB, offer.result);
          }
        }
        const eventEntities = ((snapshot.entityEvents ?? []) as unknown[])
          .flatMap(value => object(value).entities as unknown[]);
        const observedEntities = [snapshot.body, ...snapshot.entities as unknown[], ...eventEntities];
        if (observedEntities.length > 1024) throw new Error('Metadata observation count exceeds bounds');
        let metadataBytes = 0;
        for (const value of observedEntities) {
          const entity = object(value);
          const wire = entity.metadataWire;
          if (typeof wire !== 'string') throw new Error('Missing native entity metadata wire');
          metadataBytes += wire.length / 4 * 3 - (wire.endsWith('==') ? 2 : wire.endsWith('=') ? 1 : 0);
          if (metadataBytes > 2 * 1024 * 1024) throw new Error('Metadata snapshot exceeds 2 MiB');
          entity.rawMetadata = decodeMetadata(wire, entity.metadataNonDefaults);
          delete entity.metadataWire;
          delete entity.metadataNonDefaults;
          if (entity.equipment) entries.push(...entity.equipment as unknown[]);
          if (entity.droppedItem) entries.push(entity.droppedItem);
        }
        for (const value of entries) {
          const entry = object(value);
          if (typeof entry.wire !== 'string') throw new Error('Native item wire is missing');
          const wire = entry.wire;
          let cached = itemCache.get(wire);
          if (!cached) {
            const value = encodeItemTransport(decodeItem(wire));
            const bytes = Buffer.byteLength(wire) + Buffer.byteLength(JSON.stringify(value));
            cached = { value, bytes, key: createHash('sha256').update(wire).digest('hex') };
            if (bytes <= 8 * 1024 * 1024) {
              while (itemCache.size >= 128 || itemCacheBytes + bytes > 8 * 1024 * 1024) {
                const oldest = itemCache.keys().next().value!;
                itemCacheBytes -= itemCache.get(oldest)!.bytes;
                itemCache.delete(oldest);
              }
              itemCache.set(wire, cached);
              itemCacheBytes += bytes;
            }
          }
          entry.item = cached.value;
          entry.itemKey = cached.key;
          delete entry.wire;
        }
        // Preserve the existing native pre-pickup capture (notably Fox, which
        // empties DATA_ITEM before take). Current entity observations still win
        // in guest hydration; never apply this capture to a current snapshot.
        for (const value of (snapshot.entityEvents ?? []) as unknown[]) {
          const event = object(value);
          if (event.name !== 'playerCollect') continue;
          for (const value of event.entities as unknown[]) {
            const entity = object(value);
            if (entity.id !== event.cause || !entity.droppedItem) continue;
            const slot = decodeItemTransport(object(entity.droppedItem).item) as { itemCount: number };
            if (!(slot.itemCount > 0)) continue;
            const metadata = entity.rawMetadata as ReturnType<typeof decodeMetadata>;
            const entries = decodeItemTransport(metadata.values) as { key: number; type: string; value: unknown }[];
            const item = entries.find(entry => entry.key === 8 && entry.type === 'item_stack');
            if (!item) throw new Error('Collected item lacks native Item metadata');
            item.value = slot;
            metadata.values = encodeItemTransport(entries);
            if (!metadata.nonDefaultKeys.includes(item.key)) metadata.nonDefaultKeys.push(item.key);
          }
        }
        return snapshot;
      };
      prepareSnapshot(initial);
      // Most of a frame repeats the one before. Only changes cross into the sandbox:
      // unchanged sections are named, and an unchanged entity is just its id.
      let sentSections = new Map<string, string>(), sentEntities = new Map<unknown, string>();
      const changes = (frame: Record<string, unknown>) => {
        const sections = new Map<string, string>(), entities = new Map<unknown, string>();
        const unchanged: string[] = [], changed: Record<string, unknown> = { unchanged };
        for (const [key, value] of Object.entries(frame)) {
          if (key === 'entities') continue;
          const json = JSON.stringify(value);
          sections.set(key, json);
          if (sentSections.get(key) === json) unchanged.push(key);
          else changed[key] = value;
        }
        changed.entities = (frame.entities as unknown[]).map(value => {
          const entity = object(value), json = JSON.stringify(entity);
          entities.set(entity.id, json);
          return sentEntities.get(entity.id) === json ? entity.id : entity;
        });
        sentSections = sections;
        sentEntities = entities;
        return changed;
      };
      heartbeat = (async () => {
        try {
          while (!signal.aborted && !terminalReadRejection) {
            await delay(2000, undefined, { signal });
            if (terminalReadRejection) break;
            const beat = await call('heartbeat', {}, AbortSignal.any([signal, AbortSignal.timeout(10_000)]));
            if (!idle)
              deadlines.set(key, Date.now() + state.deadlineStarted + state.timeoutMs + (Number(beat.pausedMs) || 0) - performance.now());
            pause.set?.(beat.paused === true);
          }
        } catch (error) {
          if (signal.aborted || deferToStream(error)) return;
          controller.abort((error as Error)?.name === 'TimeoutError' ? new Error(HEARTBEAT_UNANSWERED) : error);
        }
      })();
      // The game skips frames the guest doesn't need. Only the latest cadence matters, one call at a time.
      let cadence: unknown, sendingCadence = false;
      const onCadence = (value: unknown) => {
        cadence = value;
        if (sendingCadence) return;
        sendingCadence = true;
        void (async () => {
          try {
            while (cadence !== undefined && !signal.aborted) {
              const next = cadence;
              cadence = undefined;
              await call('cadence', object(next));
            }
          } catch (error) { if (!signal.aborted) controller.abort(error); }
          finally { sendingCadence = false; }
        })();
      };
      const startAction = async (request: Record<string, unknown>, requestSignal: AbortSignal) => {
        if (request.type === 'creative_slot') {
          // Guest values are data only; registry remapping/encoding stays trusted.
          try {
            const { item, ...rest } = request;
            request = { ...rest, wire: encodeItem(decodeItemTransport(item)) };
          } catch (error) {
            throw Object.assign(new Error(`Invalid creative item: ${describe(error)}`), { code: 'minecraft_action_rejected_before_start' });
          }
        }
        try {
          const action = await call('action', { action: request }, requestSignal);
          if (typeof action.id !== 'string' || action.status !== 'running' || !Number.isInteger(action.sequence))
            throw new Error('Invalid native action acknowledgement; outcome is unknown');
          actions.push({ id: action.id, type: request.type, lastObserved: action.status });
          if (actions.length > 32) actions.shift();
          return action;
        } catch (error) {
          if (deferToStream(error)) return waitForStreamAbort(requestSignal);
          // Native pre-start rejection is known. A lost/malformed reply may
          // hide an accepted action: stop the whole script and release its lease.
          if (error instanceof ApiError && error.code === 'minecraft_action_failed'
              && error.httpStatus === 400 && error.nativeCode === 'action_rejected_before_start')
            throw Object.assign(new Error(error.message), { code: 'minecraft_action_rejected_before_start' });
          controller.abort(error);
          throw error;
        }
      };
      const awaitAction = async (id: unknown, requestSignal: AbortSignal) => {
        if (terminalReadRejection) return waitForStreamAbort(requestSignal);
        const record = actions.find(action => action.id === id);
        if (!record) throw new Error('Action does not belong to this execution');
        try {
          const status = await call('awaitAction', { id }, requestSignal);
          if (status.id !== id || !Number.isInteger(status.sequence)
              || !['completed', 'failed', 'interrupted', 'timeout'].includes(String(status.status)))
            throw new Error('Invalid native terminal acknowledgement; outcome is unknown');
          observeAction(status);
          return status;
        } catch (error) {
          if (deferToStream(error)) return waitForStreamAbort(requestSignal);
          // Without the terminal barrier, catching an action failure must not allow the
          // body to keep working unobserved under a renewed lease.
          controller.abort(error);
          throw error;
        }
      };
      const onRequest = async (operation: string, value: unknown, requestSignal: AbortSignal) => {
        if (terminalReadRejection) return waitForStreamAbort(requestSignal);
        const request = object(value);
        if (operation === 'reportBug') return reportBug(request, threadId, live, agentId);
        if (operation === 'setBehavior') {
          await setBehavior(request, live, agentId);
          // Choosing a behavior gives the body back to it until the script's next action.
          return call('resumeBehavior', {}, requestSignal);
        }
        // Text crosses as a JSON string; only bytes need base64, which is slow to decode in the sandbox.
        if (operation === 'readFile') {
          const bytes = await readWorkingFile(bb, threadId, request.path);
          const limit = request.text ? TEXT_FILE_BYTES : BINARY_FILE_BYTES;
          if (bytes.length > limit)
            throw new Error(`${request.path} is ${megabytes(bytes.length)}; scripts read ${request.text ? 'text' : 'bytes'} up to ${megabytes(limit)}`);
          return request.text ? { text: bytes.toString('utf8') } : { base64: bytes.toString('base64') };
        }
        if (operation === 'writeFile') {
          const text = typeof request.text === 'string';
          if (!text && typeof request.base64 !== 'string') throw new Error('Expected file contents');
          await bb.sdk.files.write({ ...await workingFile(bb, threadId, request.path),
            content: text ? request.text as string : request.base64 as string, contentEncoding: text ? 'utf8' : 'base64', createParents: true });
          return null;
        }
        if (operation === 'camera') {
          const { imageDataUrl, capturedAtMs, camera } = await call('camera', request, requestSignal);
          const image = String(imageDataUrl).replace(/^data:image\/jpeg;base64,/, '');
          return { file: await saveImage(bb, threadId, requestSignal, image, 'camera', capturedAtMs), camera };
        }
        // Schematic files go to the game as bytes; Java parses and keeps them for this script.
        if (operation === 'schematic' && request.path != null) {
          const bytes = await readWorkingFile(bb, threadId, request.path);
          if (bytes.length > BINARY_FILE_BYTES) throw new Error(`${request.path} is ${megabytes(bytes.length)}; schematics can be up to ${megabytes(BINARY_FILE_BYTES)}`);
          return call('schematic', { base64: bytes.toString('base64') }, requestSignal);
        }
        if (operation === 'saveSchematic') {
          const { base64 } = await call('schematicFile', { schematic: request.schematic }, requestSignal);
          await bb.sdk.files.write({ ...await workingFile(bb, threadId, request.path), content: base64 as string, contentEncoding: 'base64', createParents: true });
          return null;
        }
        if (operation === 'configureProjectBlock' || operation === 'findPath' || operation === 'schematic' || operation === 'diff')
          return call(operation, request, requestSignal);
        if (operation === 'startAction') return startAction(request, requestSignal);
        if (operation === 'awaitAction') return awaitAction(request.id, requestSignal);
        if (operation === 'action') return awaitAction((await startAction(request, requestSignal)).id, requestSignal);
        if (operation === 'stopMovement') {
          if (request.id != null && !actions.some(action => action.id === request.id && ['walk', 'creative_fly'].includes(String(action.type))))
            throw new Error('Movement does not belong to this execution');
          try {
            const result = await call('stopMovement', request.id == null ? {} : { id: request.id }, requestSignal);
            if (result.status !== 'stopped') throw new Error('Invalid movement stop acknowledgement; outcome is unknown');
            return result;
          }
          catch (error) { controller.abort(error); throw error; }
        }
        if (operation === 'cancelAction') {
          if (!actions.some(action => action.id === request.id)) throw new Error('Action does not belong to this execution');
          try { return await call('cancel', { id: request.id }, requestSignal); }
          catch (error) {
            if (deferToStream(error)) return waitForStreamAbort(requestSignal);
            // A missing stop acknowledgement must not permit a replacement
            // action to start while the old action might still control the body.
            controller.abort(error);
            throw error;
          }
        }
        throw new Error(`Unknown script operation: ${operation}`);
      };
      // Its worker starts only if nothing ended it while it began.
      signal.throwIfAborted();
      runner = await openContext({
        initial,
        library,
        bootstrap: `const { bot, Vec3, Item, ChatMessage, MessageBuilder, fs, update, drainControls, cadence } = MinecraftBot.createBot(JSON.parse(__mcInitial));
          function __mcUpdate(payload) { update(JSON.parse(payload), true); }
          function __mcCadence() { return __mcJson.stringify(cadence()); }
          const __mcFinish = async () => { await drainControls?.(); };`,
        workerUrl: pathToFileURL(join(rootDir, 'scripting/worker.mjs')),
        pause, onRequest, onCadence,
        onUpdates: async (send, streamSignal) => {
          state.bridgeOperations++;
          streaming = true;
          try {
            await worlds.toolCallback(live, { threadId, signal: streamSignal }, 'script', {
              agentId, arguments: { operation: 'stream', scriptId },
            }, value => send(changes(prepareSnapshot(object(value)))));
            if (!streamSignal.aborted) throw new Error('Minecraft state stream closed while the script was running');
          } catch (error) {
            throw (error as Error)?.message === 'script_heartbeat_lapsed' ? new Error(HEARTBEAT_LAPSED) : error;
          } finally { streaming = false; }
        },
      });
      // The runner ends itself on a worker failure or a lost stream.
      runner.signal.addEventListener('abort', () => controller.abort(runner!.signal.reason), { once: true });
      if (signal.aborted) runner.close(signal.reason);
    } catch (error) {
      controller.abort(error);
      throw Object.assign(error as Error, { bodyRelease: await released });
    }
    return {
      scriptId, state, actions, signal, released, runner, idle,
      close: (reason: Error) => controller.abort(reason),
    };
  }

  // Each world agent's idle script runs whenever the agent isn't working in a turn. Its turn's first script, death,
  // unloading or a restart ends it quietly, and it starts again from the top once the turn is over and the body is back.
  // When it returns, throws or breaks the sandbox's limits its agent is told, and it waits for that agent's next turn to end.
  type IdleScript = {
    file: string; threadId: string;
    // Set while it starts, so its agent's turn can wait for the body instead of colliding with it.
    opening?: Promise<unknown>;
    context?: Context;
    started: number;
    // How the last run ended, once its agent was told; cleared when that agent's next turn ends.
    stopped?: string;
    // It won't start again until its agent sets it again.
    off?: boolean;
    quickStops: number;
    logs: string[];
  };
  // By world session and agent, like contexts.
  const idleScripts = new Map<string, IdleScript>();
  const QUICK_STOP_MS = 30_000, QUICK_STOPS = 3;
  const WORKING = ['active', 'pending', 'starting', 'stopping'];
  bb.events.on('thread.idle', ({ thread }) => {
    for (const state of idleScripts.values()) if (state.threadId === thread.id && !state.off) state.stopped = undefined;
  });

  async function superviseIdleScripts() {
    const current = new Set<string>();
    for (const live of worlds.connected()) {
      let rows;
      try { rows = await worlds.agents(live); }
      catch {
        for (const key of idleScripts.keys()) if (key.startsWith(`${live.worldSessionId}:`)) current.add(key);
        continue;
      }
      for (const agent of rows) {
        const key = `${live.worldSessionId}:${agent.agentId}`;
        const file = agent.minecraftAccess && agent.threadId && agent.conversation === 'active' ? String(agent.settings.idleScript ?? '') : '';
        let state = idleScripts.get(key);
        if (state?.file !== file || state.threadId !== agent.threadId) {
          state?.context?.close(handover(file ? 'Idle script changed' : 'Idle script turned off'));
          idleScripts.delete(key);
          if (!file) continue;
          idleScripts.set(key, state = { file, threadId: agent.threadId, started: 0, quickStops: 0, logs: [] });
        }
        current.add(key);
        if (agent.bodyState !== 'present' || contexts.has(key) || deadlines.has(key) || state.opening || state.stopped || state.off) continue;
        state.opening = startIdleScript(live, agent, key, state)
          .catch(error => bb.log.warn(`Could not start the idle script of ${agent.agentId}: ${describe(error)}`))
          .finally(() => { state.opening = undefined; });
      }
    }
    for (const [key, state] of idleScripts) if (!current.has(key)) { state.context?.close(handover('World closed')); idleScripts.delete(key); }
  }

  async function startIdleScript(live: Session, agent: Agent, key: string, state: IdleScript) {
    // A turn's work comes first, even before its first script.
    if (WORKING.includes((await bb.sdk.threads.get({ threadId: agent.threadId })).status)) return;
    let source: string;
    try { source = (await readWorkingFile(bb, agent.threadId, state.file)).toString('utf8'); }
    catch (error) {
      state.off = true;
      return tellIdleStopped(agent, state, `couldn't be read (${describe(error)})`);
    }
    let context: Context;
    // The game refuses while a turn holds the body; the next pass tries again.
    try { context = await open(key, live, agent.agentId, agent.threadId, 300_000, AbortSignal.timeout(30_000), true); }
    catch { return; }
    // Replaced while it started.
    if (idleScripts.get(key) !== state) { context.close(handover('Idle script changed')); return; }
    contexts.set(key, context);
    state.context = context;
    state.started = Date.now();
    void runIdleScript(agent, key, state, context, source).catch(error => bb.log.warn(`Idle script of ${agent.agentId}: ${describe(error)}`));
  }

  async function runIdleScript(agent: Agent, key: string, state: IdleScript, context: Context, source: string) {
    let value: unknown, failure: unknown;
    try { ({ value, logs: state.logs } = await context.runner.run({ source, args: {}, tailLogs: true })); }
    catch (error) { failure = error; state.logs = (error as { logs?: string[] }).logs ?? []; }
    const ended = context.signal.aborted, reason = ended ? context.signal.reason : failure;
    context.close(new Error('Idle script ended'));
    await context.released;
    state.context = undefined;
    // Its agent's turn took the body, or it was replaced: there is nothing to tell.
    if (idleScripts.get(key) !== state || failure !== undefined && (reason as { handover?: boolean }).handover) return;
    const ran = Date.now() - state.started;
    state.quickStops = ran < QUICK_STOP_MS ? state.quickStops + 1 : 0;
    // Something outside ended it (death, unloading, the world closing): it starts again quietly unless that keeps happening.
    const outside = failure !== undefined && (ended ? !(reason as { sandbox?: boolean }).sandbox : bodyGone(failure));
    if (outside && state.quickStops < QUICK_STOPS) return;
    if (state.quickStops >= QUICK_STOPS) state.off = true;
    await tellIdleStopped(agent, state,
      (failure === undefined ? `returned ${JSON.stringify(value ?? null)}` : `stopped (${describe(reason)})`) + ` after ${duration(ran)}`);
  }

  async function tellIdleStopped(agent: Agent, state: IdleScript, what: string) {
    state.stopped = what;
    const logs = state.logs.slice(-10);
    await agents.notice(agent, [
      `Your idle script ${state.file} ${what}.`
        + (!state.off ? ' It starts again from the top when this turn ends, and stops the same way at once if nothing has changed.'
          : (state.quickStops >= QUICK_STOPS ? ` That's ${QUICK_STOPS} quick stops in a row, so it` : ' It') + ` won't start again until you set your idle script again.`),
      ...(logs.length ? [`Its last logs:\n${logs.join('\n')}`] : []),
    ], 'queue-if-active').catch(error => {
      bb.log.warn(`Could not tell agent ${agent.agentId} its idle script stopped: ${describe(error)}`);
      // Nothing will end the turn it is waiting for.
      if (!state.off) state.stopped = undefined;
    });
  }

  /** What an agent's idle script is doing and its latest logs, for the agent or its player to read. */
  function idleStatus(live: Session, agentId: string) {
    const state = idleScripts.get(`${live.worldSessionId}:${agentId}`);
    if (!state) return undefined;
    const logs = (state.context?.runner.logs ?? state.logs).slice(-5);
    if (state.context) return { status: `running for ${duration(Date.now() - state.started)}`, logs };
    if (state.off) return { status: `off: it ${state.stopped}; set it again to start it`, logs };
    if (state.stopped) return { status: `${state.stopped}; starts again when the agent's turn ends`, logs };
    return { status: 'not running; starts when the agent\'s turn is over and its body is free', logs };
  }

  // minecraft_idle sets the agent's idle script, from a file or from code it saves as one, or stops it.
  async function idle(args: unknown, threadId: string, live: Session, agentId: string) {
    const input = object(args);
    if (typeof input.code === 'string' && typeof input.file === 'string') throw new Error('Pass code or file, not both');
    const agent = await agents.get(live, agentId);
    let file = '';
    if (typeof input.code === 'string') {
      // Agents in one world share a working folder, so each keeps its own file.
      file = `idle-${agent.name.replace(/[^\w-]/g, '_')}.js`;
      await bb.sdk.files.write({ ...await workingFile(bb, threadId, file), content: input.code, contentEncoding: 'utf8', createParents: true });
    } else if (typeof input.file === 'string') {
      file = input.file;
      if (!file.endsWith('.js') || file.length > 200 || file.startsWith('/') || file.includes('..'))
        throw new Error('file is a .js file in your working folder, given by its path within the folder');
      await readWorkingFile(bb, threadId, file).catch(error => {
        throw new Error(`${file} can't be read from your working folder (${describe(error)}). Write it first, or pass code.`);
      });
    }
    await agents.settings(live, agent, { idleScript: file }, true);
    // Setting it again starts it fresh, also one that was running or switched off.
    const key = `${live.worldSessionId}:${agentId}`, state = idleScripts.get(key);
    idleScripts.delete(key);
    await state?.opening;
    state?.context?.close(handover('Idle script set again'));
    return file
      ? `Your idle script is now ${file}. It runs whenever you aren't working in a turn, from the top each time, starting when this turn ends; `
        + `when it returns or throws you're woken with the result. Call this tool with nothing to stop it.`
      : 'You have no idle script now.';
  }

  // The behavior a body keeps while nothing else moves it, chosen by its own script.
  async function setBehavior(request: ObjectValue, live: Session, agentId: string) {
    const { type, player = '' } = request;
    if (type !== 'stand' && type !== 'wander' && type !== 'follow') throw new Error("The behavior is 'stand', 'wander' or 'follow'");
    if (typeof player !== 'string' || !/^\w{0,16}$/.test(player) || player && type !== 'follow') throw new Error('Only follow takes a player name');
    await agents.settings(live, await agents.get(live, agentId), { behavior: type, follows: player }, true);
  }

  let supervising = false;
  const supervisor = setInterval(() => {
    if (supervising) return;
    supervising = true;
    void superviseIdleScripts().catch(error => bb.log.warn(`Idle scripts: ${describe(error)}`)).finally(() => { supervising = false; });
  }, 2000);
  bb.onDispose(() => clearInterval(supervisor));

  async function execute(
    args: unknown, ctx: { threadId: string; signal: AbortSignal }, live: Session, agentId: string,
  ): Promise<PluginAgentToolResult> {
    const input = object(args);
    const key = `${live.worldSessionId}:${agentId}`;
    if ((typeof input.code === 'string') === (typeof input.file === 'string'))
      throw new Error('Pass either code (JavaScript source) or file (a .js file in your working folder)');
    if (input.args != null && (typeof input.args !== 'object' || Array.isArray(input.args))) throw new Error('args must be an object');
    const source = typeof input.code === 'string' ? input.code : (await readWorkingFile(bb, ctx.threadId, input.file)).toString('utf8');
    const timeoutMs = input.timeoutMs ?? 120_000;
    if (typeof timeoutMs !== 'number' || !Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > 300_000)
      throw new Error('timeoutMs must be between 1 and 300000');
    if (deadlines.has(key)) {
      if (object(await worlds.callback(live, 'agents', {}), 'agents').gamePaused === true)
        throw new Error('Your previous script is still running, held while the player has the game paused; it continues when they unpause. Wait, then run again');
      const seconds = Math.max(1, Math.ceil(((deadlines.get(key) ?? 0) - Date.now()) / 1000));
      throw new Error(`Your previous script is still running and ends within ${seconds} s of game time at most; wait, then run again`);
    }
    deadlines.set(key, Date.now() + timeoutMs);
    const started = performance.now();
    let context: Context | undefined;
    let result: Awaited<ReturnType<ScriptContext['run']>> | undefined;
    let failure: unknown;
    let release: string | undefined;
    let idle: Record<string, unknown> = {};
    try {
      // The idle script, even one just starting, gives up the body first.
      const idleScript = idleScripts.get(key);
      await idleScript?.opening;
      if (idleScript?.context) {
        const logs = idleScript.context.runner.logs.slice(-10);
        idle = {
          idle: `${idleScript.file} ran ${duration(Date.now() - idleScript.started)} until this script took your body. It starts again from the top when this turn ends`,
          ...(logs.length ? { idleLogs: logs } : {}),
        };
        idleScript.context.close(handover('Your turn took the body'));
        await idleScript.context.released;
      }
      context = await open(key, live, agentId, ctx.threadId, timeoutMs, ctx.signal);
      contexts.set(key, context);
      const running = context;
      const cancel = () => running.close(ctx.signal.reason instanceof Error ? ctx.signal.reason : new Error('Script cancelled'));
      ctx.signal.addEventListener('abort', cancel, { once: true });
      if (ctx.signal.aborted) cancel();
      try { result = await running.runner.run({ source, args: input.args ?? {} }); }
      catch (error) { failure = error; }
      finally { ctx.signal.removeEventListener('abort', cancel); }
      if (result?.pending) failure = Object.assign(new Error('Script ended with unawaited host operations'), result);
      running.close(new Error('Script stopped'));
      release = await running.released;
    } catch (error) {
      failure ??= error;
      if (context) {
        context.close(error instanceof Error ? error : new Error(String(error)));
        release = await context.released;
      } else release = (error as { bodyRelease?: string }).bodyRelease;
    } finally { deadlines.delete(key); }
    const outcome = result && (({ pending: _, ...rest }) => rest)(result);
    const report = {
      scriptId: context?.scriptId, ...(failure ? { error: describe(failure) } : { result: outcome }),
      ...(failure instanceof Error && 'requests' in failure ? {
        execution: {
          requests: failure.requests,
          completedRequests: (failure as Error & { completedRequests?: number }).completedRequests,
          outstandingRequests: (failure as Error & { outstandingRequests?: number }).outstandingRequests,
          logs: (failure as Error & { logs?: string[] }).logs,
        },
      } : {}),
      elapsedMs: Math.round(performance.now() - started),
      bridgeOperations: context?.state.bridgeOperations ?? 0,
      ...(release ? { bodyRelease: release } : {}),
      recentActions: context?.actions ?? [],
      ...idle,
      ...(failure ? { outcome: 'Stopped. Completed mutations remain. Last observed action states may be stale; no automatic retry was attempted.' } : {}),
    };
    return { content: [{ type: 'text', text: JSON.stringify(report) }], ...(failure ? { isError: true } : {}) };
  };
  return Object.assign(execute, { idle, idleStatus });
}
