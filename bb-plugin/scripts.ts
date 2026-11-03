import { createHash, randomUUID } from 'node:crypto';
import { appendFile, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import type { BbPluginApi, PluginAgentToolResult } from '@get-bb/plugin-sdk';
import type { MinecraftWorlds } from './minecraft.js';
import { ApiError, object, describe, type ObjectValue, type Session } from './protocol.js';
import { MOD_VERSION, type Development } from './discovery.js';
import { runScript } from './scripting/runner.mjs';
import { environmentFolder } from './screens.js';
import { saveImage } from './images.js';
import { isAbsolutePath, pathStyle, relativeInside } from './paths.js';
import { createMetadataDecoder, createItemDecoder, createItemEncoder, encodeItemTransport, decodeItemTransport } from './scripting/item-wire.mjs';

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

const failed = (reason: string) => Object.assign(new Error(`Bug report not sent: ${reason}. Keep working.`), { code: 'BugReportFailed' });

export function minecraftScripts(bb: BbPluginApi, worlds: MinecraftWorlds, development: Development) {
  const running = new Map<string, AbortController>();
  // When each running script's deadline passes; a provider can give up on a tool call before then.
  const deadlines = new Map<string, number>();
  bb.onDispose(() => { for (const controller of running.values()) controller.abort(new Error('Too Many Agents plugin stopped')); });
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

  return async function execute(
    args: unknown, ctx: { threadId: string; signal: AbortSignal }, live: Session, agentId: string,
  ): Promise<PluginAgentToolResult> {
    const input = object(args);
    if ((typeof input.code === 'string') === (typeof input.file === 'string'))
      throw new Error('Pass either code (JavaScript source) or file (a .js file in your working folder)');
    if (input.args != null && (typeof input.args !== 'object' || Array.isArray(input.args))) throw new Error('args must be an object');
    const source = typeof input.code === 'string' ? input.code : (await readWorkingFile(bb, ctx.threadId, input.file)).toString('utf8');
    const timeoutMs = input.timeoutMs ?? 120_000;
    if (typeof timeoutMs !== 'number' || !Number.isInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > 300_000)
      throw new Error('timeoutMs must be between 1 and 300000');
    const key = `${live.worldSessionId}:${agentId}`;
    if (running.has(key)) {
      if (object(await worlds.callback(live, 'agents', {}), 'agents').gamePaused === true)
        throw new Error('Your previous script is still running, held while the player has the game paused; it continues when they unpause. Wait, then run again');
      const seconds = Math.max(1, Math.ceil(((deadlines.get(key) ?? 0) - Date.now()) / 1000));
      throw new Error(`Your previous script is still running and ends within ${seconds} s of game time at most; wait, then run again`);
    }
    if (running.size >= 4) throw new Error('The script runner is full; try again shortly');
    const controller = new AbortController();
    running.set(key, controller);
    const signal = AbortSignal.any([ctx.signal, controller.signal]);
    const scriptId = randomUUID();
    const started = performance.now();
    // The native lease and its deadline count only unpaused game time.
    const pause: { set?: (paused: boolean) => void } = {};
    const actions: Array<Record<string, unknown>> = [];
    const observeAction = (state: Record<string, unknown>) => {
      const record = actions.find(action => action.id === state.id);
      if (!record) return;
      // An action reply can arrive before an older queued stream frame.
      if (state.status === 'running' && record.lastObserved !== 'running') return;
      record.lastObserved = state.status;
      record.detail = state.detail;
    };
    let bridgeOperations = 0;
    let began = false;
    let heartbeat: Promise<void> | undefined;
    let result: unknown;
    let failure: unknown;
    let release = 'not_started';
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
      bridgeOperations++;
      return object(await worlds.toolCallback(live, { threadId: ctx.threadId, signal: callSignal }, 'script', {
        agentId, arguments: { ...values, operation, scriptId },
      }), 'script response');
    };
    try {
      const plugin = (await bb.sdk.plugins.list()).plugins.find(item => item.id === bb.pluginId);
      if (!plugin) throw new Error('Too Many Agents plugin directory is unavailable');
      const bootstrap = await readFile(join(plugin.rootDir, 'dist/scripting/bot.js'), 'utf8');
      // If begin loses its reply, release is still attempted once for this ID.
      began = true;
      const initial = await call('begin', { timeoutMs });
      const deadlineStarted = performance.now();
      deadlines.set(key, Date.now() + timeoutMs);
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
      heartbeat = (async () => {
        try {
          while (!signal.aborted && !terminalReadRejection) {
            await delay(2000, undefined, { signal });
            if (terminalReadRejection) break;
            const beat = await call('heartbeat', {}, AbortSignal.any([signal, AbortSignal.timeout(10_000)]));
            deadlines.set(key, Date.now() + deadlineStarted + timeoutMs + (Number(beat.pausedMs) || 0) - performance.now());
            pause.set?.(beat.paused === true);
          }
        } catch (error) { if (!signal.aborted && !deferToStream(error)) controller.abort(error); }
      })();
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
        if (operation === 'reportBug') return reportBug(request, ctx.threadId, live, agentId);
        // Text crosses as a JSON string; only bytes need base64, which is slow to decode in the sandbox.
        if (operation === 'readFile') {
          const bytes = await readWorkingFile(bb, ctx.threadId, request.path);
          const limit = request.text ? TEXT_FILE_BYTES : BINARY_FILE_BYTES;
          if (bytes.length > limit)
            throw new Error(`${request.path} is ${megabytes(bytes.length)}; scripts read ${request.text ? 'text' : 'bytes'} up to ${megabytes(limit)}`);
          return request.text ? { text: bytes.toString('utf8') } : { base64: bytes.toString('base64') };
        }
        if (operation === 'writeFile') {
          const text = typeof request.text === 'string';
          if (!text && typeof request.base64 !== 'string') throw new Error('Expected file contents');
          await bb.sdk.files.write({ ...await workingFile(bb, ctx.threadId, request.path),
            content: text ? request.text as string : request.base64 as string, contentEncoding: text ? 'utf8' : 'base64', createParents: true });
          return null;
        }
        if (operation === 'camera') {
          const { imageDataUrl, capturedAtMs, camera } = await call('camera', request, requestSignal);
          const image = String(imageDataUrl).replace(/^data:image\/jpeg;base64,/, '');
          return { file: await saveImage(bb, ctx.threadId, requestSignal, image, 'camera', capturedAtMs), camera };
        }
        // Schematic files go to the game as bytes; Java parses and keeps them for this script.
        if (operation === 'schematic' && request.path != null) {
          const bytes = await readWorkingFile(bb, ctx.threadId, request.path);
          if (bytes.length > BINARY_FILE_BYTES) throw new Error(`${request.path} is ${megabytes(bytes.length)}; schematics can be up to ${megabytes(BINARY_FILE_BYTES)}`);
          return call('schematic', { base64: bytes.toString('base64') }, requestSignal);
        }
        if (operation === 'saveSchematic') {
          const { base64 } = await call('schematicFile', { schematic: request.schematic }, requestSignal);
          await bb.sdk.files.write({ ...await workingFile(bb, ctx.threadId, request.path), content: base64 as string, contentEncoding: 'base64', createParents: true });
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
      result = await runScript({
        source, initial,
        bootstrap: `${bootstrap}\nconst { bot, Vec3, Item, ChatMessage, MessageBuilder, fs, update, drainControls } = MinecraftBot.createBot(JSON.parse(__mcInitial));
          const args = JSON.parse(${JSON.stringify(JSON.stringify(input.args ?? null))});
          function __mcUpdate(payload) { update(JSON.parse(payload), true); }
          async function __mcFinish() { await drainControls?.(); }`,
        workerUrl: pathToFileURL(join(plugin.rootDir, 'scripting/worker.mjs')),
        signal, pause, onRequest,
        onUpdates: async (send, streamSignal) => {
          bridgeOperations++;
          streaming = true;
          try {
            await worlds.toolCallback(live, { threadId: ctx.threadId, signal: streamSignal }, 'script', {
              agentId, arguments: { operation: 'stream', scriptId },
            }, value => send(prepareSnapshot(object(value))));
            if (!streamSignal.aborted) throw new Error('Minecraft state stream closed while the script was running');
          } finally { streaming = false; }
        },
      });
    } catch (error) { failure = error; }
    finally {
      controller.abort(new Error('Script stopped'));
      await heartbeat;
      if (began) {
        try { await call('end', {}, AbortSignal.timeout(3000)); release = 'confirmed'; }
        catch { release = 'unconfirmed; the lease expires without heartbeats'; }
      }
      running.delete(key);
      deadlines.delete(key);
    }
    const report = {
      scriptId, ...(failure ? { error: describe(failure) } : { result }),
      ...(failure instanceof Error && 'requests' in failure ? {
        execution: {
          requests: failure.requests,
          completedRequests: (failure as Error & { completedRequests?: number }).completedRequests,
          updates: (failure as Error & { updates?: number }).updates,
          outstandingRequests: (failure as Error & { outstandingRequests?: number }).outstandingRequests,
          logs: (failure as Error & { logs?: string[] }).logs,
        },
      } : {}),
      elapsedMs: Math.round(performance.now() - started), bridgeOperations,
      bodyRelease: release, recentActions: actions,
      ...(failure ? { outcome: 'Stopped. Completed mutations remain. Last observed action states may be stale; no automatic retry was attempted.' } : {}),
    };
    return { content: [{ type: 'text', text: JSON.stringify(report) }], ...(failure ? { isError: true } : {}) };
  };
}
