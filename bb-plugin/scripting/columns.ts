import { Vec3 } from 'vec3';
import type { Bot, Block } from './api/index.js';

import type { RawBlock, ValidBlock } from './blocks.js';

// Java sends state IDs of the registry the blocks come from, and column decoding checks every palette against it.
function atPosition(raw: RawBlock, position: Vec3) {
  return Object.assign(raw as ValidBlock, { position }) satisfies Block;
}
type BlockEntity = { x: number; y: number; z: number; nbt: unknown };
type Snapshot = {
  x: number;
  z: number;
  minY: number;
  worldHeight: number;
  data: string;
  skyLight: (number | string)[];
  blockLight: (number | string)[];
  blockEntities: (BlockEntity & { nbt: { type: string; value: object } })[];
};
type Section = { data: { value?: number; palette?: number[] }; toJson(): string };
type Column = {
  minY: number;
  sections: Section[];
  getBlock(p: Vec3): RawBlock;
  getBlockStateId(p: {x: number; y: number; z: number}): number;
  setBlockStateId(p: Vec3, state: number): void;
  getBlockEntity(p: Vec3): unknown;
  setBlockEntity(p: Vec3, nbt: unknown): void;
  removeBlockEntity(p: Vec3): void;
  setLightLayer(name: 'skyLight' | 'blockLight', index: number, value: string | number): void;
};
type View = {
  dimension: string;
  minY: number;
  worldHeight: number;
  radius: number;
  removed: string[];
  columns: Record<string, Snapshot>;
  blocks: number[];
  blockEntities: BlockEntity[];
  light: { x: number; y: number; z: number; sky: string | number; block: string | number }[];
  /** loaded chunks in range still to come, a few each frame */
  more?: boolean;
};

// The chunks around the body, as Java sends them: each chunk once when it comes into
// range, then its block, block entity and light changes.
export function installColumns(bot: Bot, ChunkColumn: { fromSnapshot(row: Snapshot): Column }) {
  let minY = -64, worldHeight = 384, radius = 32, dimension: string | undefined;
  const key = (x: number, z: number) => `${x},${z}`;
  const local = (p: Vec3) => new Vec3(Math.floor(p.x) & 15, Math.floor(p.y), Math.floor(p.z) & 15);
  // Decoding one takes milliseconds and most are never read, so each waits as sent until it is.
  const columns = new Map<string, Column | Snapshot>();
  const loadWaiters = new Set<() => void>();
  let more = false;
  const arrivalWaiters = new Set<() => void>();
  // Once every loaded chunk in range has arrived: a script starts with the 3x3 around the body, and the rest over the next ticks.
  const arrived = () => more ? new Promise<void>(resolve => { arrivalWaiters.add(resolve); }) : Promise.resolve();
  function columnOf(id: string) {
    const held = columns.get(id);
    if (!held || !('data' in held)) return held;
    const column = ChunkColumn.fromSnapshot(held);
    columns.set(id, column);
    return column;
  }
  const columnAt = (p: Vec3) => columnOf(key(Math.floor(p.x / 16), Math.floor(p.z / 16)));
  const methods = { waitForChunksToLoad: async () => {
    // The chunks the agent's render distance covers; those not loaded in the world may never arrive.
    const { x, z } = bot.entity.position.floored();
    const wanted: string[] = [];
    for (let cz = Math.floor((z - radius) / 16); cz <= Math.floor((z + radius) / 16); cz++)
      for (let cx = Math.floor((x - radius) / 16); cx <= Math.floor((x + radius) / 16); cx++) wanted.push(key(cx, cz));
    // Recheck the whole target; an earlier column may have unloaded.
    const complete = () => wanted.every(id => columns.has(id));
    if (complete()) return;
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => {
        loadWaiters.delete(check);
        reject(new Error('Timeout waiting for complete nearby columns after 10000ms'));
      }, 10000);
      function check() {
        if (!complete()) return;
        clearTimeout(timer); loadWaiters.delete(check); resolve();
      }
      loadWaiters.add(check);
    });
  } } satisfies Pick<Bot, 'waitForChunksToLoad'>;
  Object.assign(bot, methods);
  function getBlock(position: Vec3, extraInfos = true) {
    if (position.y < minY || position.y >= minY + worldHeight) return null;
    const column = columnAt(position);
    if (!column) return null;
    const block = atPosition(column.getBlock(local(position)), position.floored());
    if (!extraInfos) block.entity = undefined;
    return block;
  }
  // Native state ID at an integer cell, or -1 outside observed columns.
  function stateId(x: number, y: number, z: number) {
    if (y < minY || y >= minY + worldHeight) return -1;
    const column = columnOf(key(x >> 4, z >> 4));
    return column ? column.getBlockStateId({ x: x & 15, y, z: z & 15 }) : -1;
  }
  // State IDs a 16x16x16 section may contain, or null when unknown or unpaletted.
  function sectionStates(x: number, y: number, z: number) {
    const data = columnOf(key(x, z))?.sections[y - minY / 16]?.data;
    if (!data) return null;
    return 'value' in data && data.value !== undefined ? [data.value] : data.palette ?? null;
  }
  // Returns the blocks that changed, with their earlier state, and the block entities that changed.
  function update(view: View | null | undefined, trackBlocks: boolean, trackBlockEntities = false) {
    const changes: [Block, Vec3][] = [], blockEntities: Vec3[] = [];
    if (!view) return { changes, blockEntities };
    if (dimension !== undefined && dimension !== view.dimension) columns.clear();
    dimension = view.dimension;
    minY = view.minY; worldHeight = view.worldHeight; radius = view.radius;
    for (const id of view.removed) columns.delete(id);
    for (const [id, row] of Object.entries(view.columns)) {
      // What changed is only worked out for a chunk sent before, and only for listeners.
      const old = trackBlocks || trackBlockEntities ? columnOf(id) : undefined;
      if (!old) { columns.set(id, row); continue; }
      const column = ChunkColumn.fromSnapshot(row);
      // A chunk is sent again in full after too many changes at once.
      if (trackBlockEntities) for (const entry of row.blockEntities) {
        const position = new Vec3(entry.x, entry.y, entry.z);
        if (JSON.stringify(old.getBlockEntity(position) ?? null) !== JSON.stringify(entry.nbt))
          blockEntities.push(new Vec3(row.x * 16 + entry.x, entry.y, row.z * 16 + entry.z));
      }
      if (trackBlocks) {
        for (let i = 0; i < column.sections.length; i++) {
          if (old.minY === column.minY && old.sections?.[i]?.toJson() === column.sections[i].toJson()) continue;
          for (let y = 0; y < 16; y++) for (let z = 0; z < 16; z++) for (let x = 0; x < 16; x++) {
            const p = new Vec3(x, minY + i * 16 + y, z);
            if (old.getBlockStateId(p) === column.getBlockStateId(p)) continue;
            const before = atPosition(old.getBlock(p), new Vec3(row.x * 16 + x, p.y, row.z * 16 + z));
            changes.push([before, before.position]);
          }
        }
      }
      columns.set(id, column);
    }
    const blocks = view.blocks;
    for (let n = 0; n < blocks.length; n += 4) {
      const position = new Vec3(blocks[n], blocks[n + 1], blocks[n + 2]);
      const column = columnAt(position);
      if (!column) continue;
      const at = local(position);
      if (column.getBlockStateId(at) === blocks[n + 3]) continue;
      if (trackBlocks) { const before = atPosition(column.getBlock(at), position); changes.push([before, position]); }
      column.setBlockStateId(at, blocks[n + 3]);
    }
    for (const entry of view.blockEntities) {
      const position = new Vec3(entry.x, entry.y, entry.z);
      const column = columnAt(position);
      if (!column) continue;
      const at = local(position), previous = column.getBlockEntity(at);
      if (JSON.stringify(previous ?? null) === JSON.stringify(entry.nbt)) continue;
      if (entry.nbt) column.setBlockEntity(at, entry.nbt);
      else column.removeBlockEntity(at);
      if (trackBlockEntities) blockEntities.push(position);
    }
    for (const entry of view.light) {
      const column = columnOf(key(entry.x, entry.z));
      if (!column) continue;
      const index = entry.y - (minY >> 4) + 1;
      column.setLightLayer('skyLight', index, entry.sky);
      column.setLightLayer('blockLight', index, entry.block);
    }
    for (const check of [...loadWaiters]) check();
    more = !!view.more;
    if (!more) { for (const resolve of arrivalWaiters) resolve(); arrivalWaiters.clear(); }
    return { changes, blockEntities };
  }
  function bounds() {
    if (!columns.size) return null;
    const coordinates = [...columns.keys()].map(id => id.split(',').map(Number));
    return { min: new Vec3(Math.min(...coordinates.map(p => p[0])) * 16, minY, Math.min(...coordinates.map(p => p[1])) * 16),
      max: new Vec3((Math.max(...coordinates.map(p => p[0])) + 1) * 16, minY + worldHeight, (Math.max(...coordinates.map(p => p[1])) + 1) * 16) };
  }
  return { getBlock, stateId, sectionStates, update, bounds, arrived, methods };
}
