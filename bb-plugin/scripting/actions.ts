import { noLook } from './guard.js';
import { Vec3 } from 'vec3';
import type { Bot, Block, Item, Entity, PlaceOptions } from './api/index.js';

export type NativeReply = {
  id: string;
  status: string;
  sequence: number;
  detail?: string;
  position?: Vec3;
  result?: { status?: string; reason?: string; spawnedEntities?: string[]; matches: string[]; feedback: string[]; results: { success: boolean; result: number }[] };
};
type Active = {
  id: string | null;
  terminal: boolean;
  cancelRequested: boolean;
  control: Promise<NativeReply | void> | null;
  controlError?: unknown;
  cancelSent?: boolean;
  stopTracked?: boolean;
  done: Promise<void>;
};
type Movement = { id: string | null; stopRequested: boolean; done: Promise<void> };
type ActionDeps = {
  request: (operation: string, args: object) => Promise<NativeReply>;
  waitForActionState: (result: NativeReply) => Promise<void>;
  action: (args: object) => Promise<NativeReply>;
  digTime: (block: Block, held: number | null, creative: boolean, water: boolean, airborne: boolean, enchants: { name?: string; lvl: number }[], effects: Entity['effects']) => number;
  snapshot: () => { session: string; hands: { blockInteractionRange: number; mode: string } };
  enqueueControl: (args: object) => void;
  drainControls?: () => Promise<void>;
  isKnownActionError?: (error: unknown) => boolean;
  emit: (event: string, error: Error) => void;
};
const axes = ['x', 'y', 'z'] as const;
const faces = ['down', 'up', 'north', 'south', 'west', 'east'];
const normals = [new Vec3(0,-1,0), new Vec3(0,1,0), new Vec3(0,0,-1), new Vec3(0,0,1), new Vec3(-1,0,0), new Vec3(1,0,0)];
// Minecraft's reasons start with a snake_case word, sometimes followed by an explanation.
// A null block is most often blockAt's answer for a cell you can't see.
export const NO_BLOCK = "no block given (null): bot.blockAt returns null for cells outside the chunks around you that you can see, so go closer and read it again";
export const reason = (detail = '') => /^[a-z0-9_]+/.exec(detail)?.[0] ?? '';
export const explain = (detail = '') => reason(detail) !== 'block_is_warded' ? detail
  : `${detail === 'block_is_warded' ? 'block_is_warded: inside a ward' : detail} - ask a player to turn it off, or work elsewhere.`;
const failure = (code: string, message: string, detail?: string) =>
  Object.assign(new Error(detail ? message.replace(detail, () => explain(detail)) : message), { name: 'ActionError', code, ...(detail != null ? { reason: reason(detail), detail } : {}) });
function need(valid: unknown, code: string, message: string, detail?: string): asserts valid { if (!valid) throw failure(code, message, detail); }
function vector(value: { x: number; y: number; z: number } | undefined, label: string) {
  need(value && axes.every(axis => Number.isFinite(value[axis])), 'InvalidVector', `Invalid ${label}`);
  return new Vec3(value.x, value.y, value.z);
}
function faceIndex(value: { x: number; y: number; z: number }) {
  const v = vector(value, 'face vector');
  const index = normals.findIndex(normal => normal.equals(v));
  need(index >= 0, 'InvalidFace', 'Expected one of the six cardinal face vectors');
  return index;
}
function forceValue(force: boolean | 'ignore' | undefined) {
  need(force == null || typeof force === 'boolean' || force === 'ignore', 'InvalidForceLook', 'forceLook must be boolean or ignore');
  return force ?? false;
}

export function installActions(bot: Bot, { request, waitForActionState, action, digTime, snapshot, enqueueControl, drainControls = async () => {}, isKnownActionError = () => false, emit }: ActionDeps) {
  const session = snapshot().session;
  let activeDig: Active | undefined, activeConsume: Active | undefined, activeFishing: Active | undefined, targetOwner: Active | undefined, poisoned: unknown, controlFailure: unknown;
  const stops = new Set<Promise<void>>();
  bot.targetDigBlock = null;
  // A control the game refused is reported once, at the next call, so a script can catch it and go on.
  function reportControlFailure() {
    if (!controlFailure) return;
    const failure = controlFailure;
    controlFailure = undefined;
    throw failure;
  }
  function ready() {
    if (poisoned) throw poisoned;
    reportControlFailure();
    need(snapshot().session === session, 'WorldChanged', 'The native world session changed');
  }
  // A message to an agent that its script didn't wait for: what the script does next waits for it instead.
  let speaking: Promise<void> = Promise.resolve();
  async function native(operation: string, args: object) {
    await speaking;
    noLook('act');
    ready();
    try { return await request(operation, args); }
    catch (error) { if (!isKnownActionError(error)) poisoned = error; throw error; }
  }
  async function perform(args: object) {
    await speaking;
    ready(); await drainControls(); ready();
    let result;
    try { result = await action(args); }
    catch (error) { if (!isKnownActionError(error)) poisoned = error; throw error; }
    need(result.result?.status !== 'failed', 'NativeInteractionFailed', `Interaction failed: ${explain(result.result?.reason ?? 'Minecraft refused it')}`);
    return result;
  }
  function observed(block: Block) {
    need(block != null, 'BlockUnavailable', NO_BLOCK);
    const position = vector(block.position, 'block position');
    need(axes.every(axis => Number.isSafeInteger(position[axis])), 'InvalidBlock', 'Block position must be integral');
    const current = bot.blockAt(position);
    need(current, 'BlockUnavailable', `${position} is outside the chunks around you that you can see now; go closer`);
    // The same block in another state is still the block that was meant: a lever clicked twice, a door opened since.
    need(current.type === block.type, 'BlockChanged', `The ${block.name} you read at ${position} is ${current.name} now; read it again with bot.blockAt`);
    return { position, expectedStateId: current.stateId };
  }
  function eyes() {
    return vector(bot.entity.eyePosition, 'body eye position');
  }
  function miningEnchants(item: Item | null) {
    const value = item?.enchants as { enchantments?: { id: number; level: number }[] } | { name?: string; lvl: number }[] | undefined;
    if (Array.isArray(value)) return value;
    const names = bot.nativeRegistries?.['minecraft:enchantment'];
    return (value?.enchantments ?? []).map(entry => ({ name: names?.[entry.id], lvl: entry.level }));
  }
  const botDigTime: Bot['digTime'] = block => {
    need(block && Number.isInteger(block.stateId), 'InvalidBlock', 'digTime requires a Block');
    const held = bot.heldItem, helmet = bot.inventory.slots[5];
    return digTime(block, held?.type ?? null, bot.game.gameMode === 'creative',
      ['water','flowing_water'].includes(bot.blockAt(eyes())?.name ?? ''), !bot.entity.onGround,
      [...miningEnchants(held), ...miningEnchants(helmet)], bot.entity.effects);
  };
  // How long this block takes to mine holding that item, or the bare hand.
  function timeWith(block: Block, item: Item | null) {
    return digTime(block, item?.type ?? null, bot.game.gameMode === 'creative',
      ['water','flowing_water'].includes(bot.blockAt(eyes())?.name ?? ''), !bot.entity.onGround,
      [...miningEnchants(item), ...miningEnchants(bot.inventory.slots[5])], bot.entity.effects);
  }
  // The fastest tool to mine this block with that still drops it, or the bare hand.
  const tool: Bot['tool'] = {
    equipForBlock: async (block, options = {}) => {
      need(block && Number.isInteger(block.stateId), 'InvalidBlock', 'equipForBlock requires a Block');
      const time = (item: Item | null) => timeWith(block, item);
      const choices = [null, ...bot.inventory.items()].filter(item => block.canHarvest(item?.type ?? null));
      if (!choices.length) {
        need(!options.requireHarvest, 'NoHarvestTool', `Nothing in the inventory can harvest ${block.name}; it would drop nothing`);
        return;
      }
      const best = choices.reduce((a, b) => time(b) < time(a) ? b : a);
      if (best && bot.heldItem?.type !== best.type) await bot.equip(best, 'hand');
    },
  };
  const canDigBlock: Bot['canDigBlock'] = block => {
    if (!block?.diggable || !block.position) return false;
    const current = bot.blockAt(block.position);
    if (!current || current.stateId !== block.stateId) return false;
    const range = snapshot().hands.blockInteractionRange;
    need(Number.isFinite(range) && range >= 0, 'MissingNativeReach', 'Native block interaction range is unavailable');
    const eye = eyes(), pos = block.position;
    // Native Player.canInteractWithBlock measures eye distance to the block AABB.
    const distance = axes.reduce((sum, axis) => sum + Math.max(pos[axis] - eye[axis], 0, eye[axis] - pos[axis] - 1) ** 2, 0);
    return distance < range * range;
  };
  function cancel(active: Active | undefined) {
    if (!active || active.terminal || active.cancelRequested) return;
    active.cancelRequested = true;
    if (active.id) sendCancel(active);
  }
  function sendCancel(active: Active) {
    if (active.cancelSent || active.terminal) return;
    active.cancelSent = true;
    // Capture rejection immediately; do not leave a control promise unhandled
    // while the independent terminal wait is pending.
    active.control = native('cancelAction', { id: active.id }).catch(error => { active.controlError = error; });
  }
  const stopDigging: Bot['stopDigging'] = () => {
    const active = activeDig;
    if (!active || active.terminal || active.stopTracked) return;
    active.stopTracked = true; cancel(active);
    const stopped = active.done.catch(error => {
      if (error.code !== 'DiggingAborted') throw error;
    });
    stops.add(stopped);
    stopped.then(() => stops.delete(stopped), error => { stops.delete(stopped); controlFailure = error; });
  };
  // Java mines a face the body can see. Mineflayer's third digFace argument is accepted and ignored.
  const dig: Bot['dig'] = (block, forceLook) => {
    let target, force;
    try {
      ready(); target = observed(block); force = forceValue(forceLook);
      need(bot.digTime(block) !== Infinity, 'UnbreakableBlock', `dig time for ${block.name} is Infinity`);
    } catch (error) { return Promise.reject(error); }
    const previous = activeDig;
    cancel(previous);
    const active: Active = { id: null, terminal: false, cancelRequested: false, control: null, done: Promise.resolve() };
    activeDig = active;
    active.done = (async () => {
      try {
        if (previous) await previous.done.catch(() => {});
        ready(); await drainControls(); ready();
        if (active.cancelRequested) throw failure('DiggingAborted', 'Digging aborted');
        // A held item that doesn't help with this block, like a sword on stone, gives way to the best tool.
        const held = bot.heldItem;
        if (!held || !block.canHarvest(held.type) || timeWith(block, held) >= timeWith(block, null)) {
          await tool.equipForBlock(block);
          ready();
        }
        target = observed(block);
        targetOwner = active; bot.targetDigBlock = block;
        const started = await native('startAction', { type: 'mine', ...target, forceLook: force });
        if (typeof started?.id !== 'string' || !started.id) {
          poisoned = failure('InvalidNativeReply', 'Native mine start did not return an action ID'); throw poisoned;
        }
        active.id = started.id;
        if (active.cancelRequested) sendCancel(active);
        const result = await native('awaitAction', { id: active.id });
        if (typeof result?.status !== 'string' || !Number.isSafeInteger(result.sequence) || result.sequence < 0) {
          poisoned = failure('InvalidNativeReply', 'Native mine wait did not return a sequenced terminal result'); throw poisoned;
        }
        active.terminal = true;
        await active.control;
        ready();
        try { await waitForActionState(result); }
        catch (error) { poisoned = error; throw error; }
        ready();
        if (active.controlError && result.status !== 'completed') throw active.controlError;
        if (result.status === 'cancelled' || (active.cancelRequested && result.status !== 'completed'))
          throw failure('DiggingAborted', 'Digging aborted');
        need(result.status === 'completed', 'NativeDigFailed', `Native digging failed: ${result.detail ?? result.status}`, result.detail);
        const after = bot.blockAt(target.position);
        need(after && after.stateId !== target.expectedStateId, 'DigNotVerified', 'Native dig did not expose a changed target block');
      } finally {
        active.terminal = true;
        if (targetOwner === active) { targetOwner = undefined; bot.targetDigBlock = null; }
        if (activeDig === active) activeDig = undefined;
      }
    })();
    return active.done;
  };
  const look: Bot['look'] = async (yaw, pitch, force = false) => {
    need(Number.isFinite(yaw) && Number.isFinite(pitch) && pitch >= -Math.PI / 2 && pitch <= Math.PI / 2,
      'InvalidLook', 'Expected finite yaw and pitch in [-pi/2, pi/2]');
    need(typeof force === 'boolean', 'InvalidLook', 'Look force must be boolean');
    await perform({ type: 'look', yaw, pitch, force });
  };
  const lookAt: Bot['lookAt'] = async (point, force = false) => {
    const delta = vector(point, 'look point').minus(eyes());
    await bot.look(Math.atan2(-delta.x, -delta.z), Math.atan2(delta.y, Math.hypot(delta.x, delta.z)), force);
  };
  function place(referenceBlock: Block, faceVector: Vec3, options: PlaceOptions, verify: boolean, entityPlacement: true): Promise<string[]>;
  function place(referenceBlock: Block, faceVector: Vec3, options: PlaceOptions, verify: boolean, entityPlacement?: false): Promise<Vec3>;
  async function place(referenceBlock: Block, faceVector: Vec3, options: PlaceOptions, verify: boolean, entityPlacement = false) {
    const reference = observed(referenceBlock), index = faceIndex(faceVector), normal = normals[index];
    const force = forceValue(options.forceLook);
    need(options.offhand ? bot.inventory.slots[45] : bot.heldItem, 'EmptyHand', 'Must be holding an item to place');
    let cursor = new Vec3(.5 + normal.x * .5, .5 + normal.y * .5, .5 + normal.z * .5);
    need(options.half == null || options.half === 'top' || options.half === 'bottom', 'InvalidPlacement', 'half must be top or bottom');
    if (cursor.y === .5) cursor.y += options.half === 'top' ? .25 : options.half === 'bottom' ? -.25 : 0;
    if (options.delta) cursor = vector(options.delta, 'placement cursor');
    need(axes.every(axis => cursor[axis] >= 0 && cursor[axis] <= 1), 'InvalidPlacement', 'Placement cursor must be block-local');
    need(options.swingArm == null || ['left','right'].includes(options.swingArm), 'InvalidPlacement', 'Invalid swing arm');
    const destination = reference.position.plus(normal), before = verify ? bot.blockAt(destination) : null;
    if (verify) need(before, 'BlockUnavailable', 'Placement destination is outside the loaded snapshot');
    const result = await perform({ type: entityPlacement ? 'place_entity' : 'place', ...reference, face: faces[index],
      // An entity goes where the mod finds the face in reach and view, unless a point is asked for.
      ...(entityPlacement && !options.delta ? {} : { cursorPos: cursor }), forceLook: force,
      offhand: !!options.offhand, ...(options.swingArm ? { swingArm: options.swingArm, showHand: options.showHand ?? true } : {}),
      ...(verify ? { expectedDestination: destination } : {}) });
    if (entityPlacement) return result.result?.spawnedEntities ?? [];
    if (verify) {
      const after = bot.blockAt(destination);
      need(after && after.stateId !== before!.stateId, 'PlacementNotVerified', 'Native placement did not change the requested destination');
    }
    return referenceBlock.position;
  }
  const _genericPlace: Bot['_genericPlace'] = (block, face, options = {}) => place(block, face, options, false);
  const _placeBlockWithOptions: Bot['_placeBlockWithOptions'] = async (block, face, options = {}) => { await place(block, face, options, true); };
  const placeBlock: Bot['placeBlock'] = (block, face) => bot._placeBlockWithOptions(block, face, { swingArm: 'right' });
  const _placeEntityWithOptions: Bot['_placeEntityWithOptions'] = async (block, face, options = {}) => {
    const held = options.offhand ? bot.inventory.slots[45] : bot.heldItem;
    need(held, 'EmptyHand', 'Must be holding an item to place an entity');
    const name = held.name;
    const boat = /_(boat|raft)$/.test(name);
    const egg = name.endsWith('_spawn_egg');
    // Minecarts, item frames and paintings are entities named as their items.
    need(boat || egg || /^(armor_stand|end_crystal|(\w+_)?minecart|(glow_)?item_frame|painting)$/.test(name), 'InvalidEntityItem', 'Item does not place a supported entity');
    const ids = await place(block, face, { ...options, swingArm: options.swingArm ?? (options.offhand ? 'left' : 'right') }, false, true);
    const matches = Object.values(bot.entities).filter(entity => ids.includes(entity.uuid) &&
      (boat ? ['boat', 'chest_boat'].includes(entity.name) : egg ? entity.name === held.spawnEggMobName : entity.name === name));
    need(matches.length === 1, 'EntityPlacementNotVerified', 'Native placement did not expose exactly one matching new entity');
    return matches[0];
  };
  const placeEntity: Bot['placeEntity'] = (block, face) => bot._placeEntityWithOptions(block, face);
  const activateBlock: Bot['activateBlock'] = async (block, direction, cursorPos) => {
    const reference = observed(block);
    // Without a direction, Minecraft uses whichever face the body can see.
    if (direction == null && cursorPos == null) { await perform({ type: 'interact', ...reference }); return; }
    const face = faceIndex(direction ?? new Vec3(0,1,0));
    const cursor = vector(cursorPos ?? new Vec3(.5,.5,.5), 'block cursor');
    need(axes.every(axis => cursor[axis] >= 0 && cursor[axis] <= 1), 'InvalidCursor', 'Block cursor must be block-local');
    await perform({ type: 'interact', ...reference, face: faces[face], cursorPos: cursor });
  };
  function entityId(entity: Entity) {
    need(typeof entity?.uuid === 'string' && entity.uuid.length, 'InvalidEntity', 'Expected an entity with a native UUID');
    return entity.uuid;
  }
  const activateEntity: Bot['activateEntity'] = async entity => { await perform({ type: 'interact', entity: entityId(entity) }); };
  const activateEntityAt: Bot['activateEntityAt'] = async (entity, position) => {
    const id = entityId(entity), point = vector(position, 'entity interaction point');
    await perform({ type: 'interact', entity: id, entityAt: point.minus(vector(entity.position, 'entity position')) });
  };
  function control(args: object) { ready(); enqueueControl(args); }
  const attack: Bot['attack'] = (entity, swing = true) => { control({ type: 'attack', entity: entityId(entity), swing: !!swing }); };
  const swingArm: Bot['swingArm'] = (arm = 'right', showHand = true) => {
    control({ type: 'swing', offhand: arm !== 'right', showHand: !!showHand });
  };
  const updateSign: Bot['updateSign'] = (block, text, back = false) => {
    const lines = text.split('\n');
    if (lines.length > 4 || lines.some(line => line.length > 45)) {
      emit('error', new Error('Signs require at most four lines of 45 characters')); return;
    }
    while (lines.length < 4) lines.push('');
    control({ type: 'update_sign', ...observed(block), lines, front: !back });
  };
  const mount: Bot['mount'] = entity => { control({ type: 'interact', entity: entityId(entity), forceLook: 'ignore' }); };
  const moveVehicle: Bot['moveVehicle'] = (left, forward) => {
    need(Number.isFinite(left) && Number.isFinite(forward), 'InvalidVehicleInput', 'Vehicle inputs must be finite numbers');
    control({ type: 'vehicle_control', left: Math.max(-1, Math.min(1, left)), forward: Math.max(-1, Math.min(1, forward)) });
  };
  const dismount: Bot['dismount'] = () => {
    if (!bot.vehicle) return;
    control({ type: 'dismount' });
  };
  const activateItem: Bot['activateItem'] = (offhand = false) => { control({ type: 'use', offhand: !!offhand }); };
  const deactivateItem: Bot['deactivateItem'] = () => {
    if (!activeConsume || activeConsume.terminal) { control({ type: 'release' }); return; }
    const active = activeConsume;
    cancel(active);
    const stopped = active.done.catch(error => { if (error.code !== 'ConsumptionAborted') throw error; });
    stops.add(stopped);
    stopped.then(() => stops.delete(stopped), error => { stops.delete(stopped); controlFailure = error; });
  };
  const consume: Bot['consume'] = () => {
    const previous = activeConsume;
    cancel(previous);
    const active: Active = { id: null, terminal: false, cancelRequested: false, control: null, done: Promise.resolve() };
    activeConsume = active;
    active.done = (async () => {
      try {
        if (previous) await previous.done.catch(() => {});
        ready(); await drainControls(); ready();
        if (active.cancelRequested) throw failure('ConsumptionAborted', 'Consumption aborted');
        const started = await native('startAction', { type: 'consume' });
        if (typeof started?.id !== 'string' || !started.id) {
          poisoned = failure('InvalidNativeReply', 'Native consumption start did not return an action ID'); throw poisoned;
        }
        active.id = started.id;
        if (active.cancelRequested) sendCancel(active);
        const result = await native('awaitAction', { id: active.id });
        if (!Number.isSafeInteger(result?.sequence) || result.sequence < 0 || typeof result.status !== 'string') {
          poisoned = failure('InvalidNativeReply', 'Native consumption wait did not return a terminal sequence'); throw poisoned;
        }
        active.terminal = true;
        await active.control;
        try { await waitForActionState(result); } catch (error) { poisoned = error; throw error; }
        ready();
        if (active.controlError && result.status !== 'completed') throw active.controlError;
        if (active.cancelRequested && result.status !== 'completed') throw failure('ConsumptionAborted', 'Consumption aborted');
        need(result.status === 'completed', 'ConsumptionFailed', `Native consumption failed: ${result.detail ?? result.status}`, result.detail);
      } finally {
        active.terminal = true;
        if (activeConsume === active) activeConsume = undefined;
      }
    })();
    return active.done;
  };
  const startFlying: Bot['creative']['startFlying'] = () => { control({ type: 'creative_flying', state: true }); };
  const elytraFly: Bot['elytraFly'] = async () => { await perform({ type: 'elytra_fly' }); };
  const stopFlying: Bot['creative']['stopFlying'] = () => { control({ type: 'creative_flying', state: false }); };
  let activeMovement: Movement | undefined;
  // A null destination follows the entity in extra.
  function moveTo(destination: Vec3 | null, type: 'walk' | 'approach' | 'creative_fly', extra = {}) {
    let position;
    try {
      ready(); position = destination === null ? undefined : vector(destination, 'movement destination');
      need(!activeMovement, 'MovementAlreadyRunning', 'Await or stop the current movement first');
    } catch (error) { return Promise.reject(error); }
    const active: Movement = { id: null, stopRequested: false, done: Promise.resolve() };
    activeMovement = active;
    active.done = (async () => {
      try {
        await drainControls(); ready();
        if (active.stopRequested) throw failure('MovementStopped', 'Movement stopped before starting');
        const started = await native('startAction', { type, ...(position ? { position } : {}), ...extra });
        need(typeof started.id === 'string', 'InvalidNativeReply', 'Movement start lacks an action ID');
        active.id = started.id;
        if (active.stopRequested) await native('stopMovement', { id: active.id });
        const result = await native('awaitAction', { id: active.id });
        await waitForActionState(result);
        const arrived = { walk: 'arrived', approach: 'in_reach', creative_fly: 'flight_arrived' }[type];
        if (result.detail === 'movement_stopped') throw failure('MovementStopped', 'Movement stopped');
        if (result.status !== 'completed' || result.detail !== arrived)
          throw Object.assign(failure('MovementFailed', `Movement ${result.status}: ${result.detail}`, result.detail),
            { status: result.status, position: result.position });
      } finally { if (activeMovement === active) activeMovement = undefined; }
    })();
    return active.done;
  }
  const botMoveTo: Bot['moveTo'] = destination => moveTo(destination, 'walk');
  // Walk until the block is within reach with a face in view, ready to dig or use. With a face
  // vector, that face must be in view and the body stays off the cell in front of it, ready to place.
  // An entity is chased as it moves, until it's close enough to hit or use.
  const approach: Bot['approach'] = (target, faceVector) => {
    let extra;
    try {
      need(target != null, 'BlockUnavailable', NO_BLOCK);
      if (target && 'uuid' in target) return moveTo(null, 'approach', { entity: entityId(target) });
      extra = faceVector == null ? {} : { face: faces[faceIndex(faceVector)] };
    } catch (error) { return Promise.reject(error); }
    return moveTo(target && 'position' in target ? target.position : target, 'approach', extra);
  };
  const flyTo: Bot['creative']['flyTo'] = destination => moveTo(destination, 'creative_fly');
  const findPath: Bot['findPath'] = async goal => {
    ready();
    need(!activeMovement, 'MovementAlreadyRunning', 'Await or stop the current movement first');
    // Plan from the state earlier controls (such as startFlying) leave behind.
    await drainControls(); ready();
    const position = vector(goal, 'path goal');
    // A walking path starts from the ground, so a plan asked mid-hop or mid-fall waits up to 2 s to land.
    const plan = () => request('findPath', { position });
    const reply = await plan().catch(async error => {
      if (!String(error?.message).includes('not_on_ground')) throw error;
      for (let tick = 0; tick < 40 && !bot.entity.onGround && !bot.entity.isInWater && !bot.entity.isInLava; tick++) await bot.waitForTicks(1);
      ready();
      return plan();
    }) as unknown as { status: 'success' | 'partial' | 'noPath'; path: Vec3[]; end: Vec3; distance: number };
    const cell = (p: Vec3) => new Vec3(p.x, p.y, p.z);
    return { status: reply.status, path: reply.path.map(cell), end: cell(reply.end), distance: reply.distance };
  };
  const stopMoving: Bot['stopMoving'] = async () => {
    ready();
    const active = activeMovement;
    if (active) active.stopRequested = true;
    // Flush earlier synchronous controls before clearing the native inputs.
    await drainControls(); ready();
    await native('stopMovement', active?.id ? { id: active.id } : {});
    for (const name of Object.keys(heldControls) as (keyof typeof heldControls)[]) heldControls[name] = false;
    if (active) await active.done.catch(error => { if (error.code !== 'MovementStopped') throw error; });
  };
  const setCommandBlock: Bot['setCommandBlock'] = (position, command, options = {}) => {
    const pos = vector(position, 'command block position');
    need(axes.every(axis => Number.isSafeInteger(pos[axis])), 'InvalidBlock', 'Block position must be integral');
    need(typeof command === 'string' && command.length <= 32767, 'InvalidCommand', 'Command must be a string of at most 32767 characters');
    need(options && typeof options === 'object', 'InvalidOptions', 'Command block options must be an object');
    const mode = options.mode ?? 2;
    need(Number.isInteger(mode) && mode >= 0 && mode <= 2, 'InvalidCommandBlockMode', 'Command block mode must be 0, 1 or 2');
    const flags: Partial<Record<'trackOutput' | 'conditional' | 'alwaysActive', boolean>> = {};
    for (const name of ['trackOutput', 'conditional', 'alwaysActive'] as const) {
      flags[name] = options[name] ?? false;
      need(typeof flags[name] === 'boolean', 'InvalidOptions', `${name} must be boolean`);
    }
    need(['creative_commands', 'gamemaster'].includes(snapshot().hands.mode), 'CommandPermissionRequired', 'Command editing requires creative_commands or gamemaster mode');
    const block = bot.blockAt(pos);
    need(block && ['command_block', 'chain_command_block', 'repeating_command_block'].includes(block.name),
      'InvalidCommandBlock', 'The observed block is not a command block');
    control({ type: 'set_command_block', ...observed(block), command, mode, ...flags });
  };
  const command: Bot['command'] = async text => {
    need(typeof text === 'string', 'InvalidCommand', 'Command must be a string');
    const result = await perform({ type: 'chat', message: text.startsWith('/') ? text : `/${text}` });
    const { feedback, results } = result.result!;
    return { feedback, results };
  };
  const tabComplete: Bot['tabComplete'] = async (text, assumeCommand = false, sendBlockInSight = true, timeout = 5000) => {
    need(typeof text === 'string' && text.length <= 4096, 'InvalidCompletionText', 'Completion text must be a string of at most 4096 characters');
    need(Number.isInteger(timeout) && timeout > 0 && timeout <= 300000, 'InvalidTimeout', 'Completion timeout must be 1..300000ms');
    // Minecraft 1.21.1 sends only text; the other arguments are legacy fields.
    const result = await perform({ type: 'tab_complete', text, timeout });
    return result.result!.matches;
  };
  function sendChat(message: string | number, target?: string) {
    if (typeof message === 'number') message = String(message);
    need(typeof message === 'string', 'InvalidChat', 'Chat message type must be a string or number');
    if (target === undefined && message.startsWith('/')) { control({ type: 'chat', message }); return; }
    const limit = target === undefined ? 256 : 256 - (`/tell ${target} `).length;
    need(limit > 0, 'InvalidChatTarget', 'Whisper target is too long');
    for (const line of message.split('\n')) for (let i = 0; i < line.length; i += limit)
      control({ type: 'chat', message: line.slice(i, i + limit), ...(target === undefined ? {} : { target }) });
  }
  // To an agent: one line, said and given to it as a mention, awaited since it can be refused.
  async function chatTo(message: string | number, to: unknown) {
    const id = typeof to === 'string' ? to : (to as { agent?: { id?: unknown } })?.agent?.id ?? (to as { id?: unknown })?.id;
    need(typeof id === 'string' && id.length > 0, 'InvalidChatTarget', 'to is an agent: its id, a bot.agents() entry or an entity with .agent');
    // Names aren't unique, so a name is refused rather than guessed at.
    need(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id), 'InvalidChatTarget', `to takes an agent's id, not a name like "${id}": find it in bot.agents()`);
    const text = String(message).replace(/\s+/g, ' ').trim();
    need(text.length > 0, 'InvalidChat', 'Chat message is empty');
    need(text.length <= 256, 'ChatTooLong', `A message to an agent is one chat line of up to 256 characters; this is ${text.length}`);
    const sent = perform({ type: 'chat', message: text, to: id });
    speaking = sent.then(() => {}, () => {});
    await sent;
  }
  const chat = ((message: string | number, options?: { to: unknown }) => {
    if (options === undefined) { sendChat(message); return; }
    return chatTo(message, options.to);
  }) as Bot['chat'];
  const whisper: Bot['whisper'] = (target, message) => {
    need(typeof target === 'string' && target.length > 0, 'InvalidChatTarget', 'Whisper target must be a name');
    sendChat(message, target);
  };
  function bedOccupied(block: Block) {
    need(!!block && /^(?:white|orange|magenta|light_blue|yellow|lime|pink|gray|light_gray|cyan|purple|blue|brown|green|red|black)_bed$/.test(block.name),
      'InvalidBed', 'wrong block : not a bed block');
    return block.getProperties().occupied;
  }
  const sleep: Bot['sleep'] = async block => {
    need(!bot.entity.isSleeping, 'AlreadySleeping', 'already sleeping');
    need(!bedOccupied(block), 'BedOccupied', 'the bed is occupied');
    const storm = bot.isRaining && (bot.thunderState ?? 0) > 0;
    need(storm || bot.time.timeOfDay >= 12541 && bot.time.timeOfDay <= 23458, 'SleepTime', "it's not night and it's not a thunderstorm");
    const target = observed(block);
    bot.clearControlStates();
    await perform({ type: 'interact', ...target });
    need(bot.entity.isSleeping, 'SleepRejected', 'You did not fall asleep');
  };
  const wake: Bot['wake'] = async () => {
    need(bot.entity.isSleeping, 'AlreadyAwake', 'already awake');
    await perform({ type: 'wake' });
    need(!bot.entity.isSleeping, 'WakeRejected', 'You are still asleep');
  };
  const fish: Bot['fish'] = () => {
    const previous = activeFishing;
    cancel(previous);
    const active: Active = { id: null, terminal: false, cancelRequested: false, control: null, done: Promise.resolve() };
    activeFishing = active;
    active.done = (async () => {
      try {
        if (previous) await previous.done.catch(() => {});
        ready(); await drainControls(); ready();
        if (active.cancelRequested) throw failure('FishingAborted', 'Fishing cancelled');
        const started = await native('startAction', { type: 'fish' });
        if (typeof started?.id !== 'string' || !started.id) {
          poisoned = failure('InvalidNativeReply', 'Native fishing start did not return an action ID'); throw poisoned;
        }
        active.id = started.id;
        if (active.cancelRequested) sendCancel(active);
        const result = await native('awaitAction', { id: active.id });
        if (!Number.isSafeInteger(result?.sequence) || result.sequence < 0 || typeof result.status !== 'string') {
          poisoned = failure('InvalidNativeReply', 'Native fishing wait did not return a terminal sequence'); throw poisoned;
        }
        active.terminal = true;
        await active.control;
        try { await waitForActionState(result); } catch (error) { poisoned = error; throw error; }
        ready();
        if (active.controlError && result.status !== 'completed') throw active.controlError;
        if (active.cancelRequested && result.status !== 'completed') throw failure('FishingAborted', 'Fishing cancelled');
        need(result.status === 'completed', 'FishingFailed', `Native fishing failed: ${result.detail ?? result.status}`, result.detail);
      } finally {
        active.terminal = true;
        if (activeFishing === active) activeFishing = undefined;
      }
    })();
    return active.done;
  };
  const heldControls = { forward: false, back: false, left: false, right: false, jump: false, sprint: false, sneak: false };
  const setSettings: Bot['setSettings'] = options => {
    need(options !== null && typeof options === 'object' && !Array.isArray(options),
      'InvalidSettings', 'Settings must be an object');
    const keys = Reflect.ownKeys(options);
    need(keys.every(key => key === 'mainHand'), 'UnsupportedSetting', 'Only native mainHand settings are available');
    if (keys.length === 0) return;
    const mainHand = options.mainHand;
    need(mainHand === 'left' || mainHand === 'right', 'InvalidMainHand', 'mainHand must be left or right');
    control({ type: 'set_settings', settings: { mainHand } });
  };
  const setControlState: Bot['setControlState'] = (name, state) => {
    need(Object.hasOwn(heldControls, name) && typeof state === 'boolean', 'InvalidControl', 'Expected a control name and boolean state');
    if (heldControls[name] === state) return;
    control({ type: 'control', control: name, state });
    heldControls[name] = state;
  };
  const getControlState: Bot['getControlState'] = name => {
    need(Object.hasOwn(heldControls, name), 'InvalidControl', 'Unknown control name');
    return heldControls[name];
  };
  const clearControlStates: Bot['clearControlStates'] = () => { for (const name of Object.keys(heldControls) as (keyof typeof heldControls)[]) bot.setControlState(name, false); };
  const methods = {
    targetDigBlock: bot.targetDigBlock, digTime: botDigTime, tool, canDigBlock, stopDigging, dig, look, lookAt,
    _genericPlace, _placeBlockWithOptions, placeBlock, _placeEntityWithOptions, placeEntity, activateBlock,
    activateEntity, activateEntityAt, attack, swingArm, updateSign, mount, moveVehicle, dismount, activateItem,
    deactivateItem, consume, elytraFly, moveTo: botMoveTo, approach, findPath, stopMoving, setCommandBlock, command, tabComplete,
    chat, whisper, sleep, wake, fish, setSettings, setControlState, getControlState, clearControlStates,
  } satisfies Partial<Bot>;
  const creativeMethods = { startFlying, stopFlying, flyTo } satisfies Pick<Bot['creative'], 'startFlying' | 'stopFlying' | 'flyTo'>;
  Object.assign(bot, methods);
  Object.assign(bot.creative, creativeMethods);
  return { methods, creativeMethods, async drainControls() {
    while (stops.size) await Promise.allSettled([...stops]);
    // A line said to an agent is sent before the script ends even when it isn't awaited.
    await speaking;
    ready();
  } };
}
