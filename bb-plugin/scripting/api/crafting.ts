import type { Vec3 } from 'vec3';
import type { Block } from './index.js';

export interface CraftingAPI {
  /** runs the recipe count times (≤ 256); throws MissingIngredients naming what's short */
  craft(item: string | Recipe, count?: number, craftingTable?: Block | Vec3 | null): Promise<void>;
  /** affordable now */
  recipesFor(item: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Block | boolean | null): Recipe[];
  /** List matching recipes regardless of available ingredients. */
  recipesAll(item: number | string, metadata: number | null, craftingTable: Block | boolean | null): Recipe[];
}

export interface Recipe {
  /** Stack produced by the recipe. */
  result: RecipeItem;
  /** Input grid of a shaped recipe. */
  inShape: RecipeItem[][] | null;
  /** Inputs of a shapeless recipe. */
  ingredients: RecipeItem[] | null;
  /** net inventory change of one craft: ingredients negative, result positive */
  delta: RecipeItem[];
  /** Whether crafting requires a table. */
  requiresTable: boolean;
  /** Items returned to the crafting grid after one craft. */
  outShape: RecipeItem[][] | null;
}

export interface RecipeItem {
  /** Numeric identifier. */
  id: number;
  /** Registry name, or null for an empty cell. */
  name: string | null;
  /** Number of items or occurrences. */
  count: number;
  /** Variant, or null for any variant. */
  metadata: number | null;
}
