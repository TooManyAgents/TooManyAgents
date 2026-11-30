// Items and entity metadata, as the game writes them (ScriptItems.stack, ScriptMetadata.writeValues), in the shapes
// scripts see: Minecraft 1.21.1's protocol shapes, as minecraft-protocol decodes them, whatever the game's version.
//
// A stack arrives as { item, count, components: { name: value }, removed: [name] }: each component is its codec's
// typed NBT, text as the text codec's NBT, stacks inside as stacks. It becomes a Slot: { itemCount, itemId,
// addedComponentCount, removedComponentCount, components: [{ type, data }], removeComponents: [{ type }] }, with
// numeric ids for items and registry entries. Saved forms that differ by version are read in both. A component 1.21.1
// doesn't have keeps its typed NBT. Metadata arrives as [key, type, value] triples and leaves as [{ key, type, value }].
//
// registries = { items: names by id, references: { 'minecraft:enchantment': names by id, ... } }, the game's own.

import { encodeItemTransport } from './item-transport.mjs';

// Same observable arithmetic and string behavior as protodef's i64.
class SignedBigInt extends Array {
  valueOf () {
    const bits = ((BigInt(this[0]) << 32n) | (BigInt(this[1]) & 0xffffffffn)) & 0xffffffffffffffffn;
    return (bits & 0x8000000000000000n) ? bits - 0x10000000000000000n : bits;
  }
  toString () { return this.valueOf().toString(); }
}
const long = value => typeof value === 'string'
  ? new SignedBigInt(Number(BigInt.asIntN(32, BigInt(value) >> 32n)), Number(BigInt.asIntN(32, BigInt(value))))
  : new SignedBigInt(value[0], value[1]);

// Typed NBT as minecraft-protocol decodes it: floats at their own precision, longs as i64.
function typed (node) {
  const { type, value } = node;
  return { type, value: payload(type, value) };
}
function payload (type, value) {
  switch (type) {
    case 'float': return Math.fround(value);
    case 'long': return long(value);
    case 'longArray': return value.map(long);
    case 'compound': return Object.fromEntries(Object.entries(value).map(([key, child]) => [key, typed(child)]));
    case 'list': return { type: value.type, value: value.value.map(child => payload(value.type, child)) };
    default: return value;
  }
}
// Typed NBT as plain values: compounds as objects, lists as arrays.
function plain (node) {
  if (node == null) return node;
  const { type, value } = node;
  return plainPayload(type, value);
}
function plainPayload (type, value) {
  switch (type) {
    case 'float': return Math.fround(value);
    case 'compound': return Object.fromEntries(Object.entries(value).map(([key, child]) => [key, plain(child)]));
    case 'list': return value.value.map(child => plain(element(value.type, child)));
    default: return value;
  }
}
// A list element as typed NBT. The game writes a list mixing types as compounds, each other value under "".
function element (type, value) {
  const keys = type === 'compound' ? Object.keys(value) : [];
  return keys.length === 1 && keys[0] === '' ? value[''] : { type, value };
}

const bare = name => name.replace(/^minecraft:/, '');
const named = name => name.includes(':') ? name : `minecraft:${name}`;

export function createShapes (registries) {
  const itemIds = indexOf(registries.items, 'items');
  const references = registries.references ?? {};
  const indexes = new Map();
  function id (registry, name) {
    if (!indexes.has(registry)) indexes.set(registry, indexOf(references[registry], registry));
    const found = indexes.get(registry).get(named(name));
    if (found === undefined) throw new Error(`Unknown ${registry} ${name}`);
    return found;
  }
  const item = name => {
    const found = itemIds.get(named(name));
    if (found === undefined) throw new Error(`Unsupported item ${name}`);
    return found;
  };
  const text = value => typed(value);
  const holderSet = (value, field = 'ids') => typeof value === 'string' && value.startsWith('#') ? { name: value.slice(1) }
    : { [field]: [].concat(value).map(name => id('minecraft:block', name)) };
  // NBT has no booleans: a flag is a byte, and absent its default.
  const flag = (value, otherwise) => value === undefined ? otherwise : !!value;

  // A stack nested in a saved form, such as food's using_converts_to: { id, count, components }.
  function savedStack (value) {
    const components = Object.entries(value.components ?? {}).filter(([name]) => !name.startsWith('!'));
    return { itemCount: value.count ?? 1, itemId: item(value.id), addedComponentCount: components.length, removedComponentCount: 0,
      components: components.map(([type, data]) => ({ type: bare(type), data })), removeComponents: [] };
  }
  function effectDetail (effect) {
    return { amplifier: effect.amplifier ?? 0, duration: effect.duration ?? 0, ambient: !!effect.ambient,
      showParticles: flag(effect.show_particles, true), showIcon: flag(effect.show_icon, flag(effect.show_particles, true)),
      hiddenEffect: effect.hidden_effect ? effectDetail(effect.hidden_effect) : undefined };
  }
  const effect = value => ({ id: id('minecraft:mob_effect', value.id), details: effectDetail(value) });
  const enchantments = value => {
    const levels = value.levels ?? value;
    return { enchantments: Object.entries(levels).map(([name, level]) => ({ id: id('minecraft:enchantment', name), level }))
      .sort((a, b) => a.id - b.id), showTooltip: flag(value.show_in_tooltip, true) };
  };
  const shown = value => flag(value.show_in_tooltip, true);
  const explosion = value => ({ shape: value.shape, colors: [...value.colors ?? []], fadeColors: [...value.fade_colors ?? []],
    hasTrail: !!value.has_trail, hasTwinkle: !!value.has_twinkle });
  const predicate = value => ({
    blockSet: value.blocks === undefined ? undefined : holderSet(value.blocks, 'blockIds'),
    properties: value.state === undefined ? undefined : Object.entries(value.state).map(([name, match]) => typeof match === 'object'
      ? { name, isExactMatch: false, value: { minValue: match.min, maxValue: match.max } }
      : { name, isExactMatch: true, value: { exactValue: String(match) } }),
    nbt: value.nbt === undefined ? undefined : value.nbt,
  });
  const adventure = node => {
    const value = plain(node);
    const list = Array.isArray(value) ? value : value.predicates ? [].concat(value.predicates) : [value];
    return { predicates: list.map(predicate), showTooltip: Array.isArray(value) ? true : shown(value) };
  };

  // Each component's 1.21.1 protocol data from its typed NBT. Missing ones keep their typed NBT.
  const components = {
    custom_data: typed, custom_name: text, item_name: text, intangible_projectile: typed, map_decorations: typed,
    debug_stick_state: typed, entity_data: typed, bucket_entity_data: typed, block_entity_data: typed, recipes: typed,
    lock: typed, container_loot: typed, 'too_many_agents:station': typed,
    lore: node => node.value.value.map(line => typed(element(node.value.type, line))),
    max_stack_size: plain, max_damage: plain, damage: plain, repair_cost: plain, map_color: plain, map_id: plain,
    custom_model_data: plain, enchantment_glint_override: plain, ominous_bottle_amplifier: plain, map_post_processing: plain,
    unbreakable: node => shown(plain(node)),
    rarity: plain, note_block_sound: plain,
    hide_additional_tooltip: () => undefined, hide_tooltip: () => undefined, fire_resistant: () => undefined, creative_slot_lock: () => undefined,
    enchantments: node => enchantments(plain(node)), stored_enchantments: node => { const { showTooltip, ...rest } = enchantments(plain(node)); return { ...rest, showInTooltip: showTooltip }; },
    can_place_on: adventure, can_break: adventure,
    attribute_modifiers: node => {
      const value = plain(node);
      const list = Array.isArray(value) ? value : value.modifiers ?? [];
      return { attributes: list.map(modifier => ({ typeId: id('minecraft:attribute', modifier.type), name: modifier.id, value: modifier.amount,
        operation: modifier.operation.replace(/^add_value$/, 'add').replace(/^add_multiplied_base$/, 'multiply_base').replace(/^add_multiplied_total$/, 'multiply_total'),
        slot: modifier.slot ?? 'any' })), showTooltip: Array.isArray(value) ? true : shown(value) };
    },
    food: node => {
      const value = plain(node);
      return { nutrition: value.nutrition, saturationModifier: value.saturation, canAlwaysEat: !!value.can_always_eat,
        secondsToEat: value.eat_seconds ?? Math.fround(1.6),
        usingConvertsTo: value.using_converts_to === undefined ? undefined : savedStack(value.using_converts_to),
        effects: (value.effects ?? []).map(entry => ({ effect: effect(entry.effect), probability: entry.probability ?? 1 })) };
    },
    tool: node => {
      const value = plain(node);
      return { rules: value.rules.map(rule => ({ blocks: holderSet(rule.blocks), speed: rule.speed, correctDropForBlocks: flag(rule.correct_for_drops, undefined) })),
        defaultMiningSpeed: value.default_mining_speed ?? 1, damagePerBlock: value.damage_per_block ?? 1 };
    },
    dyed_color: node => {
      const value = plain(node);
      return typeof value === 'number' ? { color: value, showTooltip: true } : { color: value.rgb, showTooltip: shown(value) };
    },
    potion_contents: node => {
      const value = plain(node);
      const full = typeof value === 'string' ? { potion: value } : value;
      return { potionId: full.potion === undefined ? undefined : id('minecraft:potion', full.potion), customColor: full.custom_color,
        customEffects: (full.custom_effects ?? []).map(effect) };
    },
    suspicious_stew_effects: node => ({ effects: plain(node).map(entry => ({ effect: id('minecraft:mob_effect', entry.id), duration: entry.duration ?? 160 })) }),
    writable_book_content: node => ({ pages: (plain(node).pages ?? []).map(page => typeof page === 'string' ? { content: page, filteredContent: undefined }
      : { content: page.raw, filteredContent: page.filtered }) }),
    written_book_content: node => {
      const value = node.value;
      const title = plain(value.title);
      const page = entry => entry.type === 'compound' && entry.value.raw !== undefined
        ? { content: typed(entry.value.raw), filteredContent: entry.value.filtered === undefined ? undefined : typed(entry.value.filtered) }
        : { content: typed(entry), filteredContent: undefined };
      const pages = value.pages ? value.pages.value.value.map(entry => page({ type: value.pages.value.type, value: entry })) : [];
      return { rawTitle: typeof title === 'string' ? title : title.raw, filteredTitle: typeof title === 'string' ? undefined : title.filtered,
        author: plain(value.author), generation: plain(value.generation) ?? 0, pages, resolved: !!plain(value.resolved) };
    },
    trim: node => {
      const value = plain(node);
      return { material: { materialId: id('minecraft:trim_material', value.material) }, pattern: { patternId: id('minecraft:trim_pattern', value.pattern) },
        showInTooltip: shown(value) };
    },
    instrument: node => ({ instrumentId: id('minecraft:instrument', plain(node)) }),
    jukebox_playable: node => {
      const value = plain(node);
      const song = typeof value === 'string' ? value : value.song;
      return { hasHolder: true, song: { songId: id('minecraft:jukebox_song', song) }, showInTooltip: typeof value === 'string' || shown(value) };
    },
    lodestone_tracker: node => {
      const value = plain(node);
      const [x, y, z] = value.target?.pos ?? [];
      return { globalPosition: value.target ? { dimension: value.target.dimension, position: { x, z, y } } : undefined, tracked: flag(value.tracked, true) };
    },
    firework_explosion: node => explosion(plain(node)),
    fireworks: node => {
      const value = plain(node);
      return { flightDuration: value.flight_duration ?? 0, explosions: (value.explosions ?? []).map(explosion) };
    },
    profile: node => {
      const value = plain(node);
      const full = typeof value === 'string' ? { name: value } : value;
      return { name: full.name, uuid: full.id === undefined ? undefined : uuid(full.id),
        properties: (full.properties ?? []).map(property => ({ name: property.name, value: property.value, signature: property.signature })) };
    },
    banner_patterns: node => ({ layers: plain(node).map(layer => ({ pattern: { patternId: id('minecraft:banner_pattern', layer.pattern) },
      colorId: COLORS.indexOf(layer.color) })) }),
    base_color: node => COLORS.indexOf(plain(node)),
    pot_decorations: node => ({ decorations: plain(node).map(item) }),
    block_state: node => ({ properties: Object.entries(plain(node)).map(([property, value]) => ({ property, value })) }),
    bees: node => ({ bees: node.value.value.map(bee => ({ nbtData: typed(bee.entity_data), ticksInHive: bee.ticks_in_hive.value,
      minTicksInHive: bee.min_ticks_in_hive.value })) }),
  };

  // What each projected component came from, so a stack a script sends back is the game's own again.
  const sources = new Map();
  const sourceKey = (type, data) => `${type}\n${JSON.stringify(encodeItemTransport(data))}`;
  function remember (type, data, value) {
    sources.set(sourceKey(type, data), value);
    if (sources.size > 4096) sources.delete(sources.keys().next().value);
  }

  function slot (stack) {
    if (!stack || !stack.count) return { itemCount: 0 };
    const added = Object.entries(stack.components ?? {});
    return { itemCount: stack.count, itemId: item(stack.item), addedComponentCount: added.length, removedComponentCount: stack.removed.length,
      components: added.map(([name, value]) => ({ type: shortName(name), data: component(name, value) })),
      removeComponents: stack.removed.map(name => ({ type: shortName(name) })) };
  }
  function component (name, value) {
    let data;
    if (Array.isArray(value)) {
      const contents = value.map(slot);
      data = name === 'minecraft:charged_projectiles' ? { projectiles: contents } : { contents };
    } else if (typeof value === 'number' || value === null) data = value === null ? undefined : value;
    else {
      const project = components[shortName(name)];
      data = project ? project(value) : typed(value);
    }
    remember(shortName(name), data, value);
    return data;
  }

  // A Slot back as the game's stack: components as they came, and the few a script can set from their data.
  function stack (value) {
    if (!value || !value.itemCount) return { count: 0 };
    const name = registries.items[value.itemId];
    if (typeof name !== 'string') throw new Error(`Unknown item id ${value.itemId}`);
    const components = {};
    for (const { type, data } of value.components ?? []) components[named(type)] = source(type, data);
    return { item: name, count: value.itemCount, components, removed: (value.removeComponents ?? []).map(({ type }) => named(type)) };
  }
  function source (type, data) {
    const known = sources.get(sourceKey(type, data));
    if (known !== undefined) return known;
    if (['custom_name', 'item_name'].includes(type)) return data;
    if (type === 'lore') {
      const kinds = new Set(data.map(line => line.type));
      return kinds.size === 1 ? { type: 'list', value: { type: data[0].type, value: data.map(line => line.value) } }
        : { type: 'list', value: { type: 'compound', value: data.map(line => ({ '': line })) } };
    }
    if (['repair_cost', 'damage', 'max_damage', 'max_stack_size', 'custom_model_data', 'map_id', 'map_color'].includes(type) && Number.isInteger(data))
      return { type: 'int', value: data };
    if (type === 'container' || type === 'bundle_contents') return data.contents.map(stack);
    if (type === 'charged_projectiles') return data.projectiles.map(stack);
    throw new Error(`a ${type} component the game didn't give can't be set`);
  }

  function metadata (values) {
    return values.map(([key, type, value]) => ({ key, type, value: metadataValue(type, value) }));
  }
  function metadataValue (type, value) {
    switch (type) {
      case 'float': return Math.fround(value);
      case 'long': return long(value);
      case 'component': case 'compound_tag': return typed(value);
      case 'optional_component': return value == null ? undefined : typed(value);
      case 'item_stack': return slot(value);
      case 'rotations': return { pitch: Math.fround(value.pitch), yaw: Math.fround(value.yaw), roll: Math.fround(value.roll) };
      case 'block_pos': return { x: value.x, z: value.z, y: value.y };
      case 'optional_block_pos': return value == null ? undefined : { x: value.x, z: value.z, y: value.y };
      case 'optional_uuid': case 'optional_living_entity_reference': return value == null ? undefined : value;
      case 'optional_block_state': return value == null ? 0 : value;
      case 'optional_unsigned_int': return value == null ? 0 : value + 1;
      case 'particle': return particle(value);
      case 'particles': return value.map(particle);
      case 'villager_data': {
        const data = plain(value);
        return { villagerType: id('minecraft:villager_type', data.type), villagerProfession: id('minecraft:villager_profession', data.profession), level: data.level };
      }
      case 'cat_variant': case 'frog_variant': return value?.id;
      case 'wolf_variant': case 'painting_variant': return { variantId: value?.id };
      case 'optional_global_pos': return value == null ? undefined : { dimension: value.dimension, position: { x: value.position.x, z: value.position.z, y: value.position.y } };
      case 'vector3': return { x: Math.fround(value.x), y: Math.fround(value.y), z: Math.fround(value.z) };
      case 'quaternion': return { x: Math.fround(value.x), y: Math.fround(value.y), z: Math.fround(value.z), w: Math.fround(value.w) };
      default:
        // Holders 1.21.1 doesn't have, by id; enums and numbers as they are.
        return value && typeof value === 'object' && 'id' in value && 'name' in value ? value.id : value;
    }
  }
  function particle (node) {
    const value = plain(node);
    const type = bare(value.type);
    const color = rgb => Array.isArray(rgb) ? rgb.map(Math.fround) : [((rgb >> 16) & 255) / 255, ((rgb >> 8) & 255) / 255, (rgb & 255) / 255].map(Math.fround);
    let data;
    if (['block', 'block_marker', 'falling_dust', 'dust_pillar'].includes(type)) data = blockState(value.block_state);
    else if (type === 'dust') { const [red, green, blue] = color(value.color); data = { red, green, blue, scale: value.scale }; }
    else if (type === 'dust_color_transition') {
      const [fromRed, fromGreen, fromBlue] = color(value.from_color), [toRed, toGreen, toBlue] = color(value.to_color);
      data = { fromRed, fromGreen, fromBlue, scale: value.scale, toRed, toGreen, toBlue };
    } else if (type === 'entity_effect') data = value.color;
    else if (type === 'item') data = savedStack(value.item);
    else if (type === 'sculk_charge') data = value.roll;
    else if (type === 'shriek') data = value.delay;
    return { type, data };
  }
  const blockState = () => { throw new Error('Block particles in metadata are not supported'); };

  return { slot, stack, metadata };
}

const COLORS = ['white', 'orange', 'magenta', 'light_blue', 'yellow', 'lime', 'pink', 'gray', 'light_gray', 'cyan', 'purple', 'blue', 'brown', 'green', 'red', 'black'];
const shortName = name => name.startsWith('minecraft:') ? name.slice(10) : name;
function uuid (ints) {
  const hex = ints.map(n => (n >>> 0).toString(16).padStart(8, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
function indexOf (names, label) {
  if (!Array.isArray(names)) throw new Error(`Missing ${label} registry`);
  const result = new Map();
  names.forEach((name, index) => { if (name != null) result.set(name, index); });
  return result;
}
