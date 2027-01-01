import type { Bot, Entity as ObservedEntity, Window, ScriptGlobals, Item as ObservedItem, Block as ObservedBlock, Game, Experience, AgentInfo } from './api/index.js';
import type { Frame, FrameChanges, InitialFrame, EntityObservation, Point, MetadataFrame, StackObservation } from './frame.js';
import { emitWindow, createWindowFactory } from './windows.js';
import { createParticleClass } from './particle.js';
import { createChunkClass } from './chunks.js';
import { installColumns } from './columns.js';
import { installBossBars } from './boss-bars.js';
import { installScoreboards } from './scoreboard.js';
import { Vec3 } from 'vec3';
import { createBlockClass } from './blocks.js';
import { createItemClass, fromNotch } from './items.js';
import { decodeItemTransport } from 'minecraft-item-transport';
import { EventEmitter } from 'events';
import { createRecipeFactory, installRecipeQueries } from './recipes.js';
import { createChatMessageClass } from './chat.js';
import { createEntityClass } from './entities.js';
import { installInventory } from './inventory.js';
import { installWorldQueries } from './world-queries.js';
import { installState } from './state.js';
import { explain, installActions, reason, type NativeReply } from './actions.js';
import { installEntityQueries } from './entity-queries.js';
import { installChatPatterns } from './chat-patterns.js';
import { installBlockEvents } from './block-events.js';
import { createRegistry } from './registry.js';
import { guardBot, noLook } from './guard.js';
import { installPorcelain } from './porcelain.js';
import { installBuilding } from './building.js';
import { installPacks } from './packs.js';

// Only native observation fields may be copied onto a shared Entity instance.
const entityFields = ['uuid', 'width', 'height', 'onGround', 'eyePosition', 'alive',
  'isInWater', 'isInLava', 'crouching', 'elytraFlying',
  'health', 'mainHand', 'isSleeping', 'airSupply', 'maxAirSupply', 'attributes', 'agent'] as const;
const metadataKeys = new WeakMap<ObservedEntity, Set<number>>();
// Native inventory slot (hotbar 0-8, main 9-35, armor 36-39, offhand 40) to inventory window slot.
const windowSlot = (slot: number) => slot < 9 ? slot + 36 : slot === 40 ? 45 : slot < 36 ? slot : 44 - slot;

// Keep sparse initial values and actual resets without inventing native defaults.
function mergeEntityMetadata(entity: ObservedEntity, frames: MetadataFrame[] | undefined) {
  if (!Array.isArray(frames) || frames.length > 1024) throw new Error('Invalid metadata observations');
  let seen = metadataKeys.get(entity);
  if (!seen) { seen = new Set(); metadataKeys.set(entity, seen); }
  for (const frame of frames) {
    if (!frame || !Array.isArray(frame.nonDefaultKeys)) throw new Error('Missing entity metadata');
    const entries = decodeItemTransport(frame.values);
    if (!Array.isArray(entries) || entries.length > 255) throw new Error('Invalid entity metadata entries');
    const keys = new Set();
    for (const entry of entries) {
      if (!entry || !Number.isInteger(entry.key) || entry.key < 0 || entry.key >= 255 || keys.has(entry.key))
        throw new Error('Invalid entity metadata key');
      keys.add(entry.key);
    }
    const nonDefaults = new Set(frame.nonDefaultKeys);
    if (nonDefaults.size !== frame.nonDefaultKeys.length || nonDefaults.size > keys.size
      || frame.nonDefaultKeys.some(key => !Number.isInteger(key) || !keys.has(key))) throw new Error('Invalid non-default metadata keys');
    for (const { key, value } of entries) {
      if (!nonDefaults.has(key) && !seen.has(key)) continue;
      entity.metadata[key] = value;
      seen.add(key);
    }
  }
}

export function createBot(initial: InitialFrame) {
  if (!initial.registryCodecs) throw new Error('Native registry codecs are missing');
  const registry = createRegistry(__mcGameData, initial.registryCodecs);
  const biomeNames = initial.itemRegistries.references['minecraft:worldgen/biome'];
  if (!Array.isArray(biomeNames) || biomeNames.length !== registry.biomesArray.length
    || biomeNames.some((name, id) => registry.biomesArray[id].name !== name.replace(/^minecraft:/, '')))
    throw new Error('Native biome codec and item registry IDs differ');
  const { Block, digTime } = createBlockClass(registry);
  const ChunkColumn = createChunkClass(registry, Block);
  const Particle = createParticleClass(registry);
  const Item = createItemClass(registry);
  const ChatMessage = createChatMessageClass(registry);
  const Entity = createEntityClass({ Item, ChatMessage });
  const recipeFactory = createRecipeFactory(registry, initial.recipes);
  const { createWindow } = createWindowFactory();
  const windowKeys = new WeakMap<Window, (string | null)[] & { generation?: number; carried?: string }>();
  const equipmentKeys = new WeakMap<ObservedEntity, string[]>();
  const playerKeys = new WeakMap<object, string>();
  let snapshot: Frame;
  let lastPhysicsTick: number;
  // Frames skip ticks while the guest only waits, so the current tick is estimated from when the last one arrived.
  let lastFrameAt = Date.now(), framesSeen = 0;
  const currentTick = () => lastPhysicsTick + Math.min(100, Math.floor((Date.now() - lastFrameAt) / 50));
  const stateWaits = new Set<({ revision: number } | { sequence: number }) & { resolve(): void }>();
  // waitForTicks calls, by the game tick each resumes at.
  const tickWaits = new Set<{ tick: number; resolve(): void }>();
  const vector = ({ x, y, z }: Point) => new Vec3(x, y, z);
  const item = (entry: StackObservation | null) => {
    if (!entry) return null;
    const stack = fromNotch(Item, decodeItemTransport(entry.item));
    if (stack && entry.slot !== undefined)
      stack.slot = windowSlot(entry.slot);
    return stack;
  };
  // Listeners run with this === bot, Emission stays private.
  const events = new EventEmitter();
  const emit = (event: string, ...args: unknown[]) => events.emit(event, ...args);
  const bound = new WeakMap<Function, Map<string, (...args: unknown[]) => unknown>>();
  const agentListeners = new WeakSet<Function>();
  // An agent listener's own error is logged and the listener stays; the frame being applied goes on.
  const listener = (event: string, callback: Function) => {
    if (typeof callback !== 'function') throw new TypeError('Listener must be a function');
    let byEvent = bound.get(callback);
    if (!byEvent) { byEvent = new Map(); bound.set(callback, byEvent); }
    let wrapped = byEvent.get(event);
    if (!wrapped) {
      wrapped = (...args: unknown[]) => {
        try {
          const result = callback.apply(bot, args);
          if (typeof result?.then === 'function') result.then(undefined, (error: unknown) => __mcFault(event, error));
          return result;
        } catch (error) { __mcFault(event, error); }
      };
      byEvent.set(event, wrapped);
      agentListeners.add(wrapped);
    }
    return wrapped;
  };
  // Which game ticks the guest needs to see. The game skips frames between them while no action runs,
  // so a context that only waits costs almost nothing: 0 means every tick, -1 only when something happens.
  // What happens around the body (events, block changes) brings a frame only while something listens.
  function cadence() {
    let wake = Infinity;
    const now = currentTick();
    for (const wait of tickWaits) wake = Math.min(wake, wait.tick);
    const everyTick = stateWaits.size > 0 || wake - now <= 2
      || ['physicsTick', 'move', 'entityMoved'].some(name => events.listenerCount(name) > 0);
    return { wakeTick: everyTick ? 0 : wake === Infinity ? -1 : wake, listening: events.eventNames().length > 0 || awaitingMessage() };
  }
  const { attributesByName, biomesByName, blockLoot, blocksByName, effects, effectsByName, enchantmentsByName,
    entitiesByName, entityLoot, foodsByName, items, itemsByName, particles } = registry;
  const core = {
    registry: { attributesByName, biomesByName, blockLoot, blocksByName, effects, effectsByName, enchantmentsByName,
      entitiesByName, entityLoot, foodsByName, items, itemsByName, particles },
    version: initial.version,
    // Component holder IDs belong to this world's registries
    nativeRegistries: initial.itemRegistries.references,
    entities: {} as Record<number, ObservedEntity>,
    players: Object.create(null) as Bot['players'],
    inventory: createWindow('minecraft:inventory', 'Inventory')!,
    currentWindow: null as Window | null,
    quickBarSlot: null as number | null,
    // Filled once observed; declared so the guard treats them as part of the API.
    spawnPoint: null as Vec3 | null,
    experience: {} as Experience,
    on(event: string, callback: Function): Bot { noLook('listen for events'); events.on(event, listener(event, callback)); return bot; },
    once(event: string, callback: Function): Bot { noLook('listen for events'); events.once(event, listener(event, callback)); return bot; },
    off(event: string, callback: Function): Bot { events.off(event, listener(event, callback)); return bot; },
    removeAllListeners(event?: string): Bot {
      for (const name of event === undefined ? events.eventNames() : [event])
        for (const f of events.listeners(name)) if (agentListeners.has(f)) events.off(name, f as (...args: unknown[]) => void);
      return bot;
    },
    blockAt(position: Vec3, extraInfos = true): ObservedBlock | null {
      return columns.getBlock(position.floored(), extraInfos);
    },
    async waitForTicks(ticks: number) {
      if (ticks <= 0) return;
      noLook('wait');
      // Count ticks after earlier controls reached native state, not queued frames
      // from before a synchronous setControlState/activateItem call.
      await drainControls();
      // A lagging game is slow, not stuck: the game sends a frame at least every 100 ticks, so give up only when
      // frames stop. Guest timers stand still while the game is paused, so a pause never counts.
      await new Promise<void>((resolve, reject) => {
        let seen = framesSeen, quiet = 0;
        const check = () => {
          if (framesSeen !== seen) { seen = framesSeen; quiet = 0; }
          else if (++quiet >= 6) {
            tickWaits.delete(wait);
            reject(new Error(`No game frame for 30 s while waiting for ${ticks} ticks`));
            return;
          }
          timeout = setTimeout(check, 5000);
        };
        let timeout = setTimeout(check, 5000);
        const wait = { tick: currentTick() + ticks, resolve: () => { clearTimeout(timeout); resolve(); } };
        tickWaits.add(wait);
      });
    },
  };
  // Factories share one identity. Their method objects describe what each installs.
  // Installers capture this reference in their callbacks. It becomes public only
  // after every installer and the first native observation have run.
  const bot = core as Installed;
  // A stable view of observed Mob state; assignments cannot fake native settings.
  const settings = Object.freeze({
    get mainHand() { return snapshot?.body.mainHand; },
  });
  Object.defineProperty(bot, 'settings', { enumerable: true, value: settings });
  const heldItem = () => core.inventory.slots[36 + core.quickBarSlot!];
  Object.defineProperty(bot, 'heldItem', { enumerable: true, get: heldItem });
  const entityMethods = installEntityQueries(bot);
  const updateState = installState(bot);
  const scoreboards = installScoreboards(bot, ChatMessage);
  const bossBars = installBossBars(bot, ChatMessage);
  const columns = installColumns(bot, ChunkColumn);
  const blockEvents = installBlockEvents(bot, registry.instruments);
  const worldMethods = installWorldQueries(bot, { getBlock: columns.getBlock, Block, sectionStates: columns.sectionStates,
    // The same source as blockAt, by native state ID; -1 when unknown.
    stateAt: columns.stateId,
    getLoadedBounds() {
      return columns.bounds() ?? { min: bot.entity.position.floored(), max: bot.entity.position.floored() };
    } });
  class NativeActionError extends Error { override name = 'ActionError'; }
  const terminalCodes: Record<string, string> = { failed: 'ActionFailed', interrupted: 'ActionInterrupted', timeout: 'ActionTimedOut' };
  async function request<T = NativeReply>(operation: string, value: unknown): Promise<T> {
    try { return JSON.parse(await __mcRequest(operation, JSON.stringify(value))); }
    catch (caught) {
      const failure = caught as { code?: string; message: string };
      if (failure.code === 'minecraft_action_rejected_before_start')
        throw Object.assign(new NativeActionError(failure.message),
          { code: 'ActionRejected', reason: reason(failure.message), phase: 'before_start', detail: failure.message });
      throw failure;
    }
  }
  function stationRow<T extends { pos: [number, number, number] }>(row: T): Omit<T, 'pos'> & { pos: Vec3 } {
    const copy = JSON.parse(JSON.stringify(row));
    copy.pos = new Vec3(...(copy.pos as [number, number, number]));
    return copy;
  }
  const building = installBuilding(request, action);
  let behaviorSet: Promise<void> = Promise.resolve();
  const stationMethods = { stations: () => snapshot.stationBlocks.stations.map(stationRow),
    projectBlocks: () => snapshot.stationBlocks.projectBlocks.map(stationRow),
    async configureProjectBlock(pos, settings) {
      if (!pos || !(['x','y','z'] as const).every(axis => Number.isSafeInteger(pos[axis]))) throw new TypeError('Expected an integral block position');
      if (!settings || typeof settings !== 'object' || Array.isArray(settings)) throw new TypeError('Expected settings object');
      const result = await request<{ revision: number; block: Frame['stationBlocks']['projectBlocks'][number] }>('configureProjectBlock', { target: { x: pos.x, y: pos.y, z: pos.z }, settings });
      if (!Number.isSafeInteger(result.revision) || result.revision <= 0 || !result.block)
        throw new Error('Invalid native configuration acknowledgement; outcome is unknown');
      // Control replies can overtake queued stream frames. Publish only observed state,
      // and do not finish configuring until the stream has passed the mutation.
      if (snapshot.revision < result.revision)
        await new Promise<void>(resolve => { stateWaits.add({ revision: result.revision, resolve }); });
      return stationRow(result.block);
    },

    // The world says where the bodies are; the plugin adds their BB threads.
    async agents(): Promise<AgentInfo[]> {
      const rows = await request<(Omit<AgentInfo, 'position' | 'entity'> & { position?: [number, number, number] })[]>('agents', {});
      const bodies: ObservedEntity[] = Object.values(bot.entities as Record<number, ObservedEntity>);
      return rows.map(({ position, ...row }) => {
        const entity = bodies.find(body => body.agent?.id === row.id);
        return { ...row, ...(position ? { position: new Vec3(...position) } : {}), ...(entity ? { entity } : {}) };
      });
    },

    // Finished before the script ends even when it isn't awaited, as the queued calls are.
    setBehavior(behavior) {
      if (!['stand', 'wander', 'follow'].includes(behavior)) throw new TypeError("The behavior is 'stand', 'wander' or 'follow'");
      const set = request('setBehavior', { type: behavior }).then(() => {});
      behaviorSet = set.catch(() => {});
      return set;
    },

    setReflex(slot, value) {
      const values: Record<string, string[]> = { attacked: ['flee', 'fight', 'none'], swim: ['on', 'off'] };
      if (!Object.hasOwn(values, slot) || !values[slot].includes(value))
        throw new TypeError("setReflex takes 'attacked' with 'flee', 'fight' or 'none', or 'swim' with 'on' or 'off'");
      return request('setReflex', { slot, value }).then(() => {});
    },

    async camera(options = {}) {
      const known = ['from', 'at', 'ortho', 'cut', 'fov', 'width', 'height', 'plan', 'entities'];
      const unknown = Object.keys(options).filter(key => !known.includes(key));
      if (unknown.length) throw new TypeError(`Unknown camera option ${unknown.join(', ')}; options are ${known.join(', ')}`);
      const point = (p: Vec3 | undefined) => p == null ? undefined : { x: p.x, y: p.y, z: p.z };
      type Point = { x: number; y: number; z: number };
      const reply = await request<{ file: string; camera: { position: Point; direction: Point; up: Point; fov?: number; ortho?: number; width: number; height: number } }>(
        'camera', { ...options, from: point(options.from), at: point(options.at), plan: options.plan == null ? undefined : await building.view(options.plan) });
      const vec = (p: Point) => new Vec3(p.x, p.y, p.z);
      const { camera } = reply;
      return { file: reply.file, camera: { ...camera, position: vec(camera.position), direction: vec(camera.direction), up: vec(camera.up) } };
    },
  } satisfies Pick<Bot, 'stations' | 'projectBlocks' | 'configureProjectBlock' | 'agents' | 'setBehavior' | 'setReflex' | 'camera'>;
  Object.assign(bot, stationMethods);

  async function action(args: object) {
    const result = await request('action', args);
    await waitForActionState(result);
    if (result.status !== 'completed') throw Object.assign(
      new NativeActionError(`Action ${result.status}: ${explain(result.detail)}`),
      { code: terminalCodes[result.status] ?? 'ActionFailed', reason: reason(result.detail), actionId: result.id,
        phase: 'terminal', status: result.status, detail: result.detail });
    return result;
  }
  async function waitForActionState(result: { sequence: number }) {
    if (snapshot.completedActionSequence < result.sequence)
      await new Promise<void>(resolve => { stateWaits.add({ sequence: result.sequence, resolve }); });
  }
  const tablistKeys: Partial<Record<'header' | 'footer', string>> = {};
  const tablist = { header: new ChatMessage(''), footer: new ChatMessage('') };
  bot.tablist = tablist;
  // An entity whose observation is the same object as last frame's keeps its hydrated state.
  const hydrated = new WeakMap<ObservedEntity, EntityObservation>();
  // Returns whether the entity moved or turned.
  function hydrate(entity: ObservedEntity, source: EntityObservation, metadata: MetadataFrame[]) {
    const effects = source.effects ?? {};
    for (const [id, effect] of Object.entries(effects)) Object.assign(entity.effects[Number(id)] ??= {} as ObservedEntity['effects'][number], effect);
    for (const id of Object.keys(entity.effects)) if (!Object.hasOwn(effects, id)) delete entity.effects[Number(id)];
    const { position, velocity, yaw, pitch, type, name, equipment } = source;
    const kind = registry.entitiesByName[type.replace(/^minecraft:/, '')];
    const moved = !entity.position.equals(position as Vec3) || entity.yaw !== (180 - yaw) * Math.PI / 180 || entity.pitch !== -pitch * Math.PI / 180;
    for (const key of entityFields) if (Object.hasOwn(source, key)) Object.assign(entity, { [key]: source[key] });
    Object.assign(entity, { yaw: (180 - yaw) * Math.PI / 180, pitch: -pitch * Math.PI / 180,
      // A kind this game data doesn't list, such as a mod's own creature, goes by its registry name.
      name: kind?.name ?? type.replace(/^.*:/, ''), displayName: entity.agent?.name ?? kind?.displayName ?? name,
      // A kind the game couldn't make to inspect ('unknown') is told apart by its health, like one it doesn't list.
      type: Object.hasOwn(source, 'experienceValue') ? 'orb' : kind && kind.type !== 'unknown' ? kind.type : Object.hasOwn(source, 'health') ? 'mob' : 'other',
      isValid: true });
    if (Object.hasOwn(source, 'experienceValue')) entity.count = source.experienceValue;
    if (kind?.name === 'player') entity.username = name;
    entity.position.update(position as Vec3);
    if (source.eyePosition) entity.eyePosition = new Vec3(source.eyePosition.x, source.eyePosition.y, source.eyePosition.z);
    entity.velocity.update(velocity as Vec3);
    mergeEntityMetadata(entity, metadata);
    if (equipment) {
      let keys = equipmentKeys.get(entity);
      if (!keys) { keys = []; equipmentKeys.set(entity, keys); }
      for (let slot = 0; slot < equipment.length; slot++) {
        if (keys[slot] !== equipment[slot].itemKey) {
          keys[slot] = equipment[slot].itemKey;
          entity.equipment[slot] = item(equipment[slot]);
        }
      }
    }
    hydrated.set(entity, source);
    return moved;
  }
  function merge({ unchanged, entities, ...changed }: FrameChanges): Frame {
    const previous = new Map(snapshot.entities.map(entity => [entity.id, entity]));
    for (const key of unchanged) Object.assign(changed, { [key]: snapshot[key] });
    return { ...changed, entities: entities.map(entity => {
      if (typeof entity !== 'number') return entity;
      const same = previous.get(entity);
      if (!same) throw new Error('Minecraft state repeated an unknown entity');
      return same;
    }) } as Frame;
  }
  function update(frame: Frame | FrameChanges, streamed = false) {
    const next = 'unchanged' in frame ? merge(frame) : frame;
    if (!['left', 'right'].includes(next.body.mainHand)) throw new Error('Missing native body mainHand');
    if (snapshot && next.revision <= snapshot.revision) throw new Error('Minecraft state arrived out of order');
    for (const key of ['header', 'footer'] as const) {
      const value = next.hands.tablist?.[key] ?? '';
      const encoded = JSON.stringify(value);
      if (tablistKeys[key] !== encoded) {
        tablistKeys[key] = encoded;
        bot.tablist[key] = new ChatMessage(value);
      }
    }
    const blockEntityPositions = new Map<string, Vec3>();
    const trackBlockEntities = streamed && snapshot && events.listenerCount('blockEntityData') > 0;
    // Chest-lid state resets on every observed change, so changes are always tracked.
    const columnUpdate = columns.update(next.columnView, !!snapshot, trackBlockEntities);
    const changed = columnUpdate.changes;
    for (const position of columnUpdate.blockEntities) blockEntityPositions.set(position.toString(), position);
    snapshot = next;
    const present = new Set();
    const spawned = [], gone = [], moved: ObservedEntity[] = [];
    // Event-only entities can spawn and be collected between observations.
    // Current observations win over the earlier event-time record for live entities.
    const observed = new Map<number, EntityObservation>(), metadataObservations = new Map<string, MetadataFrame[]>();
    const observe = (source: EntityObservation) => {
      observed.set(source.id, source);
      const frames = metadataObservations.get(source.uuid) ?? [];
      frames.push(source.rawMetadata); metadataObservations.set(source.uuid, frames);
    };
    for (const event of next.entityEvents ?? []) for (const source of event.entities) observe(source);
    for (const source of [next.body, ...next.entities]) observe(source);
    const sources = [...observed.values()];
    for (const source of sources) {
      present.add(source.id);
      let entity = core.entities[source.id];
      const fresh = !entity || entity.uuid !== source.uuid;
      if (fresh) entity = bot.entities[source.id] = new Entity(source.id);
      const metadata = metadataObservations.get(source.uuid)!;
      if ((fresh || hydrated.get(entity) !== source || metadata.length > 1) && hydrate(entity, source, metadata) && !fresh) moved.push(entity);
      if (source.id === next.body.id) {
        bot.entity = entity;
        bot.username = source.name;
      } else if (fresh) spawned.push(entity);
    }
    for (const [id, entity] of Object.entries(bot.entities)) {
      if (!present.has(Number(id))) {
        entity.isValid = false;
        delete bot.entities[Number(id)];
        gone.push(entity);
      }
    }
    for (const source of sources) {
      const entity = bot.entities[source.id];
      // Missing observations stay undefined, distinct from no vehicle. Do not
      // invent entities or erase passenger positions at the cache boundary.
      entity.passengers = (source.passengers ?? []).map(id => bot.entities[id]);
      entity.vehicle = source.vehicle == null ? null : bot.entities[source.vehicle];
    }
    bot.vehicle = bot.entity.vehicle;
    bot.fireworkRocketDuration = 0;
    if (bot.entity.elytraFlying) for (const source of sources) {
      if (source.fireworkAttachedTo === next.body.id && source.fireworkTicksRemaining! > 0)
        bot.fireworkRocketDuration = Math.max(bot.fireworkRocketDuration, source.fireworkTicksRemaining!);
    }
    bot.owner = next.localPlayer.name;
    const presentPlayers = new Set();
    const joined: Bot['players'][string][] = [], left: Bot['players'][string][] = [];
    for (const source of next.players ?? []) {
      presentPlayers.add(source.username);
      let player = bot.players[source.username];
      if (!player || player.uuid !== source.uuid) {
        player = bot.players[source.username] = {} as Bot['players'][string];
        joined.push(player);
      }
      const key = JSON.stringify(source);
      if (playerKeys.get(player) !== key) {
        Object.assign(player, source, { displayName: new ChatMessage(source.displayName) });
        playerKeys.set(player, key);
      }
      player.entity = Object.values(bot.entities).find(entity => entity.uuid === source.uuid) ?? null;
    }
    for (const [username, player] of Object.entries(bot.players)) {
      if (presentPlayers.has(username)) continue;
      delete bot.players[username];
      left.push(player);
    }
    const game: Game = { minY: next.minY, height: next.height, dimension: next.dimension.replace(/^minecraft:/, ''),
      // Commands are a permission on top of Creative, not a game mode.
      gameMode: next.hands.mode === 'creative_commands' ? 'creative' : next.hands.mode as Game['gameMode'] };
    for (const key of ['difficulty', 'hardcore'] as const)
      if (next.worldState?.[key] !== undefined) Object.assign(game, { [key]: next.worldState[key] });
    Object.assign(bot.game ??= {} as Bot['game'], game);
    const spawn = next.worldState?.spawnPoint;
    if (spawn) {
      if (bot.spawnPoint) bot.spawnPoint.set(spawn.x, spawn.y, spawn.z);
      else bot.spawnPoint = vector(spawn);
    }
    if (next.hands.experience) Object.assign(bot.experience ??= {} as Bot['experience'], { level: next.hands.experience.level,
      progress: next.hands.experience.progress, points: next.hands.experience.total });
    bot.quickBarSlot = inventory.selection() ?? next.hands.selected;
    const menu = next.hands.menu;
    const inventorySlots: (StackObservation | null)[] = Array.from({ length: 46 }, () => null);
    for (const entry of next.hands.inventory) inventorySlots[windowSlot(entry.slot)] = entry;
    if (menu.type === 'minecraft:inventory') {
      for (const entry of menu.slots) inventorySlots[entry.slot] = entry;
    }
    const windowEvents = hydrateWindow(bot.inventory, inventorySlots, menu.carried, menu.generation);
    const previousWindow = bot.currentWindow;
    if (menu.type === 'minecraft:inventory') bot.currentWindow = null;
    else {
      if (!previousWindow || previousWindow.type !== menu.type
          || windowKeys.get(previousWindow)?.generation !== menu.generation) {
        // Where the player's 36 storage slots sit in the menu: a mod's may put more slots after them, or armor before.
        const own = menu.slots.filter(entry => entry.role === 'inventory' && entry.inventorySlot! < 36).map(entry => entry.slot);
        const opened = createWindow(menu.type, menu.titleNbt ?? menu.title ?? '', { slots: menu.slots.length,
          inventory: own.length ? { start: own[0], end: own[own.length - 1] } : { start: menu.slots.length, end: menu.slots.length - 1 } });
        if (!opened) throw new Error(`Unknown native window type ${menu.type}`);
        bot.currentWindow = opened;
      }
      windowEvents.push(...hydrateWindow(bot.currentWindow!, menu.slots, menu.carried, menu.generation));
    }
    bot.entity.equipment = [bot.heldItem, bot.inventory.slots[45], bot.inventory.slots[8],
      bot.inventory.slots[7], bot.inventory.slots[6], bot.inventory.slots[5]];
    bot.usingHeldItem = next.hands.usingItem;
    const stateEvents = updateState(next);
    scoreboards.update(next.scoreboard);
    bossBars.update(next.bossBars);
    inventory.syncWindow(bot.currentWindow ?? bot.inventory, menu);
    // A native frame changes all slots/cursor together. Listeners must see the
    // complete inventory and container state, including held equipment.
    for (const [window, slot, before, after] of windowEvents) emitWindow(window, 'updateSlot', slot, before, after);
    if (previousWindow && previousWindow !== bot.currentWindow) inventory.windowClosed(previousWindow);
    for (const [name, ...args] of stateEvents) emit(name, ...args);
    for (const [before, position] of changed) {
      const after = bot.blockAt(position);
      blockEvents.blockUpdated(before, after);
      emit('blockUpdate', before, after);
    }
    for (const position of blockEntityPositions.values()) emit('blockEntityData', bot.blockAt(position));
    for (const [name, ...args] of blockEvents.update(next.blockEvents)) emit(name, ...args);
    if (streamed) {
      for (const entity of spawned) emit('entitySpawn', entity);
      for (const entity of gone) emit('entityGone', entity);
      for (const entity of moved) {
        if (entity === bot.entity) emit('move');
        else emit('entityMoved', entity);
      }
      for (const player of joined) emit('playerJoined', player);
      for (const player of left) emit('playerLeft', player);
      // A frame can cover several ticks when the script falls behind; tick counts still follow the game.
      for (let tick = Math.max(lastPhysicsTick, next.tick - 20); tick < next.tick; tick++) emit('physicsTick');
      lastPhysicsTick = next.tick;
      lastFrameAt = Date.now();
      framesSeen++;
      for (const wait of tickWaits) if (wait.tick <= next.tick) { tickWaits.delete(wait); wait.resolve(); }
    }
    for (const event of next.entityEvents ?? []) {
      if (event.name === 'forcedMove') { emit('forcedMove'); continue; }
      const subject = bot.entities[event.subject], cause = event.cause == null ? undefined : bot.entities[event.cause];
      emit(event.name, subject, cause);
    }
    for (const sound of next.sounds ?? []) {
      emit('soundEffectHeard', sound.name, vector(sound.position), sound.volume, sound.pitch);
    }
    for (const particle of next.particles ?? []) {
      const type = registry.particlesByName[particle.name];
      if (!type) throw new Error(`Unknown native particle type: ${particle.name}`);
      emit('particle', Particle.fromNetwork({ ...particle, particle: { type: type.id } }));
    }
    for (const entry of next.messages ?? []) {
      if (entry.kind === 'title') {
        emit('title', new ChatMessage(entry.message).toString(), entry.type);
        continue;
      }
      if (entry.kind === 'title_times') {
        emit('title_times', entry.fadeIn, entry.stay, entry.fadeOut);
        continue;
      }
      if (entry.kind === 'title_clear') { emit('title_clear'); continue; }
      const message = new ChatMessage(entry.message);
      emit('message', message, entry.position, entry.sender ?? null, entry.verified);
      emit('messagestr', message.toString(), entry.position, message, entry.sender ?? null, entry.verified);
      // Player and body speech, and whispers to this body, as Mineflayer's chat and whisper events.
      const kind = message.translate === 'chat.type.text' ? 'chat' : message.translate === 'commands.message.display.incoming' ? 'whisper' : null;
      if (kind && entry.position === 'chat' && message.with?.length === 2) {
        const username = Object.values(bot.players).find(player => player.uuid === entry.sender)?.username ?? message.with[0].toString();
        emit(kind, username, message.with[1].toString(), message.translate, message, null);
      }
      dispatchMessage(message.toString());
    }
    for (const wait of stateWaits) {
      const ready = 'revision' in wait ? next.revision >= wait.revision : next.completedActionSequence >= wait.sequence;
      if (ready) { stateWaits.delete(wait); wait.resolve(); }
    }
  }
  function hydrateWindow(window: Window, entries: (StackObservation | null)[], carried: StackObservation, generation: number) {
    const changes: [Window, number, ObservedItem | null, ObservedItem | null][] = [];
    let keys = windowKeys.get(window);
    if (!keys) { keys = []; windowKeys.set(window, keys); }
    keys.generation = generation;
    for (let slot = 0; slot < window.slots.length; slot++) {
      const entry = entries[slot];
      const key = entry && entry.count > 0 ? entry.itemKey : null;
      if (keys[slot] !== key) {
        keys[slot] = key;
        const before = window.slots[slot], after = entry ? item(entry) : null;
        if (after) after.slot = slot;
        window.slots[slot] = after;
        changes.push([window, slot, before, after]);
      }
    }
    if (keys.carried !== carried.itemKey) {
      keys.carried = carried.itemKey;
      window.selectedItem = item(carried);
    }
    return changes;
  }
  const inventory = installInventory(bot, { action, Item, snapshot: () => snapshot, decodeItem: item,
    isKnownActionError: error => error instanceof NativeActionError,
    assertActive() {
      if (snapshot.session !== initial.session || snapshot.body.uuid !== initial.body.uuid || !bot.entity.isValid)
        throw new Error('Your character or the world session changed');
    },
  });
  const { dispatchMessage, methods: patternMethods, awaiting: awaitingMessage } = installChatPatterns(bot, emit);
  update(initial);
  const actions = installActions(bot, { request, action, digTime, waitForActionState, snapshot: () => snapshot,
    enqueueControl: inventory.enqueueControl, drainControls: inventory.drainControls,
    isKnownActionError: error => error instanceof NativeActionError,
    emit });
  async function drainControls() { await inventory.drainControls(); await actions.drainControls(); await behaviorSet; }
  lastPhysicsTick = initial.tick;
  const recipeMethods = installRecipeQueries(bot, recipeFactory);
  const porcelainMethods = installPorcelain(bot, inventory.transferStack, Item, action, entity => hydrated.get(entity)?.thrower);
  const buildingMethods = building.methods;
  Object.assign(bot, buildingMethods);
  const packMethods = installPacks(request, recipeFactory.setRecipes);
  Object.assign(bot, packMethods);
  // Each method group is the object its installer actually attached. Check their
  // combined surface independently of the reference used during construction.
  type Installed = typeof core & typeof stationMethods & typeof entityMethods & typeof worldMethods
    & typeof columns.methods & typeof patternMethods & typeof scoreboards.methods & typeof bossBars.methods
    & typeof recipeMethods & typeof porcelainMethods & typeof buildingMethods & typeof packMethods & typeof actions.methods & typeof inventory.methods
    & { creative: typeof inventory.methods.creative & typeof actions.creativeMethods;
        settings: typeof settings; heldItem: ReturnType<typeof heldItem>; tablist: typeof tablist }
    // Observed state, assigned by update() and installState.
    & Pick<Bot, 'entity' | 'username' | 'owner' | 'vehicle' | 'fireworkRocketDuration' | 'usingHeldItem' | 'game' | 'health' | 'food' | 'foodSaturation'
      | 'time' | 'isRaining' | 'rainState' | 'thunderState'>;
  const published: Bot = bot satisfies Bot;
  // A subset of Node's fs/promises; the host confines paths to the agent's working folder.
  const encoding = (options?: string | { encoding?: string | null } | null) => {
    const value = typeof options === 'string' ? options : options?.encoding;
    if (value != null && value !== 'utf8' && value !== 'utf-8') throw new TypeError('Only utf8 text or raw bytes are supported');
    return value;
  };
  const fs: ScriptGlobals['fs'] = {
    async readFile(path: string, options?: string | { encoding?: string | null } | null) {
      if (encoding(options)) return (await request<{ text: string }>('readFile', { path, text: true })).text;
      return Buffer.from((await request<{ base64: string }>('readFile', { path })).base64, 'base64');
    },
    async writeFile(path: string, data: string | Uint8Array, options?: string | { encoding?: string | null } | null) {
      encoding(options);
      if (typeof data !== 'string' && data.length > 2_000_000) throw new RangeError('Scripts write bytes up to 2.0 MB');
      await request('writeFile', typeof data === 'string' ? { path, text: data } : { path, base64: Buffer.from(data).toString('base64') });
    },
  } as ScriptGlobals['fs'];
  const globals: ScriptGlobals = { bot: guardBot(published), Vec3, Item, ChatMessage, MessageBuilder: ChatMessage.MessageBuilder, fs };
  return { ...globals, update, drainControls, cadence, arrived: columns.arrived };
}
