// Internal modules of the pinned PC 1.18 chunk implementation.
declare module 'prismarine-chunk/src/pc/common/BitArrayNoSpan.js' {
  export default class BitArray {
    constructor(options: { bitsPerValue: number; capacity: number });
    data: Uint32Array;
    set(index: number, value: number): void;
  }
}
declare module 'prismarine-chunk/src/pc/1.18/ChunkColumn.js' {
  import type BitArray from 'prismarine-chunk/src/pc/common/BitArrayNoSpan.js';
  type Position = { x: number; y: number; z: number };
  export type Palette = { value: number } | { palette?: number[]; maxBitsPerBlock?: number; get(i: number): number };
  export interface Section { data: Palette; solidBlockCount: number; toJson(): string }
  interface Chunk<B> {
    minY: number; worldHeight: number; numSections: number; maxBitsPerBlock: number; maxBitsPerBiome: number;
    sections: Section[]; biomes: { data: Palette }[];
    skyLightSections: BitArray[]; blockLightSections: BitArray[];
    skyLightMask: BitArray; blockLightMask: BitArray; emptySkyLightMask: BitArray; emptyBlockLightMask: BitArray;
    load(data: Uint8Array): void;
    getBlock(pos: Position): B;
    getBlockStateId(pos: Position): number;
    setBlockStateId(pos: Position, id: number): void;
    getBlockEntity(pos: Position): unknown;
    setBlockEntity(pos: Position, nbt: unknown): void;
    removeBlockEntity(pos: Position): void;
  }
  export default function upstreamFactory<B>(block: { fromStateId(state: number, biome: number): B }, data: object):
    new (options?: { minY?: number; worldHeight?: number }) => Chunk<B>;
}
