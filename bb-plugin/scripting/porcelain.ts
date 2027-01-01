// Convenience built mostly from the public bot API: gathering dropped items, Mineflayer
// collectBlock's mine-and-gather, pillaring up, placing at a cell, chests, giving, fighting, and
// terrain slices. Failures of one target are reported and the rest still run; nothing is retried.
import { Vec3 } from 'vec3';
import type { Bot, Item, Entity, Block, ItemMatch, Recipe, Gathered } from './api/index.js';
import type { installInventory } from './inventory.js';
import type { ItemClass } from './items.js';

const failure = (code: string, message: string) => Object.assign(new Error(message), { name: 'ActionError', code });
// An action the game stopped because a creature is hurting the body. That ends the whole call, as it ends an approach:
// what to do about the attacker is the script's choice, not something to carry on past.
const attacked = (error: unknown) => (error as { reason?: string } | null)?.reason === 'attacked';

export function installPorcelain(bot: Bot, transferStack: ReturnType<typeof installInventory>['transferStack'], Item: ItemClass,
  action: (args: object) => Promise<unknown>, thrower: (entity: Entity) => number | undefined) {
  const isDrop = (entity: Entity) => entity?.isValid && !!entity.getDroppedItem?.();

  function hasDroppedItem(value: unknown): value is Entity {
    return !!(value as Partial<Entity> | null)?.getDroppedItem;
  }

  function itemMatcher(matching: ItemMatch | undefined) {
    if (matching == null) return () => true;
    if (typeof matching === 'function') return matching;
    const wanted = (Array.isArray(matching) ? matching : [matching]).map(value => {
      if (typeof value !== 'string') return value;
      const item = bot.registry.itemsByName[value.replace(/^minecraft:/, '')];
      if (!item) throw failure('InvalidMatching', `There's no item named ${value}`);
      return item.id;
    });
    if (wanted.some(id => !Number.isInteger(id))) throw failure('InvalidMatching', 'matching takes item names, item ids, an array of them, or a function of Item');
    return (item: Item) => wanted.includes(item.type);
  }

  const SIDES = [[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[0,0,1],[0,0,-1]] as const;

  // The cell a drop rests in, or will land in if it is still falling.
  function restingCell(position: Vec3) {
    // A drop lying on farmland or a slab is in the cell above it.
    const cell = position.offset(0, 0.5, 0).floored();
    for (let fall = 0; fall < 16; fall++) {
      const below = bot.blockAt(cell.offset(0, -1, 0));
      if (!below || below.boundingBox !== 'empty') break;
      cell.y--;
    }
    return cell.offset(0.5, 0, 0.5);
  }

  // Where the body can stand right beside a drop in a hole too low for it, nearest first. It picks up what is within a
  // block to its sides and half a block over its head.
  function besideDrop(position: Vec3) {
    const cell = restingCell(position), { height, position: here } = bot.entity;
    const open = (at: Vec3) => bot.blockAt(at)?.boundingBox === 'empty';
    const spots: Vec3[] = [];
    for (let down = 0; down < height + 0.5; down++) for (const [x, , z] of SIDES.filter(([, y]) => !y)) {
      const feet = cell.offset(x, -down, z);
      let room = 0;
      while (room < height && open(feet.offset(0, room, 0))) room++;
      if (room >= height && !open(feet.offset(0, -1, 0))) spots.push(feet);
    }
    return spots.sort((a, b) => a.distanceTo(here) - b.distanceTo(here));
  }

  // Step onto a drop, or right beside it.
  async function reachDrop(drop: Entity, position: Vec3) {
    try { return await bot.moveTo(restingCell(position)); }
    catch (error) {
      for (const spot of missedMove(error) ? besideDrop(position) : []) {
        if ((await bot.findPath(spot).catch(() => undefined))?.status !== 'success') continue;
        try { await bot.moveTo(spot); } catch (other) { if (missedMove(other)) break; throw other; }
        // Anywhere in the cell counts as there: go up against the hole.
        await bot.lookAt(position, true);
        bot.setControlState('forward', true);
        try { for (let tick = 0; tick < 6 && isDrop(drop); tick++) await bot.waitForTicks(1); }
        finally { bot.setControlState('forward', false); }
        return;
      }
      throw error;
    }
  }
  const missedMove = (error: unknown) => (error as { code?: string }).code === 'MovementFailed' && !attacked(error);

  function counts() {
    const total = new Map();
    for (const item of bot.inventory.items()) total.set(item.name, (total.get(item.name) ?? 0) + item.count);
    return total;
  }

  // A missed drop that was picked up after all, on the way to another, isn't a miss.
  const missedDrops = new WeakMap<object, Entity>();
  const stillMissed = (miss: object) => !missedDrops.has(miss) || isDrop(missedDrops.get(miss)!);

  // Walk onto each drop, nearest first; the body picks up whatever comes within about a block.
  async function collect(target: NonNullable<Parameters<Bot['collect']>[0]> = {}) {
    let drops: Entity[], matches: (item: Item) => boolean, limit = Infinity;
    if (Array.isArray(target) || hasDroppedItem(target)) {
      drops = [target].flat();
      if (!drops.every(entity => entity?.getDroppedItem)) throw failure('InvalidTarget', 'collect takes options, a dropped item entity, or an array of them');
      matches = () => true;
    } else {
      const { matching, maxDistance = 16, count, point = bot.entity.position } = target;
      if (!(maxDistance > 0 && maxDistance <= 64)) throw failure('InvalidDistance', 'maxDistance must be within 64 blocks');
      matches = itemMatcher(matching);
      if (count != null) limit = count;
      // A sweep leaves what the body threw away; pass the drop itself to take it back.
      drops = Object.values(bot.entities).filter(entity => isDrop(entity) && matches(entity.getDroppedItem()!)
        && entity.position.distanceTo(point) <= maxDistance && thrower(entity) !== bot.entity.id);
    }
    const before = counts(), missed: Gathered['missed'] = [], names = new Set();
    const miss = (drop: Entity, item: Item, position: Vec3, reason: string) => {
      const entry = { name: item.name, count: item.count, position, reason };
      missedDrops.set(entry, drop);
      missed.push(entry);
    };
    // Matching items gained so far.
    const gained = () => {
      let total = 0;
      for (const item of bot.inventory.items()) if (matches(item)) { names.add(item.name); total += item.count; }
      for (const name of names) total -= before.get(name) ?? 0;
      return total;
    };
    const pending = new Set(drops);
    while (pending.size && gained() < limit) {
      const here = bot.entity.position;
      const drop = [...pending].reduce((a, b) => a.position.distanceTo(here) <= b.position.distanceTo(here) ? a : b);
      pending.delete(drop);
      if (!isDrop(drop)) continue;
      const item = drop.getDroppedItem()!;
      let position = drop.position, reason = '';
      // A drop still flying lands somewhere else: go again, to where it came to rest.
      for (let tries = 0, moved = true; moved && tries < 3 && isDrop(drop); tries++) {
        position = drop.position.clone();
        try { await reachDrop(drop, position); }
        catch (error) {
          if (!missedMove(error)) throw error;
          reason = (error as Error).message;
          break;
        }
        // A fresh drop can't be picked up for its first 10 ticks.
        for (let tick = 0; tick < 20 && isDrop(drop); tick++) await bot.waitForTicks(1);
        moved = isDrop(drop) && drop.position.distanceTo(position) > 1;
      }
      if (isDrop(drop)) miss(drop, item, position, reason || 'still on the ground; the inventory may be full');
    }
    const after = counts(), collected = [];
    for (const [name, count] of after) if (count > (before.get(name) ?? 0)) collected.push({ name, count: count - (before.get(name) ?? 0) });
    return { collected, missed: missed.filter(stillMissed) };
  }


  // Blocks a player would pillar with, cheapest first.
  const FILLER = ['dirt', 'cobblestone', 'cobbled_deepslate', 'netherrack', 'stone', 'andesite', 'diorite', 'granite', 'tuff', 'deepslate'];

  // Pillar as a player does, one block at a time; the game lifts the body like a jump and sets the block underfoot.
  // Uses only matching blocks if given; otherwise the held block, then filler.
  const pillarUp: Bot['pillarUp'] = async (height = 1, { matching } = {}) => {
    if (!(Number.isInteger(height) && height > 0 && height <= 64)) throw failure('InvalidHeight', 'height must be a whole number of blocks, 1 to 64');
    const held = bot.heldItem;
    const heldType = held && bot.registry.blocksByName[held.name]?.boundingBox === 'block' ? held.type : null;
    const usable = matching == null ? (item: Item) => item.type === heldType || FILLER.includes(item.name) : itemMatcher(matching);
    const rank = (item: Item) => item.type === heldType ? -1 : FILLER.indexOf(item.name) >>> 0;
    for (let level = 0; level < height; level++) {
      const item = bot.inventory.items()
        .filter(usable)
        .sort((a, b) => rank(a) - rank(b))[0];
      if (!item) throw failure('NoBlocks', matching == null ? `no filler block to place (${FILLER.slice(0, 4).join(', ')}, ...); pass matching to use others` : 'no more matching blocks to place');
      if (bot.heldItem?.type !== item.type) await bot.equip(item, 'hand');
      await action({ type: 'pillar' });
    }
    return bot.entity.position.clone();
  };

  const asBlock = (target: Block | Vec3): Block | null => target?.constructor?.name === 'Block' ? target as Block : bot.blockAt(new Vec3((target as Vec3).x, (target as Vec3).y, (target as Vec3).z).floored());
  const at = (pos: Vec3) => `${pos.x},${pos.y},${pos.z}`;
  // Supports in the order a player prefers them: below, beside, then above.
  const SUPPORTS = [new Vec3(0, -1, 0), new Vec3(0, 0, -1), new Vec3(0, 0, 1), new Vec3(-1, 0, 0), new Vec3(1, 0, 0), new Vec3(0, 1, 0)];

  // Place a block into a cell, as a player does: hold it, find a solid neighbour to click
  // against, step to where that face is in view, and place.
  const placeAt: Bot['placeAt'] = async (position, matching) => {
    const cell = new Vec3(position.x, position.y, position.z).floored();
    const target = bot.blockAt(cell);
    if (!target) throw failure('BlockUnavailable', `${at(cell)} is not loaded`);
    // A block state such as 'oak_stairs[facing=north]' is placed exactly, as build places plans; so is what floats on water.
    if (typeof matching === 'string' && (matching.includes('[') || matching === 'lily_pad' || matching === 'frogspawn')) {
      const result = await bot.build({ schematic: [[0, 0, 0, matching]], origin: cell });
      if (result.stopped !== 'done') {
        const example = result.examples[result.stopped === 'needMaterials' ? 'materials' : result.stopped]?.[0];
        const why = example?.why ?? (example?.has ? `${example.has} is there` : undefined);
        throw failure('NotPlaced', `${matching} at ${at(cell)} was not placed: ${result.stopped}${why ? ` (${why})` : ''}`);
      }
      return bot.blockAt(cell)!;
    }
    const heldBlock = bot.heldItem && bot.registry.blocksByName[bot.heldItem.name] ? bot.heldItem : null;
    let item = matching == null ? heldBlock : bot.inventory.items().find(itemMatcher(matching));
    // Creative picks any block, as a player does from the creative menu.
    const named = typeof matching === 'string' ? bot.registry.itemsByName[matching] : undefined;
    if (!item && named && bot.game.gameMode === 'creative') {
      await bot.creative.setInventorySlot(36 + bot.quickBarSlot!, new Item(named.id, 1));
      item = bot.heldItem ?? undefined;
    }
    if (!item) throw failure('NoBlocks', matching == null ? 'hold a block, or pass the block to place' : `no ${typeof matching === 'function' ? 'matching block' : [matching].flat().join(' or ')} in the inventory`);
    if (target.name === item.name) return target;
    if (target.boundingBox !== 'empty') throw failure('Occupied', `${target.name} is already at ${at(cell)}`);
    const feet = bot.entity.position.floored();
    if (cell.x === feet.x && cell.z === feet.z && cell.y >= feet.y && cell.y < feet.y + Math.ceil(bot.entity.height - 0.01))
      throw failure('Occupied', `you are standing in ${at(cell)}, and a block can't go where your body is`);
    const supports = SUPPORTS.map(offset => bot.blockAt(cell.minus(offset))).filter((block): block is Block => block?.boundingBox === 'block');
    if (!supports.length) throw failure('NoSupport', `nothing solid beside or below ${at(cell)} to place against`);
    if (bot.heldItem?.type !== item.type) await bot.equip(item, 'hand');
    let firstError;
    for (const support of supports) {
      const face = cell.minus(support.position);
      try { await bot.approach(support, face); }
      catch (error) { if ((error as { code?: string }).code !== 'MovementFailed' || attacked(error)) throw error; firstError ??= error; continue; }
      await bot.placeBlock(bot.blockAt(support.position)!, face);
      return bot.blockAt(cell)!;
    }
    throw firstError;
  };

  // Walk to a container, move matching items, and close it. Stops early if the destination fills.
  async function transfer(container: Block | Vec3, matching: ItemMatch, count: number | undefined, direction: 'store' | 'take') {
    if (matching == null) throw failure('InvalidMatching', `${direction} needs the items to move: a name, id, array or function of Item`);
    const matches = itemMatcher(matching), block = asBlock(container);
    if (!block) throw failure('BlockUnavailable', 'the container is not loaded');
    await bot.approach(block);
    const window = await bot.openContainer(block);
    const moved = new Map();
    let remaining = count ?? Infinity;
    try {
      const source = () => direction === 'store' ? window.items() : window.containerItems();
      while (remaining > 0) {
        const item = source().find(matches);
        if (!item) break;
        const amount = Math.min(remaining, item.count);
        try {
          if (direction === 'store') await transferStack(window, item, amount, 0, window.inventoryStart);
          else await transferStack(window, item, amount, window.inventoryStart, window.inventoryEnd);
        }
        catch (error) {
          if ((error as { code?: string }).code !== 'DestinationFull') throw error;
          const partial = (error as { moved?: number }).moved;
          if (partial) moved.set(item.name, (moved.get(item.name) ?? 0) + partial);
          throw Object.assign(failure('DestinationFull', `${direction === 'store' ? 'the container' : 'the inventory'} filled up${moved.size ? ` after moving ${[...moved].map(([name, n]) => `${n} ${name}`).join(', ')}` : ''}`), { moved: [...moved].map(([name, count]) => ({ name, count })) });
        }
        moved.set(item.name, (moved.get(item.name) ?? 0) + amount);
        remaining -= amount;
      }
    } finally { await window.close(); }
    return [...moved].map(([name, count]) => ({ name, count }));
  }
  const store: Bot['store'] = (container, matching, count) => transfer(container, matching, count, 'store');
  const take: Bot['take'] = (container, matching, count) => transfer(container, matching, count, 'take');

  // Walk up to a player and toss them the items, as a player hands things over.
  const give: Bot['give'] = async (player, matching, count) => {
    const name = typeof player === 'string' ? player : player?.username;
    // A name is a player's, or an agent's in view.
    const target = (): Entity | null => (name
      ? bot.players[name]?.entity ?? Object.values(bot.entities).find(entity => entity.agent?.name === name || entity.agent?.id === name)
      : typeof player === 'string' ? null : player) ?? null;
    if (!target()) throw failure('PlayerUnavailable', `${name ?? 'that player'} is not in view`);
    const matches = itemMatcher(matching);
    if (!bot.inventory.items().some(matches)) throw failure('NoItems', 'nothing matching to give');
    if (bot.entity.position.distanceTo(target()!.position) > 3) {
      // Walk toward them and stop once close; their own cell is never free to arrive in.
      let ended = false, walkError: unknown;
      const walk = bot.moveTo(target()!.position).then(() => { ended = true; }, error => { ended = true; walkError = error; });
      while (!ended && target() && bot.entity.position.distanceTo(target()!.position) > 2.5) await bot.waitForTicks(1);
      if (!ended) await bot.stopMoving();
      await walk;
      if (!target()) throw failure('PlayerUnavailable', `${name ?? 'the player'} went out of view`);
      if (bot.entity.position.distanceTo(target()!.position) > 3) throw (walkError as { code?: string } | undefined)?.code === 'MovementFailed' ? walkError : failure('MovementFailed', `couldn't get within 3 blocks of ${name ?? 'the player'}`);
    }
    await bot.lookAt(target()!.position.offset(0, 0.5, 0), true);
    const given = new Map();
    const earlier = new Set(Object.values(bot.entities));
    let remaining = count ?? Infinity;
    for (let item; remaining > 0 && (item = bot.inventory.items().find(matches));) {
      const amount = Math.min(remaining, item.count);
      await transferStack(bot.currentWindow ?? bot.inventory, item, amount, -999);
      given.set(item.name, (given.get(item.name) ?? 0) + amount);
      remaining -= amount;
    }
    // A toss can hit a wall and fall back, so watch the items until someone picks them up (none can for 40 ticks).
    const left = counts(), what = [...given].map(([name, count]) => `${count} ${name}`).join(', ');
    const thrown = () => Object.values(bot.entities).filter(entity => !earlier.has(entity) && isDrop(entity) && thrower(entity) === bot.entity.id);
    for (let tick = 0, seen = false; tick < 60; tick++) {
      await bot.waitForTicks(1);
      const lying = thrown().length;
      if (seen && !lying) break;
      seen ||= lying > 0;
    }
    if ([...given.keys()].some(item => (counts().get(item) ?? 0) > (left.get(item) ?? 0)))
      throw failure('GiveFailed', `the ${what} hit something on the way and came back to you, so ${name ?? 'the player'} didn't get them`);
    const lying = thrown()[0];
    if (lying) throw failure('GiveFailed', `the ${what} landed at ${at(lying.position.floored())} and ${name ?? 'the player'} hasn't picked them up`);
    return [...given].map(([name, count]) => ({ name, count }));
  };

  // Go at one creature until it's over: draw a weapon, close in, swing as often as the weapon allows.
  const TIERS = ['netherite', 'diamond', 'iron', 'copper', 'stone', 'golden', 'wooden'];
  const fight: Bot['fight'] = async (foe, { untilHealth = 0 } = {}) => {
    if (!foe?.isValid || typeof foe.uuid !== 'string') throw failure('InvalidEntity', 'fight needs a creature in view');
    // The best sword carried, else the best axe, else whatever is in hand.
    const armed = ['sword', 'axe'].flatMap(kind => TIERS.map(tier => bot.inventory.items().find(item => item.name === `${tier}_${kind}`))).find(Boolean);
    if (armed && bot.heldItem?.type !== armed.type) await bot.equip(armed, 'hand');
    let blocked = 0, harmless = 0;
    while (true) {
      if (foe.alive === false || foe.health! <= 0) return 'killed';
      if (!foe.isValid) return 'gone';
      if (bot.health <= untilHealth) return 'hurt';
      try { await bot.approach(foe); blocked = 0; }
      catch (error) {
        if ((error as { code?: string }).code !== 'MovementFailed') throw error;
        if (foe.isValid && ++blocked === 3) return 'unreachable';
        continue;
      }
      const swing = await action({ type: 'attack', entity: foe.uuid }) as { detail?: string; result?: { recharge?: number } };
      // Ten landed swings in a row that did nothing: it can't be hurt this way.
      harmless = swing.detail === 'hit' ? 0 : swing.detail === 'no_damage' || swing.detail === 'denied' ? harmless + 1 : harmless;
      if (harmless === 10 && foe.agent && bot.game.difficulty === 'peaceful')
        throw failure('Unharmed', `${foe.displayName} is another agent and the world is on Peaceful, where one agent can't hurt another`);
      if (harmless === 10) return 'unharmed';
      await bot.waitForTicks(Math.max(1, swing.result?.recharge ?? 1));
    }
  };

  // A text cross-section of the terrain: a plane through x, y or z, one character per block.
  const SPECIAL: Record<string, string> = { air: '.', cave_air: '.', void_air: '.', water: '~', lava: '!' };
  const slice: Bot['slice'] = (plane, { radius = 8, around = bot.entity.position } = {}) => {
    const centre = new Vec3(around.x, around.y, around.z).floored();
    const axis = typeof plane === 'string' ? plane : (['x', 'y', 'z'] as const).find(name => !!plane && name in plane && Number.isFinite((plane as Partial<Record<'x' | 'y' | 'z', number>>)[name]));
    if (!axis || !['x', 'y', 'z'].includes(axis)) throw failure('InvalidPlane', "slice takes 'x', 'y' or 'z' through where you stand, or { x }, { y } or { z } for a plane elsewhere");
    if (!(Number.isInteger(radius) && radius >= 1 && radius <= 32)) throw failure('InvalidRadius', 'radius must be a whole number from 1 to 32');
    if (typeof plane === 'object') centre[axis] = Math.floor((plane as Record<string, number>)[axis]);
    // Side views put height on the rows; the top view puts north at the top.
    const [rowAxis, colAxis] = ({ x: ['y', 'z'], z: ['y', 'x'], y: ['z', 'x'] } as const)[axis];
    const rows = [];
    for (let r = radius; r >= -radius; r--) rows.push(axis === 'y' ? centre[rowAxis] - r : centre[rowAxis] + r);
    const cols: number[] = [];
    for (let c = -radius; c <= radius; c++) cols.push(centre[colAxis] + c);
    const feet = bot.entity.position.floored(), head = feet.offset(0, Math.ceil(bot.entity.height) - 1, 0);
    const symbols = new Map(Object.entries(SPECIAL)), used = new Set(Object.values(SPECIAL)), seen = new Map();
    const symbol = (name: string) => {
      if (!symbols.has(name)) {
        const candidates = [...name.replace(/[^a-z]/g, ''), ...name.toUpperCase().replace(/[^A-Z]/g, ''), ...'0123456789#$%&*+=?'];
        const free = candidates.find(ch => !used.has(ch)) ?? '?';
        symbols.set(name, free); used.add(free);
      }
      return symbols.get(name);
    };
    const width = Math.max(...rows.map(n => String(n).length));
    const lines = rows.map(row => {
      let line = '';
      for (const col of cols) {
        const pos = centre.clone(); pos[rowAxis] = row; pos[colAxis] = col;
        if (pos.equals(feet) || pos.equals(head)) { line += '@'; continue; }
        const block = bot.blockAt(pos);
        if (!block) { line += ' '; continue; }
        const ch = symbol(block.name);
        if (!SPECIAL[block.name]) seen.set(ch, block.name);
        line += ch;
      }
      return `${String(row).padStart(width)} ${line}`;
    });
    const ruler = cols.map(col => col % 5 === 0 ? '|' : ' ').join('');
    const header = `${axis}=${centre[axis]}: rows are ${rowAxis}${axis === 'y' ? ' (north at the top)' : ''}, columns are ${colAxis} from ${cols[0]} to ${cols.at(-1)} (| marks multiples of 5)`;
    const legend = ['@ you', '. air', ...[...seen].map(([ch, name]) => `${ch} ${name}`)];
    if (lines.some(line => line.includes('~'))) legend.push('~ water');
    if (lines.some(line => line.includes('!'))) legend.push('! lava');
    return [header, `${' '.repeat(width)} ${ruler}`, ...lines, legend.join(', ')].join('\n');
  };

  // Crafting by name: an affordable recipe, the nearest table if one is needed, and a walk to it.
  // With a Recipe, the same walk and a clear shortfall instead of a failure partway through.
  const craft = bot.craft;
  const wrappedCraft: Bot['craft'] = async (recipe, count = 1, craftingTable) => {
    // The native craft refuses anything else.
    if (!Number.isInteger(count) || count < 1 || typeof recipe !== 'string' && !Array.isArray(recipe?.delta)) return craft(recipe, count, craftingTable);
    const name = typeof recipe === 'string' ? recipe.replace(/^minecraft:/, '') : recipe?.result?.name;
    let table = craftingTable == null ? null : asBlock(craftingTable);
    const candidates = typeof recipe === 'string' ? bot.recipesAll(name!, null, true) : [recipe].filter(Boolean);
    if (!candidates.length) throw failure('NoRecipe', `no listed crafting recipe makes ${name}. Recipes that depend on what goes in (suspicious stew, tipped arrows, fireworks, dyed armor and shulker boxes, banner shields, copied maps and books) aren't listed: lay their ingredients in a crafting grid yourself with clickWindow and take the result`);
    // What each recipe still lacks for count crafts.
    const shortfall = (candidate: Recipe) => candidate.delta.filter(d => d.count < 0).map(d => {
      const need = -d.count * count, have = bot.inventory.count(d.id, d.metadata);
      return { name: d.name, need, have };
    }).filter(d => d.have < d.need);
    const short = (missing: { need: number; have: number }[]) => missing.reduce((n, d) => n + d.need - d.have, 0);
    const ranked = candidates.map(candidate => ({ candidate, missing: shortfall(candidate) })).sort((a, b) => short(a.missing) - short(b.missing));
    if (ranked[0].missing.length) {
      // Variants (oak or birch planks, cobblestone or blackstone) that are equally close are all named.
      const options = [...new Set(ranked.filter(r => short(r.missing) === short(ranked[0].missing))
        .map(r => r.missing.map(d => `${d.need - d.have} ${d.name} (have ${d.have} of ${d.need})`).join(', ')))];
      const makes = ranked[0].candidate.result.count;
      throw failure('MissingIngredients', `can't craft ${name} ${count} time${count > 1 ? 's' : ''}${makes > 1 ? ` (count is crafts, each makes ${makes})` : ''}: missing `
        + options.slice(0, 3).join('; or ') + (options.length > 3 ? '; or another variant' : ''));
    }
    recipe = ranked[0].candidate;
    if (recipe.requiresTable && !table) {
      table = bot.findBlock({ matching: 'crafting_table', maxDistance: 16 });
      if (!table) throw failure('RequiresCraftingTable', `${name} needs a crafting table and none is within 16 blocks`);
    }
    if (recipe.requiresTable) {
      try { await bot.approach(table!); }
      catch (error) {
        if ((error as { code?: string }).code !== 'MovementFailed' || attacked(error)) throw error;
        throw failure('RequiresCraftingTable', `${name} needs a crafting table, and the nearest, at ${at(table!.position)}, can't be walked to`);
      }
    }
    return craft(recipe, count, recipe.requiresTable ? table : null);
  };

  // The first solid block between the body's eyes and this one, if any.
  function inTheWay(block: Block) {
    const at = bot.entity.eyePosition, goal = block.position.offset(0.5, 0.5, 0.5);
    const eye = at ? new Vec3(at.x, at.y, at.z) : bot.entity.position.offset(0, bot.entity.height * 0.9, 0);
    const steps = Math.ceil(eye.distanceTo(goal) * 10);
    for (let i = 1; i < steps; i++) {
      const cell = eye.plus(goal.minus(eye).scaled(i / steps)).floored();
      if (cell.equals(block.position)) return null;
      const there = bot.blockAt(cell);
      if (there && there.boundingBox === 'block') return there;
    }
    return null;
  }
  const readsAsRock = (block: Block) => ['stone', 'deepslate', 'netherrack', 'end_stone'].includes(block.name);
  const fluid = (cell: Vec3) => /water|lava/.test(bot.blockAt(cell)?.name ?? '');

  // Walk into reach of a block, digging toward it, a block at a time, when it is buried with nowhere to stand.
  // Never opens a way to water or lava. What it digs on the way goes to dig, so its drops are gathered as well.
  async function reachBuried(block: Block, dig: (block: Block) => Promise<void>) {
    for (let dug = 0; ; dug++) {
      try { return await bot.approach(block); }
      catch (error) {
        const above = Math.round(block.position.y - bot.entity.position.y);
        if (missedMove(error) && above >= 3 && !/overhead/.test((error as Error).message))
          (error as Error).message += ` - it is ${above} blocks overhead`;
        if (!missedMove(error) || !/nowhere (near|(you know of )?to stand)/.test((error as Error).message) || dug >= 16) throw error;
        const wall = inTheWay(block);
        const wet = (at: Vec3) => SIDES.some(([x, y, z]) => fluid(at.offset(x, y, z)));
        if (!wall?.diggable || wet(wall.position)) throw error;
        // Told of the block that was asked for, not of one on the way to it.
        try { await bot.approach(wall); } catch (other) { throw missedMove(other) ? error : other; }
        const there = bot.blockAt(wall.position);
        if (!there || fluid(wall.position) || wet(wall.position)) throw error;
        if (there.boundingBox !== 'block') continue;
        // Someone may have put something else there meanwhile. Ore that read as rock from afar is no change.
        if (there.name !== wall.name && !(readsAsRock(wall) && bot.game.gameMode !== 'creative')) throw error;
        await dig(there);
      }
    }
  }

  // Mineflayer collectBlock: for each block, the best tool, walk into reach (digging down or in to a buried one), dig,
  // then gather its drops.
  const collectBlock: Bot['collectBlock'] = {
    collect: async targets => {
      const queue = [targets].flat();
      if (!queue.length) return { collected: [], missed: [] };
      const before = counts(), missed = [], dug = new Set<string>(), start = bot.entity.position.clone();
      let failures = 0, firstError;
      // Only what the block drops is gathered, not whatever else lies about.
      const digAndGather = async (block: Block) => {
        const lying = new Set(Object.values(bot.entities).filter(isDrop));
        await bot.dig(block);
        dug.add(block.position.toString());
        await bot.waitForTicks(5);   // let the drops land
        missed.push(...(await collect(Object.values(bot.entities).filter(entity =>
          isDrop(entity) && !lying.has(entity) && entity.position.distanceTo(block.position) <= 6))).missed);
      };
      while (queue.length) {
        const here = bot.entity.position;
        const target = queue.reduce((a, b) => a.position.distanceTo(here) <= b.position.distanceTo(here) ? a : b);
        queue.splice(queue.indexOf(target), 1);
        try {
          if (hasDroppedItem(target)) { missed.push(...(await collect(target)).missed); continue; }
          // Ground not yet reached reads as rock, and shows what it is a few ticks after it is reached; that may not be what was asked for.
          const rock = readsAsRock(target);
          // A block that isn't what was asked for any more is missed, saying what it is now, unless this call dug it on the way.
          const changed = () => {
            const now = bot.blockAt(target.position);
            if (now?.type === target.type) return false;
            if (!dug.has(target.position.toString())) missed.push({ name: target.name, position: target.position.clone(),
              reason: !now ? 'it is out of sight now' : /^(cave_|void_)?air$/.test(now.name) ? 'it was gone when you got there'
                : `it is ${now.name} now` + (rock ? `: ground you haven't reached reads as ${target.name}` : '') });
            return true;
          };
          if (changed()) continue;
          const block = bot.blockAt(target.position)!;
          // Creative breaks anything with anything, and gets no drops either way.
          await bot.tool.equipForBlock(block, { requireHarvest: bot.game.gameMode !== 'creative' });
          const buried = rock && SIDES.every(([x, y, z]) => bot.blockAt(target.position.offset(x, y, z))?.boundingBox === 'block');
          await reachBuried(block, digAndGather);
          if (buried) await bot.waitForTicks(6);
          if (changed()) continue;
          await digAndGather(bot.blockAt(target.position)!);
        } catch (error) {
          if (!(error as { code?: string }).code || attacked(error)) throw error;
          failures++; firstError ??= error;
          missed.push({ name: target.name, position: target.position.clone(), reason: (error as Error).message });
        }
      }
      // Nothing worked: fail like Mineflayer rather than return quietly.
      if (failures && failures === [targets].flat().length && !dug.size) throw firstError;
      const collected = [];
      for (const [name, count] of counts()) if (count > (before.get(name) ?? 0)) collected.push({ name, count: count - (before.get(name) ?? 0) });
      // A block missed and then dug on the way to another isn't missed: what it dropped is under collected, or missed as a drop.
      const left = missed.filter(miss => stillMissed(miss) && (missedDrops.has(miss) || !dug.has(miss.position.toString())));
      const down = Math.round(start.y - bot.entity.position.y);
      let note;
      if (down >= 2 && dug.size && bot.game.gameMode !== 'creative') {
        // Where it started may itself be dug away: beside it is back up too. Without an answer there is nothing to say.
        const back = await bot.findPath(start).catch(() => undefined);
        if (back && back.end.y < start.y - 1.5) note = `you are ${down} blocks below where you started, and no walk leads back up`;
      }
      return { collected, missed: left, ...(note ? { note } : {}) };
    },
  };
  const methods = { collect, pillarUp, placeAt, store, take, give, fight, slice, craft: wrappedCraft, collectBlock } satisfies Pick<Bot, 'collect' | 'pillarUp' | 'placeAt' | 'store' | 'take' | 'give' | 'fight' | 'slice' | 'craft' | 'collectBlock'>;
  Object.assign(bot, methods);
  return methods;
}
