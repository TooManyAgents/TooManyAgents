import { extraItems, ownItems } from './own-registry.mjs';
import items from 'minecraft-data/minecraft-data/data/pc/1.21.1/items.json' with { type: 'json' };
import protocol from 'minecraft-data/minecraft-data/data/pc/1.21.1/protocol.json' with { type: 'json' };
import protodef from 'protodef';
import nbt from 'prismarine-nbt';
import minecraftTypes from 'minecraft-protocol/src/datatypes/compiler-minecraft.js';

// Only the pinned game's wire schema and item IDs belong in the host bundle.
const guestItems = [...items, ...ownItems(items)];
const guestItemIds = new Map(guestItems.map(item => [item.name.includes(':') ? item.name : `minecraft:${item.name}`, item.id]));
const codecs = new Map();
const MAX_BYTES = 2 * 1024 * 1024;
const MAX_ENTRIES = 65536;
const MAX_READS = 200000;
const MAX_DEPTH = 128;

// registries = {
//   items: ['minecraft:air', 'minecraft:stone', ...],
//   components: ['minecraft:custom_data', 'minecraft:max_stack_size', ...]
// }
// Array indices are native IDs; entries are full resource names or null holes.
// Supply immutable observations from the same world session as the bytes.
// We copy both maps. Unknown names can exist in the maps, but referencing them
// in a Slot fails explicitly. Custom component binary codecs cannot be guessed.
// Metadata also needs metadataSerializers and particles, keyed by native IDs.
// Additional registry fields (such as references) are ignored by these codecs.
// Item IDs (including nested Slots, trim ingredients/templates, decorations)
// become minecraft-data guest item IDs. All other registry IDs remain native;
// integration must expose their world-specific name/ID maps separately.
//
// Call once per world mapping. Up to four identical registry fingerprints are
// cached; nothing is compiled per item. Encode Java bytes with the current
// RegistryAccess and NeoForge ConnectionType.OTHER, not NEOFORGE.
export function createItemDecoder (registries) { return createItemCodec(registries).decode; }
export function createItemEncoder (registries) { return createItemCodec(registries).encode; }
export function createMetadataDecoder (registries) {
  if (!registries?.metadataSerializers || !registries?.particles) throw new Error('Missing native metadata registries');
  return createItemCodec(registries).decodeMetadata;
}

function createItemCodec (registries) {
  const items = registryEntries(registries?.items, 'items');
  const components = registryEntries(registries?.components, 'components');
  const serializers = registries?.metadataSerializers == null ? null : registryEntries(registries.metadataSerializers, 'metadata serializers');
  const particles = registries?.particles == null ? null : registryEntries(registries.particles, 'particles');
  const fingerprint = JSON.stringify([items, components, serializers, particles]);
  if (codecs.has(fingerprint)) return codecs.get(fingerprint);
  const extra = new Map(extraItems(guestItems, items.map(([, name]) => name)).map(item => [item.name, item.id]));
  const itemIds = new Map(items.map(([id, name]) => [id, guestItemIds.get(name) ?? extra.get(name)]));
  const types = correctedTypes();
  const metadataType = types.entityMetadataEntry[1].find(field => field.name === 'type');
  const particleType = types.Particle[1].find(field => field.name === 'type');
  const knownSerializers = new Set(Object.values(metadataType.type[1].mappings));
  const knownParticles = new Set(Object.values(particleType.type[1].mappings));
  const serializerNames = new Map((serializers ?? []).filter(([, name]) => name.startsWith('minecraft:') && knownSerializers.has(name.slice(10)))
    .map(([id, name]) => [id, name.slice(10)]));
  const particleNames = new Map((particles ?? []).filter(([, name]) => name.startsWith('minecraft:') && knownParticles.has(name.slice(10)))
    .map(([id, name]) => [id, name.slice(10)]));
  types.metadataLong = 'varlong';
  types.entityMetadataEntry[1].find(field => field.name === 'value').type[1].fields.long = 'metadataLong';
  types.metadataSerializerType = metadataType.type;
  types.metadataParticleType = particleType.type;
  metadataType.type = 'metadataSerializerType';
  particleType.type = 'metadataParticleType';
  const knownComponents = new Set(Object.values(types.SlotComponentType[1].mappings));
  const componentNames = new Map(components.filter(([, name]) => name.startsWith('minecraft:') && knownComponents.has(name.slice(10)))
    .map(([id, name]) => [id, name.slice(10)]));
  // These are the exact codecs registered by Stations and Screens. Other mod codecs remain unsupported.
  const ownComponents = new Set(['too_many_agents:station', 'too_many_agents:screen', 'too_many_agents:summoning_rod']);
  for (const [id, name] of components) if (ownComponents.has(name)) componentNames.set(id, name);
  types.SlotComponentType[1].mappings = Object.fromEntries(componentNames);
  types.itemWireItemId = 'varint';
  types.Slot[1][1].type[1].default[1].find(field => field.name === 'itemId').type = 'itemWireItemId';
  types.ArmorTrimMaterial[1].find(field => field.name === 'ingredientId').type = 'itemWireItemId';
  types.ArmorTrimPattern[1].find(field => field.name === 'templateItemId').type = 'itemWireItemId';
  const componentFields = types.SlotComponent[1][1].type[1].fields;
  // Station.STREAM_CODEC is ByteBufCodecs.fromCodec(Station.CODEC): unnamed network NBT.
  componentFields['too_many_agents:station'] = 'anonymousNbt';
  // Screen.STREAM_CODEC writes these four STRING_UTF8 fields, in this order.
  componentFields['too_many_agents:screen'] = ['container', ['id', 'name', 'url', 'openedBy'].map(name => ({ name, type: 'string' }))];
  // SummoningRod.Settings.STREAM_CODEC writes these four STRING_UTF8 fields, in this order.
  componentFields['too_many_agents:summoning_rod'] = ['container', ['providerId', 'projectRef', 'projectId', 'color'].map(name => ({ name, type: 'string' }))];
  componentFields.pot_decorations[1][0].type[1].type = 'itemWireItemId';

  const compiler = new protodef.Compiler.ProtoDefCompiler();
  compiler.addTypes(minecraftTypes);
  // Pinned writer skips the inline-holder discriminator, leaving garbage bytes.
  compiler.writeCompiler.addTypes({
    registryEntryHolder: ['parametrizable', (compiler, opts) => compiler.wrapCode(`
      if (value.${opts.baseName} != null) {
        offset = ${compiler.callType(`value.${opts.baseName} + 1`, 'varint')}
      } else if (value.${opts.otherwise.name}) {
        buffer[offset++] = 0
        offset = ${compiler.callType(`value.${opts.otherwise.name}`, opts.otherwise.type)}
      } else throw new Error('Invalid registry holder')
      return offset
    `)],
  });
  compiler.addTypesToCompile(types);
  nbt.addTypesToCompiler('big', compiler);
  // Check lengths before looping, including arrays of zero-byte values.
  compiler.readCompiler.addTypes({
    array: ['parametrizable', (compiler, array) => {
      let code;
      if (array.countType) code = `const { value: count, size: countSize } = ${compiler.callType(array.countType)}\n`;
      else if (array.count !== undefined) code = `const count = ${array.count}\nconst countSize = 0\n`;
      else throw new Error('Array lacks a count');
      code += `if (!Number.isInteger(count) || count < 0 || count > ${MAX_ENTRIES}) throw new Error('Item array count exceeds bounds')\n`;
      code += 'const data = []\nlet size = countSize\n';
      code += `for (let i = 0; i < count; i++) {\nconst elem = ${compiler.callType(array.type, 'offset + size')}\ndata.push(elem.value)\nsize += elem.size\n}\n`;
      return compiler.wrapCode(code + 'return { value: data, size }');
    }],
    registryEntryHolderSet: ['parametrizable', (compiler, opts) => compiler.wrapCode(`
      const { value: n, size: nSize } = ${compiler.callType('varint')}
      if (n < 0 || n > ${MAX_ENTRIES + 1}) throw new Error('Unsupported or oversized holder set')
      if (n === 0) {
        const base = ${compiler.callType(opts.base.type, 'offset + nSize')}
        return { value: { ${opts.base.name}: base.value }, size: base.size + nSize }
      }
      const set = []
      let size = nSize
      for (let i = 0; i < n - 1; i++) {
        const entry = ${compiler.callType(opts.otherwise.type, 'offset + size')}
        set.push(entry.value)
        size += entry.size
      }
      return { value: { ${opts.otherwise.name}: set }, size }
    `)],
  });
  const proto = compiler.compileProtoDefSync();
  const readers = proto.readCtx;
  readers.itemWireItemId = (buffer, offset) => {
    const result = readers.varint(buffer, offset);
    const mapped = itemIds.get(result.value);
    if (mapped === undefined) throw new Error(`Unsupported native item ID ${result.value}`);
    return { value: mapped, size: result.size };
  };
  readers.SlotComponentType = (buffer, offset) => {
    const result = readers.varint(buffer, offset);
    const name = componentNames.get(result.value);
    if (name === undefined) throw new Error(`Unsupported native component ID ${result.value}`);
    return { value: name, size: result.size };
  };
  for (const [type, names, enabled] of [['metadataSerializerType', serializerNames, serializers], ['metadataParticleType', particleNames, particles]]) {
    if (enabled) readers[type] = (buffer, offset) => {
      const result = readers.varint(buffer, offset);
      const name = names.get(result.value);
      if (name === undefined) throw new Error(`Unsupported native ${type} ID ${result.value}`);
      return { value: name, size: result.size };
    };
  }
  // Pinned minecraft-protocol aliases VarLong to the lossy 32-bit VarInt reader.
  // Reuse the existing signed-long representation and tagged transport.
  readers.metadataLong = (buffer, offset) => {
    let bits = 0n;
    for (let i = 0; i < 10; i++) {
      if (offset + i >= buffer.length) throw new Error('Truncated metadata long');
      const byte = buffer[offset + i];
      if (i === 9 && byte > 1) throw new Error('Metadata long exceeds 64 bits');
      bits |= BigInt(byte & 127) << BigInt(i * 7);
      if (!(byte & 128)) {
        const fixed = Buffer.alloc(8);
        fixed.writeBigUInt64BE(bits);
        return { value: readers.i64(fixed, 0).value, size: i + 1 };
      }
    }
    throw new Error('Unterminated metadata long');
  };
  const readSlot = readers.Slot;
  readers.Slot = (buffer, offset) => {
    const count = readers.varint(buffer, offset).value;
    if (count < 0 || count > MAX_ENTRIES) throw new Error('Item count exceeds bounds');
    return readSlot(buffer, offset);
  };
  // StringTag.write and NbtIo compound keys use DataOutput.writeUTF (MUTF-8).
  // Normal UTF-8 decoding corrupts NUL and UTF-16 surrogate code units.
  readers.shortString = (buffer, offset) => {
    if (offset + 2 > buffer.length) throw new Error('Truncated NBT string');
    const length = buffer.readUInt16BE(offset);
    const end = offset + 2 + length;
    if (end > buffer.length) throw new Error('Truncated NBT string');
    const units = [];
    for (let cursor = offset + 2; cursor < end;) {
      const first = buffer[cursor++];
      if (first <= 0x7f) units.push(first);
      else if ((first & 0xe0) === 0xc0) {
        if (cursor >= end || (buffer[cursor] & 0xc0) !== 0x80) throw new Error('Invalid modified UTF-8');
        units.push(((first & 31) << 6) | (buffer[cursor++] & 63));
      } else if ((first & 0xf0) === 0xe0) {
        if (cursor + 1 >= end || (buffer[cursor] & 0xc0) !== 0x80 || (buffer[cursor + 1] & 0xc0) !== 0x80) throw new Error('Invalid modified UTF-8');
        units.push(((first & 15) << 12) | ((buffer[cursor++] & 63) << 6) | (buffer[cursor++] & 63));
      } else throw new Error('Invalid modified UTF-8');
    }
    let value = '';
    for (let i = 0; i < units.length; i += 4096) value += String.fromCharCode(...units.slice(i, i + 4096));
    return { value, size: length + 2 };
  };
  readers.nbtTagName = (buffer, offset) => readers.shortString(buffer, offset);
  const readNbtType = readers.nbtMapper;
  readers.nbtMapper = (buffer, offset) => {
    const result = readNbtType(buffer, offset);
    if (!['end', 'byte', 'short', 'int', 'long', 'float', 'double', 'byteArray', 'string', 'list', 'compound', 'intArray', 'longArray'].includes(result.value)) {
      throw new Error('Unknown NBT tag type');
    }
    return result;
  };
  // Upstream accepts a missing terminator and assigns __proto__ as a setter.
  // Preserve every own NBT key and require an actual compound end tag.
  readers.compound = (buffer, offset) => {
    const start = offset;
    const value = {};
    while (true) {
      if (offset >= buffer.length) throw new Error('Unterminated NBT compound');
      if (buffer[offset] === 0) return { value, size: offset - start + 1 };
      const result = readers.nbt(buffer, offset);
      Object.defineProperty(value, result.value.name, {
        value: { type: result.value.type, value: result.value.value },
        enumerable: true, writable: true, configurable: true,
      });
      offset += result.size;
    }
  };
  readers.entityMetadata = (buffer, offset) => {
    const value = [], seen = new Set();
    let cursor = offset;
    while (true) {
      if (cursor >= buffer.length) throw new Error('Truncated metadata terminator');
      if (buffer[cursor] === 255) return { value, size: cursor + 1 - offset };
      if (value.length >= 255 || seen.has(buffer[cursor])) throw new Error('Duplicate or excessive metadata keys');
      seen.add(buffer[cursor]);
      const entry = readers.entityMetadataEntry(buffer, cursor);
      value.push(entry.value); cursor += entry.size;
    }
  };
  let depth = 0;
  let reads = 0;
  for (const [name, read] of Object.entries(readers)) {
    if (typeof read !== 'function') continue;
    readers[name] = (buffer, offset, ...args) => {
      if (++reads > MAX_READS || ++depth > MAX_DEPTH) throw new Error('Item structure exceeds bounds');
      try {
        if (!Number.isInteger(offset) || offset < 0 || offset > buffer.length) throw new Error('Item read outside buffer');
        const result = read(buffer, offset, ...args);
        if (!Number.isInteger(result.size) || result.size < 0 || offset + result.size > buffer.length) throw new Error('Truncated item wire');
        return result;
      } finally { depth--; }
    };
  }
  const decodeWire = (base64, type, maxBytes = MAX_BYTES) => {
    // Buffer.from alone accepts malformed base64. Require a canonical envelope.
    if (typeof base64 !== 'string' || !base64.length || base64.length > 4 * Math.ceil(MAX_BYTES / 3)
      || base64.length % 4 !== 0 || !/^[A-Za-z0-9+/]*={0,2}$/.test(base64)) throw new Error('Invalid item base64');
    const buffer = Buffer.from(base64, 'base64');
    if (buffer.length > maxBytes || buffer.toString('base64') !== base64) throw new Error('Invalid item base64');
    depth = 0;
    reads = 0;
    const result = proto.read(buffer, 0, type);
    if (result.size !== buffer.length) throw new Error('Trailing item wire bytes');
    return result.value;
  };
  const decode = base64 => decodeWire(base64, 'Slot');
  const decodeMetadata = (base64, nonDefaultKeys) => {
    if (!serializers || !particles) throw new Error('Missing native metadata registries');
    const entries = decodeWire(base64, 'entityMetadata', 256 * 1024);
    if (!Array.isArray(entries) || entries.length > 255) throw new Error('Metadata entry limit');
    const keys = new Set();
    for (const entry of entries) {
      if (!Number.isInteger(entry.key) || entry.key < 0 || entry.key >= 255 || keys.has(entry.key)) throw new Error('Invalid or duplicate metadata key');
      keys.add(entry.key);
    }
    if (!Array.isArray(nonDefaultKeys) || nonDefaultKeys.length > entries.length || new Set(nonDefaultKeys).size !== nonDefaultKeys.length
      || nonDefaultKeys.some(key => !Number.isInteger(key) || !keys.has(key))) throw new Error('Invalid non-default metadata keys');
    return { values: encodeItemTransport(entries), nonDefaultKeys: nonDefaultKeys.slice() };
  };
  const writers = proto.writeCtx, sizes = proto.sizeOfCtx;
  const nativeItemIds = new Map([...itemIds].filter(([, guest]) => guest !== undefined).map(([native, guest]) => [guest, native]));
  const nativeComponents = new Map([...componentNames].map(([id, name]) => [name, id]));
  function mapped(map, value, label) {
    if (!map.has(value)) throw new Error(`Unsupported ${label} ${value}`);
    return map.get(value);
  }
  writers.itemWireItemId = (value, buffer, offset) => writers.varint(mapped(nativeItemIds, value, 'guest item ID'), buffer, offset);
  sizes.itemWireItemId = value => sizes.varint(mapped(nativeItemIds, value, 'guest item ID'));
  writers.SlotComponentType = (value, buffer, offset) => writers.varint(mapped(nativeComponents, value, 'component'), buffer, offset);
  sizes.SlotComponentType = value => sizes.varint(mapped(nativeComponents, value, 'component'));
  function modifiedUtf8(value) {
    if (typeof value !== 'string') throw new Error('NBT string must be a string');
    const bytes = [];
    for (let i = 0; i < value.length; i++) {
      const unit = value.charCodeAt(i);
      if (unit > 0 && unit < 128) bytes.push(unit);
      else if (unit < 2048) bytes.push(0xc0 | unit >> 6, 0x80 | unit & 63);
      else bytes.push(0xe0 | unit >> 12, 0x80 | unit >> 6 & 63, 0x80 | unit & 63);
      if (bytes.length > 65535) throw new Error('NBT string exceeds modified UTF-8 limit');
    }
    return Buffer.from(bytes);
  }
  sizes.shortString = value => modifiedUtf8(value).length + 2;
  writers.shortString = (value, buffer, offset) => {
    const bytes = modifiedUtf8(value);
    buffer.writeUInt16BE(bytes.length, offset);
    bytes.copy(buffer, offset + 2);
    return offset + bytes.length + 2;
  };
  sizes.nbtTagName = sizes.shortString;
  writers.nbtTagName = writers.shortString;
  const sizeSlot = sizes.Slot;
  sizes.Slot = value => {
    if (!value || !Number.isInteger(value.itemCount) || value.itemCount < 0 || value.itemCount > MAX_ENTRIES)
      throw new Error('Invalid item count');
    if (value.itemCount !== 0 && (!Array.isArray(value.components) || !Array.isArray(value.removeComponents)
      || value.addedComponentCount !== value.components.length || value.removedComponentCount !== value.removeComponents.length))
      throw new Error('Inconsistent component counts');
    return sizeSlot(value);
  };
  for (const [name, [min, max]] of Object.entries({ varint: [-2147483648, 2147483647],
    i8: [-128,127], u8: [0,255], i16: [-32768,32767], u16: [0,65535],
    i32: [-2147483648,2147483647], u32: [0,4294967295] })) {
    const write = writers[name];
    if (typeof write !== 'function') continue;
    writers[name] = (value, ...args) => {
      if (!Number.isInteger(value) || value < min || value > max) throw new Error(`Invalid ${name} item value`);
      return write(value, ...args);
    };
  }
  let operations = 0, writeDepth = 0;
  for (const context of [sizes, writers]) for (const [name, fn] of Object.entries(context)) {
    if (typeof fn !== 'function') continue;
    context[name] = (...args) => {
      if (++operations > MAX_READS || ++writeDepth > MAX_DEPTH) throw new Error('Item encoding exceeds bounds');
      try {
        const result = fn(...args);
        if (!Number.isSafeInteger(result) || result < 0 || result > MAX_BYTES) throw new Error('Item encoding exceeds byte bounds');
        return result;
      } finally { writeDepth--; }
    };
  }
  const encode = value => {
    // Validate the entire supplied tree, including unused fields, before schema traversal.
    if (JSON.stringify(encodeItemTransport(value)).length > MAX_BYTES) throw new Error('Item input exceeds bounds');
    operations = writeDepth = 0;
    const size = proto.sizeOf(value, 'Slot');
    if (size > MAX_BYTES) throw new Error('Item wire exceeds bounds');
    const buffer = Buffer.alloc(size);
    const end = proto.write(value, buffer, 0, 'Slot');
    if (end !== size) throw new Error('Item writer size mismatch');
    const base64 = buffer.toString('base64');
    decode(base64); // Require a fully bounded, consumable Slot, not unchecked writer output.
    return base64;
  };
  const codec = { decode, encode, decodeMetadata };
  if (codecs.size === 4) codecs.delete(codecs.keys().next().value);
  codecs.set(fingerprint, codec);
  return codec;
}

function registryEntries (mapping, label) {
  if (!Array.isArray(mapping) || !mapping.length || mapping.length > MAX_ENTRIES) throw new Error(`Invalid ${label} registry array`);
  const entries = [];
  const names = new Set();
  for (let id = 0; id < mapping.length; id++) {
    const name = mapping[id];
    if (name == null) continue;
    if (typeof name !== 'string' || name.length > 512 || !/^[a-z0-9_.-]+:[a-z0-9/_.-]+$/.test(name) || names.has(name)) throw new Error(`Invalid or duplicate ${label} registry name`);
    names.add(name);
    entries.push([id, name]);
  }
  if (!entries.length) throw new Error(`Empty ${label} registry`);
  return entries;
}

function correctedTypes () {
  const types = structuredClone(protocol.types);
  // Native 1.21.1 GlobalPos includes a dimension AND packed BlockPos.
  types.entityMetadataEntry[1].find(field => field.name === 'value').type[1].fields.optional_global_pos = ['option', ['container', [
    { name: 'dimension', type: 'string' }, { name: 'position', type: 'position' },
  ]]];
  // Native PaintingVariant has VarInt dimensions; title/author arrived later.
  types.EntityMetadataPaintingVariant = ['container', [
    { name: 'width', type: 'varint' }, { name: 'height', type: 'varint' }, { name: 'assetId', type: 'string' },
  ]];
  const fields = types.SlotComponent[1][1].type[1].fields;
  // PotionContents.STREAM_CODEC: no customName until after PC1.21.1.
  fields.potion_contents[1] = fields.potion_contents[1].filter(field => field.name !== 'customName');
  // FoodProperties: optional nonempty stack, then full MobEffectInstances.
  fields.food[1].find(field => field.name === 'usingConvertsTo').type = ['option', 'Slot'];
  fields.food[1].find(field => field.name === 'effects').type[1].type[1].find(field => field.name === 'effect').type = 'ItemPotionEffect';
  // Filterable<Component> and BlockPredicate write a boolean before optional NBT.
  types.ItemWrittenBookPage[1].find(field => field.name === 'filteredContent').type = ['option', 'anonymousNbt'];
  types.ItemBlockPredicate[1].find(field => field.name === 'nbt').type = ['option', 'anonymousNbt'];
  // Instrument.DIRECT_STREAM_CODEC: sound holder, VarInt ticks, float range.
  types.InstrumentData[1] = types.InstrumentData[1].filter(field => field.name !== 'description');
  types.InstrumentData[1].find(field => field.name === 'useDuration').type = 'varint';
  // TrimMaterial: model index float, and armor-material registry IDs as map keys.
  types.ArmorTrimMaterial[1].splice(2, 0, { name: 'itemModelIndex', type: 'f32' });
  types.ArmorTrimMaterial[1].find(field => field.name === 'overrideArmorAssets').type[1].type[1].find(field => field.name === 'key').type = 'varint';
  // StatePropertiesPredicate.RangedMatcher: both endpoints are optional strings.
  for (const field of types.ItemBlockProperty[1].find(field => field.name === 'value').type[1].fields.false[1]) field.type = ['option', 'string'];
  return types;
}

// Fully tagged trees cannot collide with strings, arrays, objects or NBT keys.
// Both transport functions are self-contained: at guest bundle BUILD time,
// emit `export const decodeItemTransport = ${decodeItemTransport.toString()}`
// from the trusted host into a virtual module. Do not bundle this host module
// (and its protocol imports) into QuickJS or give scripts a loader/eval hook.
// Numeric long bits and valueOf/toString survive; raw bytes remain the caller's
// separate diagnostic data. JS numbers cannot retain NaN payload bit patterns.
export function encodeItemTransport (value) {
  let nodes = 0;
  const ancestors = new Set();
  function visit (value, depth) {
    if (++nodes > 200000 || depth > 128) throw new Error('Item transport exceeds bounds');
    if (value === undefined) return ['u'];
    if (value === null) return ['null'];
    if (typeof value === 'boolean') return ['b', value];
    if (typeof value === 'string') return ['s', value];
    if (typeof value === 'number') return ['n', Number.isNaN(value) ? 'NaN' : value === Infinity ? '+Infinity' : value === -Infinity ? '-Infinity' : Object.is(value, -0) ? '-0' : value];
    if (typeof value !== 'object' || ancestors.has(value)) throw new Error('Unsupported or cyclic item transport value');
    if (Array.isArray(value) && value.length === 2 && typeof value.valueOf() === 'bigint') {
      if (!value.every(word => Number.isInteger(word) && word >= -2147483648 && word <= 2147483647)) throw new Error('Invalid signed long');
      return ['i64', value[0], value[1]];
    }
    ancestors.add(value);
    try {
      return Array.isArray(value) ? ['a', value.map(child => visit(child, depth + 1))]
        : ['o', Object.keys(value).map(key => [key, visit(value[key], depth + 1)])];
    } finally { ancestors.delete(value); }
  }
  return ['item-wire-v1', visit(value, 0)];
}

export function decodeItemTransport (encoded) {
  // Same observable arithmetic/string behavior as protodef's SignedBigInt.
  class SignedBigInt extends Array {
    valueOf () {
      // QuickJS 0.32.0's bundled runtime mishandles asUintN(32, -1n).
      const bits = ((BigInt(this[0]) << 32n) | (BigInt(this[1]) & 0xffffffffn)) & 0xffffffffffffffffn;
      return (bits & 0x8000000000000000n) ? bits - 0x10000000000000000n : bits;
    }
    toString () { return this.valueOf().toString(); }
    [Symbol.for('nodejs.util.inspect.custom')] () { return this.valueOf(); }
  }
  if (!Array.isArray(encoded) || encoded.length !== 2 || encoded[0] !== 'item-wire-v1') throw new Error('Invalid item transport envelope');
  let nodes = 0;
  function visit (node, depth) {
    if (++nodes > 200000 || depth > 128) throw new Error('Item transport exceeds bounds');
    if (!Array.isArray(node)) throw new Error('Invalid item transport node');
    const [tag, value] = node;
    if (tag === 'u' && node.length === 1) return undefined;
    if (tag === 'null' && node.length === 1) return null;
    if (tag === 'b' && node.length === 2 && typeof value === 'boolean') return value;
    if (tag === 's' && node.length === 2 && typeof value === 'string') return value;
    if (tag === 'n' && node.length === 2) {
      if (typeof value === 'number' && Number.isFinite(value)) return value;
      if (value === 'NaN') return NaN;
      if (value === '+Infinity') return Infinity;
      if (value === '-Infinity') return -Infinity;
      if (value === '-0') return -0;
    }
    if (tag === 'i64' && node.length === 3 && node.slice(1).every(word => Number.isInteger(word) && word >= -2147483648 && word <= 2147483647)) return new SignedBigInt(node[1], node[2]);
    if (tag === 'a' && node.length === 2 && Array.isArray(value)) return value.map(child => visit(child, depth + 1));
    if (tag === 'o' && node.length === 2 && Array.isArray(value)) {
      const result = {};
      for (const pair of value) {
        if (!Array.isArray(pair) || pair.length !== 2 || typeof pair[0] !== 'string' || Object.hasOwn(result, pair[0])) throw new Error('Invalid item transport property');
        Object.defineProperty(result, pair[0], { value: visit(pair[1], depth + 1), enumerable: true, writable: true, configurable: true });
      }
      return result;
    }
    throw new Error('Invalid item transport node');
  }
  return visit(encoded[1], 0);
}
