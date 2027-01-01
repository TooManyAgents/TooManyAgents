import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { join, posix } from 'node:path';
import { pathToFileURL } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import type { BbPluginApi, PluginAgentToolResult } from '@get-bb/plugin-sdk';
import type { MinecraftWorlds } from './minecraft.js';
import type { MinecraftAgents } from './agents.js';
import { ApiError, object, describe, working, type Agent, type ObjectValue, type Session } from './protocol.js';
import { closeSpare, openContext, type ScriptContext } from './scripting/runner.mjs';
import { environmentFolder } from './screens.js';
import { explain } from './notices.js';
import { saveImage } from './images.js';
import { hostPath, isAbsolutePath, pathStyle, relativeInside } from './paths.js';
import { encodeItemTransport, decodeItemTransport } from './scripting/item-transport.mjs';
import { createShapes } from './scripting/protocol-shapes.mjs';
import { flattenLoot } from './scripting/loot.mjs';

// The game ends a script whose runner it stops hearing from; say what that means to the agent reading the result.
const HEARTBEAT_LAPSED = 'Minecraft heard nothing from this script for 10 s and ended it, freeing your character. The game or its connection to BB was overloaded, '
  + 'often by many scripts running at once. Blocks placed before this remain; check what landed before running again.';

// The world stopped telling the script what happens, as when a host closes the world a guest's agent is in.
const STREAM_CLOSED = 'The connection to the world closed while this script was running, so look at the world before doing again what it may or may not have done.';

// Here the plugin gave up waiting on Minecraft rather than the game ending the script.
const HEARTBEAT_UNANSWERED = 'Minecraft didn\'t answer this script\'s heartbeat for 10 s, so the script was stopped. The game or its connection to BB was overloaded, '
  + 'often by many scripts running at once. Blocks placed before this remain; check what landed before running again.';

const KEEP_PLAYING = 'Your turn ended, and your character is standing idle. If there is more to do - what you were working on, what you said you would do next, '
  + 'or the next thing worth doing when no one has given you a job - carry on with it now. An unanswered question is no reason to wait when you can decide for yourself. '
  + 'If the rest has to wait or should go on without you, leave it to an idle script: it can wait, or keep your character working, and return to wake you when there is something for you. '
  + 'If nothing is left to do now - you were told to stop, already finished the job you were given, or truly cannot go on without an answer from the player who spawned you - '
  + 'reply with only the word done: you have already said what there was to say, and it is not shown again. '
  + 'If you do carry on, end with your usual reply to your player and never add done to it.';
const WORLD_BACK = 'The Minecraft world is connected again. Your last script may have been cut off partway: check where you are and what you hold, '
  + 'then carry on with what you were doing.';
// Scripts use files in the agent's working folder, or its extra folders, through BB, whose daemon refuses any real path
// outside the one it names. A relative path is in the working folder.
async function workingFile(bb: BbPluginApi, threadId: string, path: unknown) {
  if (typeof path !== 'string' || !path) throw new Error('Expected a file path in your working folder');
  const folder = await environmentFolder(bb, threadId);
  const given = hostPath(folder.path, path);
  const absolute = isAbsolutePath(given) ? given : pathStyle(folder.path).join(folder.path, given);
  const root = [folder.path, ...folder.folders].find((root) => relativeInside(root, absolute) !== null);
  if (!root) throw new Error(`${path} is outside your working folder ${folder.path}${folder.folders.length ? ` and your extra folders ${folder.folders.join(', ')}` : ''}`);
  return { ...(folder.hostId ? { hostId: folder.hostId } : {}), rootPath: root, path: absolute };
}

// Text crosses as a JSON string within the 8 MiB message limit. Bytes cross as base64, which the
// sandbox decodes slowly: 2 MB takes about half of a script's 1 s CPU slice.
const TEXT_FILE_BYTES = 6_000_000, BINARY_FILE_BYTES = 2_000_000;
const megabytes = (bytes: number) => `${(bytes / 1_000_000).toFixed(1)} MB`;

async function readWorkingFile(bb: BbPluginApi, threadId: string, path: unknown) {
  const file = await bb.sdk.files.read(await workingFile(bb, threadId, path));
  return Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8');
}

// What a script imports from the working folder is read before it starts, since the sandbox can't wait on a read.
// Only an import written as a quoted relative path is found; one whose file isn't there is left for the import to report.
// Modules are named by their path in the folder, and file is the script's own, which its imports start from.
const IMPORTS = /\bimport\s*\(\s*(['"])(\.{1,2}\/[^'"]+)\1\s*\)|\b(?:import|export)\b[^'"();]*?\bfrom\s*(['"])(\.{1,2}\/[^'"]+)\3|\bimport\s*(['"])(\.{1,2}\/[^'"]+)\5/g;
const MODULE_FILES = 100, MODULE_BYTES = 4_000_000;
type ScriptImports = Awaited<ReturnType<typeof scriptModules>>;

async function scriptModules(bb: BbPluginApi, threadId: string, source: string, file: string) {
  // On Windows an agent may name its file with backslashes, which imports, resolved with forward slashes, would read as part of its name.
  const dir = posix.dirname((file || './script.js').replaceAll('\\', '/'));
  const modules: Record<string, string> = {}, tried = new Set<string>();
  let bytes = 0;
  for (const queue: [string, string][] = [[dir, source]]; queue.length;) {
    const [from, text] = queue.shift()!;
    for (const match of text.matchAll(IMPORTS)) {
      const name = posix.normalize(posix.join(from, match[2] ?? match[4] ?? match[6]));
      if (tried.has(name) || tried.size >= MODULE_FILES) continue;
      tried.add(name);
      let content: string;
      try { content = (await readWorkingFile(bb, threadId, name)).toString('utf8'); } catch { continue; }
      if ((bytes += Buffer.byteLength(content)) > MODULE_BYTES) throw new Error(`The files your script imports come to more than ${megabytes(MODULE_BYTES)}`);
      modules[name] = content;
      queue.push([posix.dirname(name), content]);
    }
  }
  return { dir, modules };
}

// Code an agent passes as its idle script is its own: it's kept in its thread's storage, out of the shared working folder.
const OWN_IDLE = /^idle-[\w-]+\.js$/;

async function ownIdleFile(bb: BbPluginApi, threadId: string, file: string) {
  const storage = await bb.sdk.threads.storageLocation({ threadId });
  return { hostId: storage.hostId, rootPath: storage.storageRootPath, path: pathStyle(storage.storageRootPath).join(storage.storageRootPath, file) };
}

// An idle script's source: the agent's own code from its thread storage, else a file in its working folder.
async function readIdleScript(bb: BbPluginApi, threadId: string, file: string) {
  if (!OWN_IDLE.test(file)) return readWorkingFile(bb, threadId, file);
  const own = await bb.sdk.files.read(await ownIdleFile(bb, threadId, file));
  return Buffer.from(own.content, own.contentEncoding === 'base64' ? 'base64' : 'utf8');
}

// A pack crosses to the game as its files: text as text, everything else (structures, images) as base64.
// The same extensions as the game's Packs.TEXT.
const PACK_TEXT = /\.(json|mcfunction|mcmeta|js|txt|lang|md|snbt|toml|cfg|properties|yml|yaml|csv)$/i;
// It goes in parts, each well within the game's 4 MiB request and brief on its server thread: about 2 MB of
// content and 200 files. A file larger than that goes in base64 pieces of 1.5 MB.
const PART_BYTES = 2_000_000, PART_FILES = 200, PIECE_BYTES = 1_500_000;
type PackFile = { path: string; text: string } | { path: string; base64: string };

// The game's Packs.validName, the same rule: a folder name on every system, never a zip the game would read instead.
function packName(name: unknown) {
  if (typeof name === 'string' && /^[a-z0-9][a-z0-9_.-]{0,63}$/.test(name) && !name.endsWith('.') && !name.endsWith('.zip')
    && !/^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\..*)?$/.test(name)) return name;
  throw new Error(`${JSON.stringify(name)} can't name a pack: use 1 to 64 of a-z, 0-9, _, - and ., starting with a letter or digit,`
    + ' not ending in . or .zip, and not a name Windows keeps for itself, like con or nul');
}

// A pack call holds the game's server thread through its checks and reload, so any script's heartbeats and cadence
// calls may time out or fail meanwhile, and just after: the game doesn't count that time against them. Every
// script's timers stand still meanwhile, as when the game is paused.
let packCalls = 0, packCallEnded = 0;
const packHolding = () => packCalls > 0 || Date.now() - packCallEnded < 10_000;
const packHolds = new Set<(held: boolean) => void>();

// BB lists folders by machine, the local one too.
async function machine(bb: BbPluginApi, file: { hostId?: string }) {
  const hostId = file.hostId ?? (await bb.sdk.system.config()).primaryHostId;
  if (!hostId) throw new Error("BB's local host is unavailable");
  return hostId;
}

// Sends every file under a folder in the working folder to the game in parts, as one upload; returns the pack's name
// and the upload its apply names. Hidden names are left out.
async function sendPack(bb: BbPluginApi, threadId: string, folder: unknown, name: unknown, put: (values: Record<string, unknown>) => Promise<Record<string, unknown>>) {
  const root = await workingFile(bb, threadId, folder);
  const style = pathStyle(root.path);
  const pack = packName(name ?? style.basename(root.path));
  const hostId = await machine(bb, root);
  // Every file, node_modules and the like too: BB skips those unless told which names to skip.
  const listing = await bb.sdk.files.listPaths({
    hostId, path: root.path, includeFiles: true, includeDirectories: false, includeHidden: false, excludeNames: [], limit: 10_000,
  }).catch(error => { throw new Error(`${folder} isn't a folder in your working folder (${describe(error)})`); });
  if (listing.truncated) throw new Error(`${folder} has more than 10000 files`);
  const paths = listing.paths.map(entry => entry.path);
  if (!paths.length) throw new Error(`${folder} is empty or isn't a folder`);
  let upload: unknown, part: PackFile[] = [], size = 0;
  const send = async () => {
    upload = (await put({ action: 'put', name: pack, ...(upload ? { upload } : {}), files: part })).upload;
    part = [];
    size = 0;
  };
  const add = async (piece: PackFile, length: number) => {
    if (part.length && (size + length > PART_BYTES || part.length >= PART_FILES)) await send();
    part.push(piece);
    size += length;
  };
  // A few read at a time: the folder may be on another machine.
  for (let start = 0; start < paths.length; start += 16) {
    const batch = paths.slice(start, start + 16);
    const contents = await Promise.all(batch.map(async path => {
      const file = await bb.sdk.files.read({ ...root, path: style.join(root.path, ...path.split('/')) });
      return Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8');
    }));
    for (const [index, content] of contents.entries()) {
      const path = batch[index];
      // Text that isn't valid UTF-8 would be damaged as a string.
      const text = content.toString('utf8');
      const length = PACK_TEXT.test(path) && Buffer.from(text, 'utf8').equals(content) ? Buffer.byteLength(JSON.stringify(text)) : Infinity;
      if (length <= PART_BYTES) { await add({ path, text }, length); continue; }
      for (let at = 0; at === 0 || at < content.length; at += PIECE_BYTES) {
        const base64 = content.subarray(at, at + PIECE_BYTES).toString('base64');
        await add({ path, base64 }, base64.length);
      }
    }
  }
  await send();
  return { name: pack, upload };
}

// Files read from the game in parts (an installed pack, or assets), written into a folder in the working folder; with
// fresh, a new one. read asks for the part after next.
async function receiveFiles(bb: BbPluginApi, threadId: string, folder: unknown, fresh: boolean, read: (next: unknown) => Promise<Record<string, unknown>>) {
  const root = await workingFile(bb, threadId, folder);
  const hostId = await machine(bb, root);
  const existing = fresh && await bb.sdk.hosts.directory({ hostId, path: root.path }).catch(() => undefined);
  if (existing && existing.entries.length) throw new Error(`${folder} already has files; pull into a new folder, or remove this one first`);
  const written: string[] = [];
  const style = pathStyle(root.path);
  // A file comes whole or in pieces, each continuing the one before with the same path.
  let file: { path: string; pieces: Buffer[] } | undefined;
  // Written a few at a time: the folder may be on another machine.
  const writing = new Set<Promise<void>>();
  let failed: unknown;
  const write = async () => {
    if (!file) return;
    const { path, pieces } = file;
    const done: Promise<void> = bb.sdk.files.write({ ...root, path: style.join(root.path, ...path.split('/')), content: Buffer.concat(pieces).toString('base64'),
      contentEncoding: 'base64', createParents: true })
      .then(() => { written.push(`${String(folder).replace(/\/+$/, '')}/${path}`); }, error => { failed ??= error; })
      .finally(() => { writing.delete(done); });
    writing.add(done);
    if (writing.size >= 16) await Promise.race(writing);
    if (failed) throw failed;
  };
  let next: unknown;
  try {
    do {
      const reply = await read(next);
      for (const piece of reply.files as PackFile[]) {
        if (typeof piece.path !== 'string' || !piece.path || piece.path.startsWith('/') || /[\\:]/.test(piece.path)
          || piece.path.split('/').some(part => !part || part === '.' || part === '..'))
          throw new Error(`The game sent a file with a bad path: ${JSON.stringify(piece.path)}`);
        if (file?.path !== piece.path) { await write(); file = { path: piece.path, pieces: [] }; }
        file.pieces.push('text' in piece ? Buffer.from(piece.text, 'utf8') : Buffer.from(piece.base64, 'base64'));
      }
      next = reply.next;
    } while (next);
    await write();
  } finally {
    await Promise.all(writing);
  }
  if (failed) throw failed;
  return written.sort();
}

// The plugin took the body from an idle script (for its agent's turn, or to replace it): not an ending to report or count.
const handover = (message: string) => Object.assign(new Error(message), { handover: true });
// The game's codes for a body that died, unloaded or left with its world, and those of them where the world itself went.
// A script that ends for one of these didn't fail. They are read from the game's replies, never from what a script threw.
const WORLD_GONE = new Set(['world_disconnected', 'world_session_changed', 'local_player_unavailable']);
const CHARACTER_GONE = new Set(['character_dead', 'character_unloaded', 'character_missing_or_unloaded', 'script_no_longer_controls_character', ...WORLD_GONE]);
const goneCode = (error: unknown) => error instanceof ApiError
  ? [error.nativeCode, error.code].find(code => code !== undefined && CHARACTER_GONE.has(code)) : undefined;
export const WORLD_AWAY = "If you need the world to go on, end your turn now instead of waiting: you're told when it's open again.";
export const worldGone = (error: unknown) => WORLD_GONE.has(goneCode(error) ?? '');
// The game's word for a script it ended for its player's Stop, which reaches the game before the plugin hears of it:
// the code of its stream's end, or the message of a call it refused.
const interrupted = (error: unknown) => error instanceof ApiError && (error.nativeCode === 'interrupted' || error.message === explain('interrupted'));

// How long a call waits on its script: under BB's 5 minutes for any one tool call, which also stops the script.
const WAIT_MS = 4 * 60_000;
// Actions failing in a row before a script counts as stuck and its agent hears of it.
const FAILING = 3;
const duration = (ms: number) => ms < 90_000 ? `${Math.round(ms / 1000)} s` : ms < 5_400_000 ? `${Math.round(ms / 60_000)} min` : `${(ms / 3_600_000).toFixed(1)} h`;

// Projects a snapshot's items and entity metadata, as the game writes them, into the shapes scripts see, in place.
// Repeated equipment/menu/stream copies are usually the same stack: the game keys each by its contents.
// Bound both entry count and retained bytes for large books or nested items.
function snapshotDecoder(shapes: ReturnType<typeof createShapes>) {
  const itemCache = new Map<string, { value: ReturnType<typeof encodeItemTransport>; bytes: number }>();
  let itemCacheBytes = 0;
  return (snapshot: Record<string, unknown>) => {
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
    for (const value of observedEntities) {
      const entity = object(value);
      if (!Array.isArray(entity.metadata) || !Array.isArray(entity.metadataNonDefaults)) throw new Error('Missing native entity metadata');
      entity.rawMetadata = { values: encodeItemTransport(shapes.metadata(entity.metadata as never)), nonDefaultKeys: entity.metadataNonDefaults };
      delete entity.metadata;
      delete entity.metadataNonDefaults;
      if (entity.equipment) entries.push(...entity.equipment as unknown[]);
      if (entity.droppedItem) entries.push(entity.droppedItem);
    }
    for (const value of entries) {
      const entry = object(value);
      const stack = object(entry.stack);
      if (typeof stack.key !== 'string' && stack.count !== 0) throw new Error('Native item is missing');
      const key = typeof stack.key === 'string' ? stack.key : 'empty';
      let cached = itemCache.get(key);
      if (!cached) {
        const value = encodeItemTransport(shapes.slot(stack));
        const bytes = Buffer.byteLength(JSON.stringify(value));
        cached = { value, bytes };
        if (bytes <= 8 * 1024 * 1024) {
          while (itemCache.size >= 128 || itemCacheBytes + bytes > 8 * 1024 * 1024) {
            const oldest = itemCache.keys().next().value!;
            itemCacheBytes -= itemCache.get(oldest)!.bytes;
            itemCache.delete(oldest);
          }
          itemCache.set(key, cached);
          itemCacheBytes += bytes;
        }
      }
      delete entry.stack;
      entry.item = cached.value;
      entry.itemKey = key;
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
        const metadata = entity.rawMetadata as { values: ReturnType<typeof encodeItemTransport>; nonDefaultKeys: number[] };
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
}

// Each game's tables as the guest reads them, as JSON, by the fingerprint the game gives them: the last four.
const gameTables = new Map<string, Promise<string>>();
function tables(fingerprint: string, fetch: () => Promise<ObjectValue>) {
  let known = gameTables.get(fingerprint);
  if (!known) {
    known = fetch().then(({ blockLoot, entityLoot, ...game }) => JSON.stringify({ ...game,
      blockLootArray: flattenLoot(object(blockLoot), 'block'), entityLootArray: flattenLoot(object(entityLoot), 'entity') }));
    known.catch(() => gameTables.delete(fingerprint));
    gameTables.set(fingerprint, known);
    if (gameTables.size > 4) gameTables.delete(gameTables.keys().next().value!);
  }
  return known;
}

// Most of a frame repeats the one before. Only changes cross into the sandbox:
// unchanged sections are named, and an unchanged entity is just its id.
function frameChanges() {
  let sentSections = new Map<string, string>(), sentEntities = new Map<unknown, string>();
  return (frame: Record<string, unknown>) => {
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
}

export function minecraftScripts(bb: BbPluginApi, worlds: MinecraftWorlds, agents: MinecraftAgents) {
  // Each body's script context, by world session and agent: its turn's script or its idle script.
  const contexts = new Map<string, Context>();
  // A script minecraft_run started. It outlives the call that started it, and the turn.
  type Report = { body: Record<string, unknown>; failed: boolean; said: string; worldGone: boolean };
  type Run = {
    // Its file, or '' for code passed inline.
    file: string; agent: Agent; started: number;
    context?: Context;
    // Ends it, also while it is still starting.
    stop: AbortController;
    // Who stopped it, if it didn't end by itself.
    stopped?: 'player' | 'agent';
    // Returns the call waiting on it: its agent was sent a message, or one of its actions failed.
    wake?: (why: 'message' | 'failed') => void;
    // Its actions that failed, how many of those its agent has been shown, and how many failed in a row just now.
    failures: number; shown: number; failing: number;
    // Its agent was woken once because it kept failing.
    toldFailing?: boolean;
    // Resolves once its context is open; a look waits for that.
    opened: Promise<void>;
    // Its report, once it has ended and given the body back. Never rejects.
    done: Promise<Report>;
    report?: Report;
  };
  // Each body's script that is running, or has ended with its report not yet read, by world session and agent.
  const runs = new Map<string, Run>();
  const running = (key: string) => { const run = runs.get(key); return run && !run.report ? run : undefined; };
  agents.onMessage(threadId => { for (const run of runs.values()) if (run.agent.threadId === threadId) run.wake?.('message'); });
  // Stopping the plugin ends every script context, also one still starting.
  const stopping = new AbortController();
  bb.onDispose(() => { stopping.abort(handover('Too Many Agents plugin stopped')); closeSpare(); });

  /**
   * bot.agents(): the agents the world says this body can reach. This player's world agents get their BB threads; a
   * project agent's body isn't a teammate in the world. Other players' are on their own BB, so the world's view is all.
   */
  async function teammates(live: Session, bodies: ObjectValue) {
    const all = await worlds.agents(live);
    const byThread = new Map(all.map(agent => [agent.threadId, agent.agentId]));
    const mine = (bodies.agents as ObjectValue[]).flatMap(body => {
      const agent = body.mine ? all.find(row => row.agentId === body.id) : undefined;
      return agent?.minecraftAccess && agent.threadId && agent.conversation !== 'archived' ? [agent.threadId] : [];
    });
    // One read for all of them; a deleted thread is left out.
    const threads = new Map(mine.length
      ? (await bb.sdk.threads.list({ threadIds: mine, includeHidden: true, limit: mine.length })).map(thread => [thread.id, thread]) : []);
    const rows = (bodies.agents as ObjectValue[]).map(body => {
      const seen = { dimension: body.dimension, ...(body.position ? { position: body.position } : {}) };
      if (!body.mine) return [{ id: body.id, name: body.name, owner: body.owner, status: body.status, ...seen }];
      const agent = all.find(row => row.agentId === body.id);
      const thread = agent?.threadId ? threads.get(agent.threadId) : undefined;
      if (!agent || !thread || thread.archivedAt != null) return [];
      const busy = working(thread.status);
      const asking = !busy && thread.hasPendingInteraction;
      const parent = thread.parentThreadId ? byThread.get(thread.parentThreadId) : undefined;
      return [{
        id: agent.agentId, name: agent.name, owner: body.owner, threadId: agent.threadId,
        status: busy ? 'working' : asking ? 'waiting' : 'idle',
        task: thread.title ?? thread.titleFallback ?? '',
        ...(parent ? { parent } : {}),
        ...seen,
      }];
    });
    return rows.flat();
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
    let gamePaused = false;
    const onHold = (held: boolean) => pause.set?.(held || gamePaused);
    packHolds.add(onHold);
    const state = { bridgeOperations: 0 };
    const actions: Array<Record<string, unknown>> = [];
    // How many breaks each action has reported so far.
    const brokeCounts = new Map<Record<string, unknown>, number>();
    // Tools that wore out and broke during its actions, in order.
    const broke: string[] = [];
    // The code the game gave once the body or its world was gone, from a refused call, the stream's end or an action's end.
    let gone: string | undefined;
    // The game ended it for its player's Stop.
    let stoppedByPlayer = false;
    // The world going outlasts the body's own end: only then is its agent told when the world is back.
    const lose = (code: string | undefined) => { if (code !== undefined && (gone === undefined || WORLD_GONE.has(code))) gone = code; };
    const observe = (error: unknown) => { lose(goneCode(error)); stoppedByPlayer ||= interrupted(error); };
    const observeAction = (state: Record<string, unknown>) => {
      const record = actions.find(action => action.id === state.id);
      if (!record) return;
      // A detail starts with its code, as in "character_dead: You died: ...".
      const code = typeof state.detail === 'string' ? state.detail.split(':')[0] : undefined;
      if (code !== undefined && CHARACTER_GONE.has(code)) lose(code);
      // An action is seen more than once; each break is counted once.
      // Frames can arrive out of order, so only a longer list has news.
      const counted = brokeCounts.get(record) ?? 0;
      if (Array.isArray(state.broke) && state.broke.length > counted) {
        broke.push(...state.broke.slice(counted).map(String));
        brokeCounts.set(record, state.broke.length);
      }
      // An action reply can arrive before an older queued stream frame.
      if (state.status === 'running' && record.lastObserved !== 'running') return;
      record.lastObserved = state.status;
      record.detail = state.detail;
    };
    let began = false;
    let framed: (() => void) | undefined;
    // Told how each awaited action ended.
    let onAction: ((status: string) => void) | undefined;
    let look = async (_source: string): Promise<{ value: unknown; logs: string[] }> => { throw new Error('The script has not started'); };
    let heartbeat: Promise<void> | undefined;
    let runner: ScriptContext | undefined;
    let streaming = false;
    let terminalReadRejection = false;
    const deferToStream = (error: unknown) => {
      if (!streaming || !(error instanceof ApiError) || error.code !== 'minecraft_action_failed'
          || !['character_dead', 'character_missing_or_unloaded', 'script_no_longer_controls_character'].includes(error.nativeCode ?? '')) return false;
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
      try {
        return object(await worlds.toolCallback(live, { threadId, signal: callSignal }, 'script', {
          agentId, arguments: { ...values, operation, scriptId },
        }), 'script response');
      } catch (error) { observe(error); throw error; }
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
        packHolds.delete(onHold);
        resolve(release);
      })();
    }, { once: true }));
    try {
      const { rootDir, library } = await (sandbox ??= loadSandbox());
      toolSignal.throwIfAborted();
      // If begin loses its reply, release is still attempted once for this ID.
      began = true;
      // An idle script isn't the turn's own work, so the game doesn't hold the body for the turn. A stop meanwhile waits
      // for begin's reply: a begin cut short could still take the body after the end that follows it.
      const initial = await call('begin', { timeoutMs, idle }, signal);
      toolSignal.throwIfAborted();
      initial.version = live.minecraft.version;
      const data = await tables(String(initial.gameData), () => call('gameData', {}, signal));
      toolSignal.throwIfAborted();
      const shapes = createShapes(initial.itemRegistries as Parameters<typeof createShapes>[0]);
      const decoded = snapshotDecoder(shapes);
      const prepareSnapshot = (snapshot: Record<string, unknown>) => { observeAction(object(snapshot.action)); return decoded(snapshot); };
      prepareSnapshot(initial);
      const changes = frameChanges();
      heartbeat = (async () => {
        try {
          while (!signal.aborted && !terminalReadRejection) {
            await delay(2000, undefined, { signal });
            if (terminalReadRejection) break;
            const beat = await call('heartbeat', {}, AbortSignal.any([signal, AbortSignal.timeout(10_000)])).catch(error => {
              // While any script's pack call holds the game, and just after; that call's own reply says how it went.
              if (packHolding()) return undefined;
              throw error;
            });
            if (beat) { gamePaused = beat.paused === true; pause.set?.(gamePaused || packCalls > 0); }
          }
        } catch (error) {
          if (signal.aborted || deferToStream(error)) return;
          controller.abort((error as Error)?.name === 'TimeoutError' ? new Error(HEARTBEAT_UNANSWERED) : error);
        }
      })();
      // The game skips frames the guest doesn't need. Only the latest cadence matters, one call at a time.
      let cadence: unknown, sendingCadence = false;
      // The cadence the script last asked for, and what the next frame to reach it resolves: a look borrows both.
      let lastCadence: Record<string, unknown> | undefined;
      const onCadence = (value: unknown) => {
        cadence = value;
        if (sendingCadence) return;
        sendingCadence = true;
        void (async () => {
          try {
            while (cadence !== undefined && !signal.aborted) {
              const next = cadence;
              cadence = undefined;
              try { await call('cadence', object(next)); }
              catch (error) {
                // As with heartbeats, a pack call's hold on the server thread can fail this: send it again.
                if (!packHolding()) throw error;
                cadence ??= next;
                await delay(1000, undefined, { signal });
                continue;
              }
              lastCadence = object(next);
            }
          } catch (error) { if (!signal.aborted) controller.abort(error); }
          finally { sendingCadence = false; }
        })();
      };
      const startAction = async (request: Record<string, unknown>, requestSignal: AbortSignal) => {
        if (request.type === 'creative_slot') {
          // Guest values are data only: the stack goes back as the game gave it, or from the few components a script sets.
          try {
            const { item, ...rest } = request;
            request = { ...rest, stack: shapes.stack(decodeItemTransport(item)) };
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
          onAction?.(String(status.status));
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
        if (operation === 'agents') return teammates(live, await call('agents', {}, requestSignal));
        if (operation === 'setReflex') {
          // The script checked the value; Java checks it again.
          const { slot, value } = request;
          if (slot !== 'attacked' && slot !== 'swim') throw new Error("The reflex is 'attacked' or 'swim'");
          const agent = await agents.get(live, agentId);
          if (agent.settings.reflex === 'off')
            throw new ApiError('reflexes_off', "reflexes_off: reflexes are off, staying alive is up to you.");
          // The attacked reflex is saved as reflex.
          await agents.settings(live, agent, { [slot === 'attacked' ? 'reflex' : 'swim']: String(value) }, true);
          return {};
        }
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
        // Packs change the game itself; the game checks who may and installs them. A reload can take seconds.
        if (operation === 'pack') {
          const { action } = request;
          const packCall = async (values: Record<string, unknown>) => {
            if (packCalls++ === 0) for (const hold of packHolds) hold(true);
            try { return await call('pack', values, requestSignal); }
            finally {
              packCallEnded = Date.now();
              if (--packCalls === 0) for (const hold of packHolds) hold(false);
            }
          };
          // Parts are only file IO in the game, so they don't hold it; the apply that checks and reloads does.
          const part = (values: Record<string, unknown>) => call('pack', values, requestSignal);
          if (action === 'apply') {
            const { name, upload } = await sendPack(bb, threadId, request.folder, request.name, part);
            return packCall({ action, name, upload });
          }
          if (action === 'pull') {
            const name = packName(request.name);
            return { paths: await receiveFiles(bb, threadId, request.folder ?? name, true, next => part({ action: 'read', name, ...(next ? { next } : {}) })) };
          }
          if (action === 'enable' || action === 'disable') return packCall({ action, name: packName(request.name) });
          if (action === 'list') return packCall({ action });
          throw new Error(`Unknown pack action: ${action}`);
        }
        // Resource packs and assets are this agent's own player's game's, host or guest: they go to that game, never the world.
        if (operation === 'resourcePack' || operation === 'assets') {
          const local = async (values: Record<string, unknown>) => object(await worlds.toolCallback(live, { threadId, signal: requestSignal }, 'resourcepack',
            { agentId, arguments: { ...values, scriptId } }), 'resource pack response');
          const { action } = request;
          if (operation === 'assets') {
            if (typeof request.pattern !== 'string' || !request.pattern) throw new Error('Expected an asset pattern like minecraft:textures/block/*_ore.png');
            if (action === 'list') return (await local({ action: 'assets', pattern: request.pattern })).ids;
            if (action === 'save') return receiveFiles(bb, threadId, request.folder, false, next => local({ action: 'assetFiles', pattern: request.pattern, ...(next ? { next } : {}) }));
          } else {
            if (action === 'apply') {
              const { name, upload } = await sendPack(bb, threadId, request.folder, request.name, local);
              return local({ action, name, upload });
            }
            if (action === 'enable' || action === 'disable') return local({ action, name: packName(request.name) });
            if (action === 'list') return (await local({ action })).packs;
          }
          throw new Error(`Unknown ${operation} action: ${action}`);
        }
        if (operation === 'configureProjectBlock' || operation === 'findPath' || operation === 'schematic' || operation === 'diff' || operation === 'recipes')
          return call(operation, request, requestSignal);
        if (operation === 'startAction') return startAction(request, requestSignal);
        if (operation === 'awaitAction') return awaitAction(request.id, requestSignal);
        if (operation === 'action') return awaitAction((await startAction(request, requestSignal)).id, requestSignal);
        if (operation === 'stopMovement') {
          if (request.id != null && !actions.some(action => action.id === request.id && ['walk', 'approach', 'creative_fly'].includes(String(action.type))))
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
      // A look reads what the script sees, so it first asks for a frame: a script that only awaits an action gets one every five seconds.
      look = async source => {
        const fresh = new Promise<void>(resolve => { framed = resolve; });
        await call('cadence', { wakeTick: 0, listening: lastCadence?.listening === true });
        await Promise.race([fresh, delay(500)]);
        framed = undefined;
        try { return await runner!.look({ source }); }
        finally { if (lastCadence && !signal.aborted) void call('cadence', lastCadence).catch(() => {}); }
      };
      // Its worker starts only if nothing ended it while it began.
      signal.throwIfAborted();
      runner = await openContext({
        initial,
        library,
        data,
        bootstrap: `const { bot, Vec3, Item, ChatMessage, MessageBuilder, fs, update, drainControls, cadence, arrived } = MinecraftBot.createBot(JSON.parse(__mcInitial));
          function __mcUpdate(payload) { update(JSON.parse(payload), true); }
          function __mcCadence() { return __mcJson.stringify(cadence()); }
          const __mcStart = arrived;
          const __mcFinish = async () => { await drainControls?.(); };`,
        workerUrl: pathToFileURL(join(rootDir, 'scripting/worker.mjs')),
        pause, onRequest, onCadence,
        onUpdates: async (send, streamSignal) => {
          state.bridgeOperations++;
          streaming = true;
          try {
            await worlds.toolCallback(live, { threadId, signal: streamSignal }, 'script', {
              agentId, arguments: { operation: 'stream', scriptId },
            }, async value => { await send(changes(prepareSnapshot(object(value)))); framed?.(); });
            if (!streamSignal.aborted) throw new Error(STREAM_CLOSED);
          } catch (error) {
            observe(error);
            throw error instanceof ApiError && error.nativeCode === 'script_heartbeat_lapsed' ? new Error(HEARTBEAT_LAPSED) : error;
          } finally { streaming = false; }
        },
      });
      // The runner ends itself on a worker failure or a lost stream.
      runner.signal.addEventListener('abort', () => controller.abort(runner!.signal.reason), { once: true });
      if (signal.aborted) runner.close(signal.reason);
    } catch (error) {
      controller.abort(error);
      throw Object.assign(error as Error, { controlRelease: await released });
    }
    return {
      scriptId, state, actions, broke, signal, released, runner, idle,
      watch: (listener: (status: string) => void) => { onAction = listener; },
      get gone() { return gone; },
      get stoppedByPlayer() { return stoppedByPlayer; },
      look: (source: string) => look(source),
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
  bb.events.on('thread.idle', ({ thread }) => {
    for (const state of idleScripts.values()) if (state.threadId === thread.id && !state.off) state.stopped = undefined;
    for (const [key, run] of runs) if (run.report && run.agent.threadId === thread.id) void tellEnded(run, key);
    void keepPlaying(thread.id).catch(error => bb.log.warn(`Could not wake thread ${thread.id} to keep playing: ${describe(error)}`));
  });

  // Agents end their turn at a natural checkpoint even while playing on their own, and then stand idle. One whose turn
  // ends is woken to carry on, if it is in Keep going mode and it did something in the world that
  // turn: one that only answered, a question or the wake itself, is left alone.
  const acted = new Set<string>();

  // An agent is marked while a script of its is running. A mark left behind means the script was cut off: the world went
  // away, or this plugin restarted. Once its character is back and its turn is over that agent is told, so it doesn't wait
  // for a message that never comes; cut off more than ten minutes ago, it hears with whatever next starts its turn.
  const cutKey = (threadId: string) => `cut-off:${threadId}`;
  const cutOff = (threadId: string) => bb.storage.kv.set(cutKey(threadId), Date.now()).catch(() => undefined);
  const notCutOff = (threadId: string) => bb.storage.kv.delete(cutKey(threadId)).catch(() => undefined);
  async function worldBack(agent: Agent) {
    const { threadId } = agent;
    if (!threadId || !agent.minecraftAccess || agent.conversation !== 'active' || agent.bodyState !== 'present') return;
    for (const run of runs.values()) if (run.agent.threadId === threadId && !run.report) return;
    const at = await bb.storage.kv.get<number>(cutKey(threadId));
    if (at == null || working((await bb.sdk.threads.get({ threadId })).status)) return;
    // Forgotten before it is sent: an unknown outcome must not tell it twice.
    await bb.storage.kv.delete(cutKey(threadId));
    await (Date.now() - at < 600_000 ? agents.notice(agent, [WORLD_BACK], 'queue-if-active') : agents.quietNotice(agent, [WORLD_BACK]));
  }
  // How the thread's last finished turn ended, as 'completed' or 'interrupted'.
  async function lastTurn(threadId: string) {
    const [ended] = await bb.sdk.threads.events.list({ threadId, types: ['turn/completed'], order: 'desc', limit: '1' });
    return ended?.type === 'turn/completed' ? ended.data.status : undefined;
  }

  async function keepPlaying(threadId: string) {
    if (!acted.delete(threadId)) return;
    const identity = await worlds.identify(threadId);
    if (!identity) return;
    const live = worlds.session(identity.worldId);
    const agent = await agents.get(live, identity.agentId);
    if (!agent.minecraftAccess || agent.conversation !== 'active' || agent.bodyState !== 'present') return;
    if (agent.settings.keepGoing !== true) return;
    // An idle script that will run carries on for it; one switched off after stopping too often or failing to read doesn't.
    if (agent.settings.idleScript && !idleScripts.get(`${live.worldSessionId}:${agent.agentId}`)?.off) return;
    // A script still running in the background wakes its agent itself.
    for (const run of runs.values()) if (run.agent.threadId === threadId && !run.report) return;
    // A turn the player stopped, or one that failed, isn't woken.
    if (await lastTurn(threadId) !== 'completed') return;
    if ((await bb.sdk.threads.interactions.list({ threadId })).some(interaction => interaction.status === 'pending')) return;
    // Unseen by its player, like the bare "done" it is often answered with, which the chat leaves out.
    await agents.notice(agent, [KEEP_PLAYING], 'queue-if-active', true);
  }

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
        await worldBack(agent).catch(error => bb.log.warn(`Could not tell agent ${agent.agentId} the world is back: ${describe(error)}`));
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
        if (agent.bodyState !== 'present' || contexts.has(key) || running(key) || state.opening || state.stopped || state.off) continue;
        state.opening = startIdleScript(live, agent, key, state)
          .catch(error => bb.log.warn(`Could not start the idle script of ${agent.agentId}: ${describe(error)}`))
          .finally(() => { state.opening = undefined; });
      }
    }
    for (const [key, state] of idleScripts) if (!current.has(key)) { state.context?.close(handover('World closed')); idleScripts.delete(key); }
  }

  async function startIdleScript(live: Session, agent: Agent, key: string, state: IdleScript) {
    // A turn's work comes first, even before its first script.
    if (working((await bb.sdk.threads.get({ threadId: agent.threadId })).status)) return;
    let source: string;
    let imports: ScriptImports;
    try {
      source = (await readIdleScript(bb, agent.threadId, state.file)).toString('utf8');
      imports = await scriptModules(bb, agent.threadId, source, OWN_IDLE.test(state.file) ? '' : state.file);
    }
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
    void runIdleScript(agent, key, state, context, source, imports).catch(error => bb.log.warn(`Idle script of ${agent.agentId}: ${describe(error)}`));
  }

  async function runIdleScript(agent: Agent, key: string, state: IdleScript, context: Context, source: string, imports: ScriptImports) {
    let value: unknown, failure: unknown;
    try { ({ value, logs: state.logs } = await context.runner.run({ source, ...imports, args: {}, tailLogs: true })); }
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
    const outside = failure !== undefined && (ended ? !(reason as { sandbox?: boolean }).sandbox : context.gone !== undefined);
    if (outside && state.quickStops < QUICK_STOPS) return;
    if (state.quickStops >= QUICK_STOPS) state.off = true;
    await tellIdleStopped(agent, state,
      (failure === undefined ? `returned ${JSON.stringify(value ?? null)}` : `stopped (${describe(reason)})`) + ` after ${duration(ran)}`);
  }

  async function tellIdleStopped(agent: Agent, state: IdleScript, what: string) {
    state.stopped = what;
    const logs = state.logs.slice(-10);
    const texts = [
      `Your idle script ${state.file} ${what}.`
        + (!state.off ? ' It starts again from the top when this turn ends, and stops the same way at once if nothing has changed.'
          : (state.quickStops >= QUICK_STOPS ? ` That's ${QUICK_STOPS} quick stops in a row, so it` : ' It') + ` won't start again until you set your idle script again.`),
      ...(logs.length ? [`Its last logs:\n${logs.join('\n')}`] : []),
    ];
    // An agent its player stopped stays stopped: it hears this with whatever next starts its turn.
    await lastTurn(agent.threadId).then(status =>
      status === 'interrupted' ? agents.quietNotice(agent, texts) : agents.notice(agent, texts, 'queue-if-active')
    ).catch(error => {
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
    return { status: 'not running; starts when the agent\'s turn is over and its character is free', logs };
  }

  // minecraft_idle sets the agent's idle script, from a file or from code it saves as one, or stops it.
  async function idle(args: unknown, threadId: string, live: Session, agentId: string) {
    const input = object(args);
    if (typeof input.code === 'string' && typeof input.file === 'string') throw new Error('Pass code or file, not both');
    const agent = await agents.get(live, agentId);
    let file = '', saved = '';
    if (typeof input.code === 'string') {
      file = `idle-${agent.name.replace(/[^\w-]/g, '_')}.js`;
      const own = await ownIdleFile(bb, threadId, file);
      // Replaces the code it saved before.
      await bb.sdk.files.write({ ...own, content: input.code, contentEncoding: 'utf8', createParents: true });
      saved = own.path;
    } else if (typeof input.file === 'string') {
      file = input.file;
      if (!file.endsWith('.js') || file.length > 200 || file.startsWith('/') || file.includes('..'))
        throw new Error('file is a .js file in your working folder, given by its path within the folder');
      // An idle-<name>.js is code it saved before, set again by name, as after its player turned it off.
      await readIdleScript(bb, threadId, file).catch(error => {
        throw new Error(OWN_IDLE.test(file) ? `${file} isn't code you saved as your idle script; give the file another name, or pass code`
          : `${file} can't be read from your working folder (${describe(error)}). Write it first, or pass code.`);
      });
    }
    await agents.settings(live, agent, { idleScript: file }, true);
    // Setting it again starts it fresh, also one that was running or switched off.
    const key = `${live.worldSessionId}:${agentId}`, state = idleScripts.get(key);
    idleScripts.delete(key);
    await state?.opening;
    // The reply comes once the old one has let go of the body.
    state?.context?.close(handover('Idle script set again'));
    await state?.context?.released;
    return file
      ? `Your idle script is now ${file}${saved ? `, saved at ${saved}` : ''}. It runs whenever you aren't working in a turn, from the top each time, starting when this turn ends; `
        + `when it returns or throws you're woken with the result. Call this tool with nothing to stop it.`
      : 'You have no idle script now.';
  }

  // The behavior a body keeps while nothing else moves it, chosen by its own script.
  async function setBehavior(request: ObjectValue, live: Session, agentId: string) {
    const { type } = request;
    if (type !== 'stand' && type !== 'wander' && type !== 'follow') throw new Error("The behavior is 'stand', 'wander' or 'follow'");
    await agents.settings(live, await agents.get(live, agentId), { behavior: type }, true);
  }

  // BB stops this before the plugin's dispose hooks run, so no idle script starts as scripts are torn down.
  bb.background.service('tma-idle-scripts', {
    async start(signal) {
      while (!signal.aborted) {
        await superviseIdleScripts().catch(error => bb.log.warn(`Idle scripts: ${describe(error)}`));
        await delay(2000, undefined, { signal }).catch(() => undefined);
      }
    },
  });

  const seconds = (value: unknown, name: string, fallback: number, min: number, max: number) => {
    const given = value ?? fallback;
    if (typeof given !== 'number' || !Number.isFinite(given) || given < min || given > max) throw new Error(`${name} is ${min} to ${max} seconds`);
    return given;
  };
  const reply = (value: Record<string, unknown> | string, isError = false): PluginAgentToolResult =>
    ({ content: [{ type: 'text', text: typeof value === 'string' ? value : JSON.stringify(value) }], ...(isError ? { isError: true } : {}) });

  // minecraft_run starts a script and waits a while for it, waits again on the one running, or cancels it.
  async function execute(
    args: unknown, ctx: { threadId: string; signal: AbortSignal }, live: Session, agentId: string,
  ): Promise<PluginAgentToolResult> {
    const input = object(args);
    const key = `${live.worldSessionId}:${agentId}`;
    // A look at a script or idle script that is still starting waits for it to start, or end.
    const starting = running(key);
    if (typeof input.look === 'string' && starting && !starting.context) await Promise.race([starting.opened, starting.done]);
    if (typeof input.look === 'string' && !starting) await idleScripts.get(key)?.opening;
    // A look with no script to look beside runs as a script of its own.
    if (typeof input.look === 'string' && !running(key)?.context && !idleScripts.get(key)?.context) {
      input.code ??= input.look;
      delete input.look;
    }
    const hasCode = typeof input.code === 'string', hasFile = typeof input.file === 'string';
    if (hasCode && hasFile) throw new Error('Pass code or file, not both');
    if (input.background != null && typeof input.background !== 'boolean') throw new Error('background must be true or false');
    if (typeof input.look === 'string') {
      if (hasCode || hasFile || input.cancel === true) throw new Error('Pass look alone');
      const run = running(key);
      // Between turns the idle script may hold the body: a look checks on it without stopping it.
      const idle = run?.context ? undefined : idleScripts.get(key);
      try {
        if (idle?.context) {
          const { value, logs } = await idle.context.look(input.look);
          return reply({ look: value, ...(logs.length ? { logs } : {}), idle: idle.file, for: duration(Date.now() - idle.started) });
        }
        const { value, logs } = await run!.context!.look(input.look);
        return reply({ look: value, ...(logs.length ? { logs } : {}), running: run!.file || true, for: duration(Date.now() - run!.started) });
      } catch (error) {
        if (idle) return reply(`Look failed: ${describe(error)}. Your idle script is still running.`, true);
        return reply(`Look failed: ${describe(error)}. ${run!.report ? 'Your script has ended; call with no code for its result.' : 'Your script is still running.'}`, true);
      }
    }
    if (!hasCode && !hasFile) {
      const run = runs.get(key);
      if (!run) return reply('No script is running.');
      if (input.cancel !== true) return waitFor(run, key, false, ctx);
      if (!run.report) {
        run.stopped = 'agent';
        run.stop.abort(new Error('Cancelled by you'));
        await run.done;
      }
      return read(run, key);
    }
    if (input.cancel === true) throw new Error('Pass cancel alone, then run your next script');
    if (input.args != null && (typeof input.args !== 'object' || Array.isArray(input.args))) throw new Error('args must be an object');
    const deadlineMs = Math.round(seconds(input.deadline, 'deadline', 600, 1, 1800) * 1000);
    // Everything awaited comes first: from finding no script running to starting this one, no other call can get in.
    const source = hasCode ? input.code as string : (await readWorkingFile(bb, ctx.threadId, input.file)).toString('utf8');
    const imports = await scriptModules(bb, ctx.threadId, source, hasFile ? String(input.file) : '');
    const agent = await agents.get(live, agentId);
    const current = runs.get(key);
    if (current && !current.report) {
      if (input.replace !== true)
        return reply(`${current.file || 'Your script'} is still running, ${duration(Date.now() - current.started)} in. `
          + 'Call with no code to wait, or pass replace or cancel.', true);
      current.stopped = 'agent';
      current.stop.abort(new Error('Replaced by your next script'));
      await current.done;
      if (runs.get(key) && runs.get(key) !== current) return reply('Another script started meanwhile. Call with no code to wait for it.', true);
    }
    let onOpen!: () => void;
    const run: Run = { file: hasFile ? String(input.file) : '', agent, started: Date.now(), stop: new AbortController(),
      opened: new Promise(resolve => { onOpen = resolve; }), done: undefined as unknown as Promise<Report>, failures: 0, shown: 0, failing: 0 };
    runs.set(key, run);
    acted.add(ctx.threadId);
    void cutOff(ctx.threadId);
    run.done = runScript(run, key, live, ctx.threadId, source, imports, input.args ?? {}, deadlineMs, onOpen).then(report => {
      void (run.stopped !== 'player' && (report.worldGone || stopping.signal.aborted) ? cutOff : notCutOff)(ctx.threadId);
      run.report = report;
      run.context = undefined;
      // A call waiting on it reads the report before this looks again.
      void tellEnded(run, key);
      return report;
    });
    // The script before this one, replaced or ended unread.
    return waitFor(run, key, input.background === true, ctx, current ? { previous: current.report!.body } : {});
  }

  // Waits on a script until it ends, WAIT passes, its agent is sent a message or its actions keep failing, even if the
  // script catches them; a background script isn't waited on. A stopped turn stops the script it waits on.
  async function waitFor(run: Run, key: string, background: boolean, ctx: { signal: AbortSignal }, before: Record<string, unknown> = {}) {
    let why: '' | 'message' | 'failed' | 'waited' = run.failing >= FAILING && run.failures > run.shown ? 'failed' : '';
    if (!run.report && !why && !background) {
      const timer = new AbortController();
      const stop = () => { run.stopped = 'player'; run.stop.abort(new Error('Your turn was stopped')); };
      ctx.signal.addEventListener('abort', stop, { once: true });
      if (ctx.signal.aborted) stop();
      try {
        why = await Promise.race([
          run.done.then(() => '' as const),
          delay(WAIT_MS, 'waited' as const, { signal: timer.signal }).catch(() => '' as const),
          new Promise<'message' | 'failed'>(resolve => { run.wake = resolve; }),
        ]);
      } finally { timer.abort(); run.wake = undefined; ctx.signal.removeEventListener('abort', stop); }
    }
    if (run.report) return read(run, key, before);
    run.shown = run.failures;
    const logs = run.context?.runner.logs.slice(-5) ?? [];
    const action = run.context?.actions.at(-1);
    return reply({
      ...before, running: run.file || true, for: duration(Date.now() - run.started),
      ...(action ? { doing: [action.type, action.lastObserved, action.detail].filter(Boolean).join(' ') } : {}), ...(logs.length ? { logs } : {}),
      ...(run.context?.broke.length ? { broke: run.context.broke } : {}),
      note: background
        ? 'Running in the background. End your turn now unless you have other work to do: you\'re woken with its result when '
          + 'it ends, so don\'t wait for it or check on it.'
        : (why === 'message' ? 'A message arrived; act on it. ' : '')
          + (run.failing >= FAILING ? `Still running, but its last ${run.failing} actions failed, see doing. `
            : why === 'waited' ? `Still running after ${duration(WAIT_MS)}. ` : 'Still running. ')
          + 'Call with no code to wait again, replace or cancel it, or end your turn: you\'re woken with its result when it ends.',
    });
  }

  // Returns an ended script's report to a call. It is read now, so nothing else tells its agent.
  function read(run: Run, key: string, before: Record<string, unknown> = {}) {
    if (runs.get(key) === run) runs.delete(key);
    return reply({ ...before, ...run.report!.body }, run.report!.failed && run.stopped !== 'agent');
  }

  // Tells an agent of a script that ended with no call to read its report. During its turn the report waits for its next call;
  // once the turn is over it is woken with it. A player's stop isn't worth a turn: it hears of that with its next message.
  async function tellEnded(run: Run, key: string) {
    const unread = () => runs.get(key) === run;
    try {
      if (!unread() || !run.report) return;
      // Nobody to tell: its world or the plugin went away, or its own agent stopped it.
      if (stopping.signal.aborted || run.report.worldGone || run.stopped === 'agent') { runs.delete(key); return; }
      if (run.stopped !== 'player' && (working((await bb.sdk.threads.get({ threadId: run.agent.threadId })).status) || !unread())) return;
      runs.delete(key);
      // Its player's Stop may have come while that was looked up.
      if (run.stopped === 'player') await agents.quietNotice(run.agent, [run.report.said], true);
      else await agents.notice(run.agent, [run.report.said], 'queue-if-active');
    } catch (error) { bb.log.warn(`Could not tell agent ${run.agent.agentId} its script ended: ${describe(error)}`); }
  }

  // A script whose actions keep failing, with its agent's turn over: the agent is woken once to look, and the script goes on.
  async function tellFailing(run: Run) {
    try {
      if (working((await bb.sdk.threads.get({ threadId: run.agent.threadId })).status) || run.report || run.toldFailing) return;
      run.toldFailing = true;
      run.shown = run.failures;
      const action = run.context?.actions.at(-1);
      await agents.notice(run.agent, [`Your script${run.file ? ` ${run.file}` : ''} is still running, but its last ${run.failing} actions failed`
        + (action ? `: ${[action.type, action.detail].filter(Boolean).join(' ')}` : '') + '. look checks on it; replace or cancel changes course.'], 'queue-if-active');
    } catch (error) { bb.log.warn(`Could not tell agent ${run.agent.agentId} its script keeps failing: ${describe(error)}`); }
  }

  /** The player stopped this agent: so ends its script, and between turns turns off its idle script if that has the body. */
  async function stopped(threadId: string) {
    void notCutOff(threadId);
    // One that has already ended unread is told with the agent's next message too, so the Stop doesn't wake it.
    for (const run of runs.values()) if (run.agent.threadId === threadId) {
      run.stopped = 'player';
      if (!run.report) run.stop.abort(new Error('Stopped by the player who spawned you'));
    }
    // A stopped turn leaves the idle script as it is: the player stopped the turn, and its next Stop is for the script.
    const status = await bb.sdk.threads.get({ threadId }).then(thread => thread.status, () => 'unknown');
    if (status === 'unknown' || working(status)) return;
    for (const [key, state] of idleScripts) {
      if (state.threadId !== threadId || !state.context && !state.opening) continue;
      state.off = true;
      state.stopped = 'was stopped by the player';
      void turnOff(key, state).catch(error => bb.log.warn(`Could not turn off the idle script of ${key}: ${describe(error)}`));
    }
  }

  // Clearing the setting tells the agent, as when its player turns it off anywhere else.
  async function turnOff(key: string, state: IdleScript) {
    await state.opening;
    state.context?.close(handover('Stopped by the player'));
    const live = worlds.connected().find(live => key.startsWith(`${live.worldSessionId}:`));
    if (!live) return;
    const agent = await agents.get(live, key.slice(live.worldSessionId.length + 1));
    if (agent.settings.idleScript === state.file) await agents.settings(live, agent, { idleScript: '' });
  }

  // Runs a script to its end and returns its report; the body is free again by then.
  async function runScript(run: Run, key: string, live: Session, threadId: string, source: string, imports: ScriptImports, args: unknown,
    deadlineMs: number, onOpen: () => void): Promise<Report> {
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
          idle: `${idleScript.file} ran ${duration(Date.now() - idleScript.started)} until this script took over your character. It starts again from the top once your turn has ended and no script is running`,
          ...(logs.length ? { idleLogs: logs } : {}),
        };
        idleScript.context.close(handover('A script took over your character'));
        await idleScript.context.released;
      }
      context = await open(key, live, run.agent.agentId, threadId, deadlineMs, run.stop.signal);
      contexts.set(key, context);
      run.context = context;
      onOpen();
      context.watch(status => {
        if (status !== 'failed' && status !== 'timeout') { run.failing = 0; return; }
        run.failures++;
        run.failing++;
        // A failure the script gets past, like collect skipping a block, isn't news; a run of them is.
        if (run.failing !== FAILING) return;
        if (run.wake) run.wake('failed');
        else if (!run.toldFailing) void tellFailing(run);
      });
      const opened = context;
      const cancel = () => opened.close(run.stop.signal.reason instanceof Error ? run.stop.signal.reason : new Error('Script cancelled'));
      run.stop.signal.addEventListener('abort', cancel, { once: true });
      if (run.stop.signal.aborted) cancel();
      try { result = await opened.runner.run({ source, ...imports, args }); }
      catch (error) { failure = error; }
      finally { run.stop.signal.removeEventListener('abort', cancel); }
      if (result?.pending.length) failure = Object.assign(new Error(`Script ended before these calls finished: ${[...new Set(result.pending)].join(', ')}. Await every call that returns a promise`), result);
      opened.close(new Error('Script stopped'));
      release = await opened.released;
    } catch (error) {
      failure ??= error;
      if (context) {
        context.close(error instanceof Error ? error : new Error(String(error)));
        release = await context.released;
      } else release = (error as { controlRelease?: string }).controlRelease;
    }
    const outcome = result && (({ pending: _, ...rest }) => rest)(result);
    const elapsedMs = Math.round(performance.now() - started);
    const logs = (failure ? (failure as { logs?: string[] }).logs : result?.logs) ?? [];
    const gone = context?.gone ?? goneCode(failure);
    const away = gone !== undefined && WORLD_GONE.has(gone);
    const error = failure ? describe(failure) : '';
    // Recent actions that didn't work and that nothing else here tells of: a missed swing still completes, and a script can catch a failure.
    // One the script itself stopped, as give does its walk, did.
    const unsuccessful = [...new Set((context?.actions ?? [])
      .filter(action => action.lastObserved !== 'completed' || (action.type === 'attack' && action.detail !== 'hit'))
      .filter(action => action.detail !== 'movement_stopped' && action.detail !== 'cancelled')
      .filter(action => !action.detail || !error.includes(String(action.detail)))
      .map(action => `${action.type} ${action.detail ?? (action.lastObserved === 'running' ? 'was still going, so check whether it happened' : action.lastObserved)}`))].slice(-5);
    const body = {
      ...(run.file ? { script: run.file } : {}),
      scriptId: context?.scriptId, ...(failure ? { error } : { result: outcome }),
      ...(context?.broke.length ? { broke: context.broke } : {}),
      ...(failure instanceof Error && 'requests' in failure ? {
        execution: {
          requests: failure.requests,
          completedRequests: (failure as Error & { completedRequests?: number }).completedRequests,
          outstandingRequests: (failure as Error & { outstandingRequests?: number }).outstandingRequests,
          logs,
        },
      } : {}),
      elapsedMs,
      bridgeOperations: context?.state.bridgeOperations ?? 0,
      ...(release ? { controlRelease: release } : {}),
      ...(unsuccessful.length ? { unsuccessful } : {}),
      ...idle,
      // A script that never asked the world for anything, as one with a syntax error, changed nothing in it.
      ...((failure as { requests?: number } | undefined)?.requests ? { outcome: 'Stopped. What it had already done stays done, and nothing was retried.' } : {}),
      ...(away ? { next: WORLD_AWAY } : {}),
    };
    const said = `Your script${run.file ? ` ${run.file}` : ''} `
      + (failure ? `stopped (${describe(failure)})` : `returned ${JSON.stringify(result?.value ?? null)}`) + ` after ${duration(elapsedMs)}.`
      + (context?.broke.length ? ` Worn out, these broke and are gone: ${context.broke.join(', ')}.` : '')
      + (logs.length ? `\nIts last logs:\n${logs.slice(-10).join('\n')}` : '');
    if (context?.stoppedByPlayer || interrupted(failure)) run.stopped ??= 'player';
    return { body, failed: failure !== undefined, said, worldGone: away };
  }
  return Object.assign(execute, { idle, idleStatus, stopped, cutOff });
}
