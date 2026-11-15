import type { Vec3 } from 'vec3';
import type { Block } from './index.js';

export interface CraftingAPI {
  /** count is how many times the recipe runs (≤ 256), not how many items: craft('oak_planks', 2) turns 2 logs into 8 planks; throws MissingIngredients naming what's short. A recipe that needs a table walks to one within 10 blocks if it can reach it; otherwise it puts down a table of yours beside you, crafting it from 4 planks if need be, and leaves it there @core */
  craft(item: string | Recipe, count?: number, craftingTable?: Block | Vec3 | null): Promise<void>;
  /** recipes your inventory can make minResultCount (default 1) of now; recipes needing a table only when craftingTable is truthy */
  recipesFor(item: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Block | boolean | null): Recipe[];
  /** as recipesFor, ignoring what you have */
  recipesAll(item: number | string, metadata: number | null, craftingTable: Block | boolean | null): Recipe[];
}

export interface Recipe {
  result: RecipeItem;
  /** shaped recipes only */
  inShape: RecipeItem[][] | null;
  /** shapeless recipes only */
  ingredients: RecipeItem[] | null;
  /** net inventory change of one craft: ingredients negative, result positive */
  delta: RecipeItem[];
  /** needs the 3x3 grid of a crafting table */
  requiresTable: boolean;
  /** always null: the server doesn't say what stays in the grid (cake's buckets), and delta leaves it out */
  outShape: RecipeItem[][] | null;
}

export interface RecipeItem {
  id: number;
  /** null for an empty cell */
  name: string | null;
  count: number;
  /** null for any variant */
  metadata: number | null;
}
