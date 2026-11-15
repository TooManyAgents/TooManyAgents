// Convenience built only from the public bot API: gathering dropped items, Mineflayer
// collectBlock's mine-and-gather, pillaring up, placing at a cell, chests, giving, fighting, and
// terrain slices. Failures of one target are reported and the rest still run; nothing is retried.
import { Vec3 } from 'vec3';
import type { Bot, Item, Entity, Block, ItemMatch, Recipe, Gathered } from './api/index.js';
import type { installInventory } from './inventory.js';
import type { ItemClass } from './items.js';

const failure = (code: string, message: string) => Object.assign(new Error(message), { name: 'ActionError', code });

export function installPorcelain(bot: Bot, transferStack: ReturnType<typeof installInventory>['transferStack'], Item: ItemClass,
  action: (args: object) => Promise<unknown>) {
  const isDrop = (entity: Entity) => entity?.isValid && !!entity.getDroppedItem?.();

  function hasDroppedItem(value: unknown): value is Entity {
    return !!(value as Partial<Entity> | null)?.getDroppedItem;
  }

  function itemMatcher(matching: ItemMatch | undefined) {
    if (matching == null) return () => true;
    if (typeof matching === 'function') return matching;
    const wanted = (Array.isArray(matching) ? matching : [matching])
      .map(value => typeof value === 'string' ? bot.registry.itemsByName[value.replace(/^minecraft:/, '')]?.id : value);
    if (wanted.some(id => !Number.isInteger(id))) throw failure('InvalidMatching', 'matching takes item names, item ids, an array of them, or a function of Item');
    return (item: Item) => wanted.includes(item.type);
  }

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

  function counts() {
    const total = new Map();
    for (const item of bot.inventory.items()) total.set(item.name, (total.get(item.name) ?? 0) + item.count);
    return total;
  }

  // A missed drop that was picked up after all, on the way to another, isn't a miss.
  const missedDrops = new WeakMap<object, Entity>();
  const stillMissed = (miss: object) => !missedDrops.has(miss) || isDrop(missedDrops.get(miss)!);

  const fluid = (cell: Vec3) => /water|lava/.test(bot.blockAt(cell)?.name ?? '');
  const SIDES = [[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[0,0,1],[0,0,-1]] as const;
  const safeToDig = (block: Block | null): block is Block => !!block?.diggable && !SIDES.some(([x, y, z]) => fluid(block.position.offset(x, y, z)));
  // How many cells tall the body is: what it needs clear to stand somewhere.
  const tall = () => Math.max(1, Math.ceil(bot.entity.height - 0.01));

  // Walk onto a drop. One lying where the body can't stand, as in the hole a mined block left, is picked up from
  // beside it; failing that the cells over it are dug out, so the body fits.
  async function reachDrop(spot: Vec3) {
    try { return await bot.moveTo(spot); }
    catch (error) {
      if ((error as { code?: string }).code !== 'MovementFailed') throw error;
      for (const [x, y, z] of [[1,0,0],[-1,0,0],[0,0,1],[0,0,-1],[0,1,0]] as const) {
        const beside = spot.offset(x, y, z);
        if ((await bot.findPath(beside)).status !== 'success') continue;
        try { await bot.moveTo(beside); return; } catch (again) { if ((again as { code?: string }).code !== 'MovementFailed') throw again; }
      }
      const cell = spot.floored();
      let dug = false;
      for (let up = 1; up <= tall(); up++) {
        const over = bot.blockAt(cell.offset(0, up, 0));
        if (!over || over.boundingBox !== 'block') continue;
        if (!safeToDig(over)) throw error;
        try { await bot.approach(over); } catch (far) { if ((far as { code?: string }).code !== 'MovementFailed') throw far; throw error; }
        await bot.dig(bot.blockAt(over.position)!);
        dug = true;
      }
      if (!dug) throw error;
      await bot.moveTo(spot);
    }
  }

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
      drops = Object.values(bot.entities).filter(entity => isDrop(entity) && matches(entity.getDroppedItem()!)
        && entity.position.distanceTo(point) <= maxDistance);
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
        try { await reachDrop(restingCell(position)); }
        catch (error) {
          if ((error as { code?: string }).code !== 'MovementFailed') throw error;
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
    // A block state such as 'oak_stairs[facing=north]' is placed exactly, as build places plans.
    if (typeof matching === 'string' && matching.includes('[')) {
      const result = await bot.build({ schematic: [[0, 0, 0, matching]], origin: cell });
      if (result.stopped !== 'done') throw failure('NotPlaced', `${matching} at ${at(cell)} was not placed: ${result.stopped}`);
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
    if (target.boundingBox !== 'empty') throw failure('Occupied', `${target.name} is already at ${at(cell)}; dig it first`);
    const feet = bot.entity.position.floored();
    if (cell.x === feet.x && cell.z === feet.z && cell.y >= feet.y && cell.y < feet.y + tall())
      throw failure('Occupied', `you are standing in ${at(cell)}, and a block can't go where your body is: step out of that cell, pillarUp to put it under you, or dig out a cell beside you and place it there`);
    const supports = SUPPORTS.map(offset => bot.blockAt(cell.minus(offset))).filter((block): block is Block => block?.boundingBox === 'block');
    if (!supports.length) throw failure('NoSupport', `nothing solid beside or below ${at(cell)} to place against; place one there first`);
    if (bot.heldItem?.type !== item.type) await bot.equip(item, 'hand');
    let firstError;
    for (const support of supports) {
      const face = cell.minus(support.position);
      try { await bot.approach(support, face); }
      catch (error) { if ((error as { code?: string }).code !== 'MovementFailed') throw error; firstError ??= error; continue; }
      await bot.placeBlock(bot.blockAt(support.position)!, face);
      return bot.blockAt(cell)!;
    }
    throw firstError;
  };

  // Put a block down beside the body without choosing the cell: the nearest free cell with something to place against,
  // or, walled in as at the bottom of a shaft, the cell a wall block is dug out of.
  const placeNearby = async (matching: ItemMatch): Promise<Block> => {
    const feet = bot.entity.position.floored();
    const open = (cell: Vec3) => bot.blockAt(cell)?.boundingBox === 'empty' && !fluid(cell);
    // Only cells the body can get at without leaving where it stands: beside it, then one further where the way is open.
    const cells = [];
    for (const [x, z] of [[1,0],[-1,0],[0,1],[0,-1]] as const) {
      const beside = feet.offset(x, 0, z);
      if (!open(beside)) continue;
      cells.push(beside, feet.offset(2 * x, 0, 2 * z), feet.offset(x + z, 0, z + x), feet.offset(x - z, 0, z - x));
    }
    let firstError;
    for (const cell of cells) {
      if (!open(cell) || !SUPPORTS.some(offset => bot.blockAt(cell.minus(offset))?.boundingBox === 'block')) continue;
      try { return await placeAt(cell, matching); }
      catch (error) { if (!['MovementFailed', 'NoSupport', 'Occupied'].includes((error as { code?: string }).code ?? '')) throw error; firstError ??= error; }
    }
    // Walled in: ground and rock only, never something built or worth keeping.
    for (const [x, z] of [[1,0],[-1,0],[0,1],[0,-1]] as const) {
      const wall = bot.blockAt(feet.offset(x, 0, z));
      if (!wall || !COMMON.test(wall.name) || !safeToDig(wall)) continue;
      await bot.dig(wall);
      return placeAt(wall.position, matching);
    }
    throw firstError ?? failure('NoRoom', 'no free cell beside you to place it in, and no plain ground or rock beside you to dig one out of');
  };
  const COMMON = /^(?:dirt|coarse_dirt|grass_block|podzol|sand|red_sand|gravel|stone|cobblestone|deepslate|cobbled_deepslate|tuff|granite|diorite|andesite|calcite|sandstone|red_sandstone|netherrack|dripstone_block|terracotta)$/;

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
    let remaining = count ?? Infinity;
    for (let item; remaining > 0 && (item = bot.inventory.items().find(matches));) {
      const amount = Math.min(remaining, item.count);
      await transferStack(bot.currentWindow ?? bot.inventory, item, amount, -999);
      given.set(item.name, (given.get(item.name) ?? 0) + amount);
      remaining -= amount;
    }
    return [...given].map(([name, count]) => ({ name, count }));
  };

  // Go at one creature until it's over: draw a weapon, close in, swing as often as the weapon allows.
  const TIERS = ['netherite', 'diamond', 'iron', 'stone', 'golden', 'wooden'];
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
    if (!Number.isInteger(count) || count < 1) return craft(recipe, count, craftingTable);
    const name = typeof recipe === 'string' ? recipe.replace(/^minecraft:/, '') : recipe?.result?.name;
    let table = craftingTable == null ? null : asBlock(craftingTable);
    const candidates = typeof recipe === 'string' ? bot.recipesAll(name!, null, true) : [recipe].filter(Boolean);
    if (!candidates.length) throw failure('NoRecipe', `no crafting recipe makes ${name}`);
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
    if (!recipe.requiresTable) return craft(recipe, count, null);
    // A table the caller named is the one to use; otherwise a nearby one that can be walked to, and failing that a
    // table of the body's own, made from planks if need be and put down beside it.
    if (table) { await bot.approach(table); return craft(recipe, count, table); }
    for (const position of bot.findBlocks({ matching: 'crafting_table', maxDistance: 10, count: 4 })) {
      const near = bot.blockAt(position)!;
      try { await bot.approach(near); return await craft(recipe, count, near); }
      catch (error) { if ((error as { code?: string }).code !== 'MovementFailed') throw error; }
    }
    if (!bot.inventory.items().some(item => item.name === 'crafting_table')) {
      const own = bot.recipesAll('crafting_table', null, false).find(candidate => !shortfall(candidate).length && !candidate.requiresTable);
      if (!own || name === 'crafting_table')
        throw failure('RequiresCraftingTable', `${name} needs a crafting table: none within 10 blocks can be reached, and you have neither one nor 4 planks to make one`);
      await craft(own, 1, null);
    }
    table = await placeNearby('crafting_table');
    await bot.approach(table);
    return craft(recipe, count, table);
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
  // Blocks to climb on and take back afterwards.
  const scaffold = (item: Item) => FILLER.includes(item.name) || /_(planks|log)$/.test(item.name);

  // Get nearer a block overhead that no ground is in reach of, as the top of a tall tree: walk as near as the ground
  // allows, then go up a block, clearing leaves overhead first. raised collects the cells put underfoot. False when
  // there is nothing more to try.
  async function climbToward(block: Block, raised: Vec3[]) {
    const here = bot.entity.position;
    if (Math.hypot(block.position.x + 0.5 - here.x, block.position.z + 0.5 - here.z) > 2.5) {
      const path = await bot.findPath(block.position);
      if (path.end.distanceTo(here) < 1) return false;
      try { await bot.moveTo(path.end); return true; }
      catch (error) { if ((error as { code?: string }).code !== 'MovementFailed') throw error; return false; }
    }
    if (here.y + 1 >= block.position.y) return false;
    const feet = here.floored();
    for (let up = tall(); up <= tall() + 1; up++) {
      const over = bot.blockAt(feet.offset(0, up, 0));
      if (!over || over.boundingBox !== 'block') continue;
      if (!/leaves$/.test(over.name)) return false;
      await bot.dig(over);
    }
    try { raised.push((await bot.pillarUp(1, { matching: scaffold })).floored().offset(0, -1, 0)); }
    catch (error) {
      if ((error as { code?: string }).code !== 'NoBlocks') throw error;
      throw failure('NoBlocks', `${block.name} at ${block.position} is ${Math.round(block.position.y - here.y)} blocks overhead with nothing to climb, and you have no dirt, cobblestone, planks or logs to pillar up with: gather some, or take a block you can reach from the ground`);
    }
    return true;
  }

  // Come back down a pillar this body raised, taking its blocks along.
  async function climbDown(raised: Vec3[]) {
    for (const cell of raised.reverse()) {
      const under = bot.blockAt(cell);
      if (!under || under.boundingBox !== 'block' || !bot.entity.position.floored().offset(0, -1, 0).equals(cell)) return;
      await bot.dig(under);
      for (let tick = 0; tick < 20 && !bot.entity.onGround; tick++) await bot.waitForTicks(1);
      await bot.waitForTicks(2);
    }
  }

  // Walk into reach of a block. One buried with nowhere to stand, or hidden behind leaves, is dug toward a block at a
  // time; one overhead is climbed to. Never opens a way to water or lava.
  async function reachBuried(block: Block, raised: Vec3[]) {
    for (let tries = 0; ; tries++) {
      try { return await bot.approach(block); }
      catch (error) {
        const message = (error as Error).message;
        if ((error as { code?: string }).code !== 'MovementFailed' || tries >= 24) throw error;
        if (block.position.y - bot.entity.position.y >= 3 && /no walking path|in view/.test(message) && await climbToward(block, raised)) continue;
        const wall = inTheWay(block);
        const hidden = /in view/.test(message) && !!wall && /leaves$/.test(wall.name);
        if (!(hidden || /nowhere to stand/.test(message)) || !safeToDig(wall)) throw error;
        await bot.approach(wall);
        await bot.dig(bot.blockAt(wall.position)!);
      }
    }
  }

  // Mineflayer collectBlock: for each block, the best tool, walk into reach (digging down or in to a buried one), dig,
  // then gather its drops.
  const collectBlock: Bot['collectBlock'] = {
    collect: async targets => {
      const queue = [targets].flat();
      if (!queue.length) return { collected: [], missed: [] };
      const before = counts(), missed = [], raised: Vec3[] = [];
      let failures = 0, firstError;
      while (queue.length) {
        const here = bot.entity.position;
        const target = queue.reduce((a, b) => a.position.distanceTo(here) <= b.position.distanceTo(here) ? a : b);
        queue.splice(queue.indexOf(target), 1);
        try {
          if (hasDroppedItem(target)) { missed.push(...(await collect(target)).missed); continue; }
          let block = bot.blockAt(target.position);
          if (!block || block.type !== target.type) continue;   // already gone or changed
          await bot.tool.equipForBlock(block, { requireHarvest: true });
          await reachBuried(block, raised);
          block = bot.blockAt(target.position);
          // Only what this block drops is gathered, not whatever else lies about.
          const lying = new Set(Object.values(bot.entities).filter(isDrop));
          await bot.dig(block!);
          await bot.waitForTicks(5);   // let the drops land
          missed.push(...(await collect(Object.values(bot.entities).filter(entity =>
            isDrop(entity) && !lying.has(entity) && entity.position.distanceTo(target.position) <= 6))).missed);
        } catch (error) {
          if (!(error as { code?: string }).code) throw error;
          failures++; firstError ??= error;
          missed.push({ name: target.name, position: target.position.clone(), reason: (error as Error).message });
        }
      }
      await climbDown(raised);
      // Nothing worked: fail like Mineflayer rather than return quietly.
      if (failures && failures === [targets].flat().length) throw firstError;
      const collected = [];
      for (const [name, count] of counts()) if (count > (before.get(name) ?? 0)) collected.push({ name, count: count - (before.get(name) ?? 0) });
      return { collected, missed: missed.filter(stillMissed) };
    },
  };
  const methods = { collect, pillarUp, placeAt, store, take, give, fight, slice, craft: wrappedCraft, collectBlock } satisfies Pick<Bot, 'collect' | 'pillarUp' | 'placeAt' | 'store' | 'take' | 'give' | 'fight' | 'slice' | 'craft' | 'collectBlock'>;
  Object.assign(bot, methods);
  return methods;
}
