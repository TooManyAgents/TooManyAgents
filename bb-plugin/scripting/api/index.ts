import type { Vec3 } from 'vec3';
import type { Item } from './inventory.js';
import type { ChatMessage, MessageBuilder } from './chat.js';
import type { BodyAPI } from './body.js';
import type { MovementAPI } from './movement.js';
import type { BlocksAPI } from './blocks.js';
import type { InventoryAPI } from './inventory.js';
import type { WorkstationsAPI } from './workstations.js';
import type { CraftingAPI } from './crafting.js';
import type { EntitiesAPI } from './entities.js';
import type { ChatAPI } from './chat.js';
import type { CreativeAPI } from './creative.js';
import type { BuildingAPI } from './building.js';
import type { PacksAPI } from './packs.js';
import type { ResourcePacksAPI } from './resourcepacks.js';
import type { Files } from './files.js';

export type * from './body.js';
export type * from './movement.js';
export type * from './blocks.js';
export type * from './inventory.js';
export type * from './workstations.js';
export type * from './crafting.js';
export type * from './entities.js';
export type * from './chat.js';
export type * from './creative.js';
export type * from './building.js';
export type * from './packs.js';
export type * from './resourcepacks.js';
export type * from './files.js';

/** The observed body and the operations a script can perform with it. */
export interface Bot extends BodyAPI, MovementAPI, BlocksAPI, InventoryAPI, WorkstationsAPI, CraftingAPI, EntitiesAPI, ChatAPI, CreativeAPI, BuildingAPI, PacksAPI, ResourcePacksAPI {}

/** Objects available by name inside a running script. */
export interface ScriptGlobals {
  /** Body controlled by this script. */
  bot: Bot;
  /** Construct a vector in block coordinates. */
  Vec3: typeof Vec3;
  /** Build a local stack, for example to set a creative slot. */
  Item: new (type: number | string, count: number) => Item;   // an item id or name
  /** Read a native chat component or formatted string. */
  ChatMessage: new (message: unknown) => ChatMessage;
  /** Build components from color-coded strings. */
  MessageBuilder: {
    /** Start an empty message component. */
    new (): MessageBuilder;
    /** Parse formatting codes, returning null for empty input. */
    fromString(text: string, options?: { colorSeparator?: string }): MessageBuilder | null;
  };
  /** Files in the agent's working folder. */
  fs: Files;
}
