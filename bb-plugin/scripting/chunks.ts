// Bundle only this selected implementation. Upstream free Buffer identifiers
// require lexical browser Buffer injection; alias 'buffer' to 'buffer/'.
import upstreamFactory from 'prismarine-chunk/src/pc/1.18/ChunkColumn.js'
import BitArray from 'prismarine-chunk/src/pc/common/BitArrayNoSpan.js'
import { Buffer } from 'buffer/'
import type { Palette, Section } from 'prismarine-chunk/src/pc/1.18/ChunkColumn.js'
import type { VersionData } from './registry-data.mjs'

type ChunkRegistry = Pick<VersionData, 'blocksArray' | 'biomesArray'>
type Snapshot = {
  minY: number;
  worldHeight: number;
  data: string;
  skyLight: (string | number)[];
  blockLight: (string | number)[];
  blockEntities: { x: number; y: number; z: number; nbt: { type: string; value: object } }[];
};

const MAX_HEIGHT = 4096
const MAX_DATA_BYTES = 4 * 1024 * 1024
function requireValue (test: unknown, message: string): asserts test {
  if (!test) throw new Error(`Chunk: ${message}`)
}
function dimensions (minY: number, height: number) {
  requireValue(Number.isInteger(minY) && minY % 16 === 0 && Math.abs(minY) <= 1048576, 'invalid minY')
  requireValue(Number.isInteger(height) && height > 0 && height <= MAX_HEIGHT && height % 16 === 0, 'invalid worldHeight (16..4096, multiple of 16)')
}
function fromBase64 (value: string, maxBytes: number) {
  requireValue(typeof value === 'string' && value.length <= Math.ceil(maxBytes / 3) * 4, 'invalid or oversized base64 data')
  const bytes = Buffer.from(value, 'base64')
  requireValue(bytes.length <= maxBytes && bytes.toString('base64') === value, 'invalid base64 data')
  return bytes
}

// Same registry tables as Block, plus actual native-ID ordered biomesArray.
// No all-version minecraft-data import and no native operations in this class.
export function createChunkClass<B> (registry: ChunkRegistry, Block: { fromStateId(state: number, biome: number): B }) {
  requireValue(Array.isArray(registry.blocksArray) && Array.isArray(registry.biomesArray), 'blocksArray and biomesArray are required')
  requireValue(typeof Block?.fromStateId === 'function', 'shared Block constructor is required')
  const blocks = Object.fromEntries(registry.blocksArray.map(b => [b.id, b]))
  const blocksByStateId: VersionData['blocksArray'] = []
  for (const b of registry.blocksArray) for (let id = b.minStateId; id <= b.maxStateId; id++) blocksByStateId[id] = b
  const biomes = Object.fromEntries(registry.biomesArray.map(b => [b.id, b]))
  requireValue(registry.biomesArray.length > 0 && registry.biomesArray.every((b, i) => b.id === i), 'biomesArray must use contiguous native IDs')
  const mcData = { ...registry, blocks, blocksByStateId, biomes,
    version: { type: 'pc', majorVersion: '1.21', minecraftVersion: '1.21.1', '>=': (version: string) => {
      // These are the only feature comparisons made by the pinned factory.
      requireValue(version === '1.21.5' || version === '26.1', `unexpected upstream version comparison ${version}`)
      return false
    } } }
  const Upstream = upstreamFactory(Block, mcData)
  function configureBiomes (column: { biomes: { data: Palette }[]; maxBitsPerBiome: number }) {
    for (const section of column.biomes) {
      // Upstream defaults biome palette promotion to eight bits rather than
      // the actual native registry width (six for vanilla 1.21.1).
      if ('maxBitsPerBlock' in section.data) section.data.maxBitsPerBlock = column.maxBitsPerBiome
    }
  }

  // Validate the native container envelope before upstream can allocate from
  // lengths. Native containers use padded 64-bit words, never spanning values.
  function inspectWire (bytes: Buffer, column: { numSections: number; maxBitsPerBlock: number; maxBitsPerBiome: number }) {
    requireValue(bytes.length <= MAX_DATA_BYTES, 'column data exceeds 4 MiB')
    let offset = 0
    const take = (n: number) => { requireValue(offset + n <= bytes.length, 'truncated column data'); const start = offset; offset += n; return start }
    const byte = () => bytes[take(1)]
    const varint = () => {
      let value = 0
      for (let n = 0; n < 5; n++) {
        const b = byte()
        value += (b & 127) * 2 ** (7 * n)
        if (!(b & 128)) {
          requireValue(value <= 0x7fffffff && (n === 0 || value >= 2 ** (7 * n)), 'invalid or noncanonical VarInt')
          return value
        }
      }
      throw new Error('Chunk: oversized VarInt')
    }
    function container (capacity: number, indirectMax: number, globalBits: number, known: Record<number, unknown>) {
      const bits = byte()
      requireValue(bits === 0 || (bits >= (capacity === 4096 ? 4 : 1) && bits <= indirectMax) || bits === globalBits, 'unsupported palette bit width')
      if (bits === 0) {
        requireValue(known[varint()] !== undefined, 'unknown palette value')
        requireValue(varint() === 0, 'nonempty singleton data')
        return
      }
      if (bits <= indirectMax) {
        const count = varint()
        requireValue(count > 0 && count <= 2 ** bits, 'invalid palette length')
        for (let i = 0; i < count; i++) requireValue(known[varint()] !== undefined, 'unknown palette value')
      }
      const count = varint()
      requireValue(count === Math.ceil(capacity / Math.floor(64 / bits)), 'invalid packed word count')
      take(count * 8)
    }
    const counts = []
    for (let i = 0; i < column.numSections; i++) {
      const count = bytes.readInt16BE(take(2))
      // Native counts a non-empty block and its non-empty fluid separately, so water reaches 8192.
      requireValue(count >= 0 && count <= 8192, 'invalid non-air count')
      counts.push(count)
      container(4096, 8, column.maxBitsPerBlock, blocksByStateId)
      container(64, 3, column.maxBitsPerBiome, biomes)
    }
    requireValue(offset === bytes.length, 'trailing column data')
    return counts
  }
  function validateValues (data: Palette, capacity: number, known: Record<number, unknown>) {
    if ('value' in data) return // Singleton already validated from the wire.
    for (let i = 0; i < capacity; i++) requireValue(known[data.get(i)] !== undefined, 'unknown value or invalid palette index')
  }
  function lightLayer (value: string | number) {
    const result = new BitArray({ bitsPerValue: 4, capacity: 4096 })
    if (typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 15) {
      result.data.fill((value * 0x11111111) >>> 0)
    } else {
      requireValue(typeof value === 'string', 'invalid light layer')
      const bytes = fromBase64(value, 2048)
      requireValue(bytes.length === 2048, 'light layer must contain 2048 bytes')
      // DataLayer stores low nibble first; upstream network light reader reads
      // big-endian long pairs. Read native bytes explicitly, without that swap.
      for (let i = 0; i < 512; i++) result.data[i] = bytes.readUInt32LE(i * 4)
    }
    return result
  }

  return class ChunkColumn extends Upstream {
    constructor (options?: { minY?: number; worldHeight?: number }) {
      dimensions(options?.minY ?? -64, options?.worldHeight ?? 384)
      super(options)
      // Native global palettes use ceil(log2(size)); upstream's neededBits(64) is 7, not 6.
      this.maxBitsPerBiome = Math.ceil(Math.log2(registry.biomesArray.length))
      configureBiomes(this)
    }

    load (data: Uint8Array) {
      const bytes = Buffer.isBuffer(data) ? data : Buffer.from(data)
      const counts = inspectWire(bytes, this)
      const decoded = { numSections: this.numSections, maxBitsPerBlock: this.maxBitsPerBlock, maxBitsPerBiome: this.maxBitsPerBiome, sections: [] as Section[], biomes: [] as { data: Palette }[] }
      Upstream.prototype.load.call(decoded, bytes)
      for (let i = 0; i < this.numSections; i++) {
        validateValues(decoded.sections[i].data, 4096, blocksByStateId)
        validateValues(decoded.biomes[i].data, 64, biomes)
        // Singleton cave_air/void_air are nonzero IDs but have native count zero.
        decoded.sections[i].solidBlockCount = counts[i]
      }
      this.sections = decoded.sections
      this.biomes = decoded.biomes
      configureBiomes(this)
    }

    // Replaces one light layer; index 0 is the section below the world.
    setLightLayer (name: 'skyLight' | 'blockLight', index: number, value: string | number) {
      requireValue(Number.isInteger(index) && index >= 0 && index < this.numSections + 2, `invalid ${name} section`)
      requireValue(typeof value === 'string' || (Number.isInteger(value) && value >= 0 && value <= 15), `invalid ${name} layer`)
      const layer = lightLayer(value)
      const empty = layer.data.every(word => word === 0)
      this[`${name}Sections`][index] = layer
      this[`${name}Mask`].set(index, empty ? 0 : 1)
      const emptyMask = name === 'skyLight' ? this.emptySkyLightMask : this.emptyBlockLightMask
      emptyMask.set(index, empty ? 1 : 0)
    }

    // Integration extension. Publish only after this returns.
    static fromSnapshot (row: Snapshot) {
      const column = new this({ minY: row.minY, worldHeight: row.worldHeight })
      column.load(fromBase64(row.data, MAX_DATA_BYTES))
      for (const name of ['skyLight', 'blockLight'] as const) {
        const layers = row[name]
        requireValue(Array.isArray(layers) && layers.length === column.numSections + 2, `invalid ${name} layers`)
        for (let i = 0; i < layers.length; i++) column.setLightLayer(name, i, layers[i])
      }
      requireValue(Array.isArray(row.blockEntities) && row.blockEntities.length <= column.worldHeight * 256, 'invalid block entities')
      for (const entry of row.blockEntities) {
        requireValue(Number.isInteger(entry.x) && entry.x >= 0 && entry.x < 16 && Number.isInteger(entry.z) && entry.z >= 0 && entry.z < 16 && Number.isInteger(entry.y) && entry.y >= column.minY && entry.y < column.minY + column.worldHeight, 'block entity outside column')
        requireValue(entry.nbt?.type === 'compound' && entry.nbt.value && typeof entry.nbt.value === 'object', 'block entity requires typed compound NBT')
        column.setBlockEntity(entry, entry.nbt)
      }
      return column
    }
  }
}
