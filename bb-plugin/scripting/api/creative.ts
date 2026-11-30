import type { Vec3 } from 'vec3';
import type { Item } from './index.js';

export interface CreativeAPI {
  /** creative mode only */
  creative: {
    /** queued */
    startFlying(): void;
    /** queued; you fall */
    stopFlying(): void;
    /** routes around obstacles for your hitbox, within 128 blocks: a target farther away is refused before you move; failing on the way turns flight off */
    flyTo(position: Vec3): Promise<void>;
    /** inventory window slots 1-45 (hotbar 36-44, offhand 45); null empties it */
    setInventorySlot(slot: number, item: Item | null, waitTimeout?: number): Promise<void>;
    /** on failure, error.completedSlots says how many were cleared */
    clearInventory(): Promise<void>;
  };
  /** run a command, with or without the leading /; returns what it printed and its result values */
  command(text: string): Promise<{ feedback: string[]; results: { success: boolean; result: number }[] }>;
  /** queued; edits a command block in reach. mode 0 chain, 1 repeating, 2 impulse (default) */
  setCommandBlock(position: Vec3, command: string, options?: { mode?: 0 | 1 | 2; trackOutput?: boolean; conditional?: boolean; alwaysActive?: boolean }): void;
}
