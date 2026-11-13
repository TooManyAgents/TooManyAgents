import type { Bot, Recipe as RecipeAPI, RecipeItem as RecipeItemAPI } from './api/index.js';

type EnumItem = number | null | { id: number; metadata?: number | null; count?: number };
type RawRecipe = { result: Exclude<EnumItem, null>; inShape?: EnumItem[][]; outShape?: EnumItem[][]; ingredients?: EnumItem[] };
type RecipeRegistry = { itemsByName: Record<string, { id: number }>; items?: Record<number, { name: string; variations?: { metadata: number }[] }> };

/** A crafting recipe as the server lists it: full item ids; each cell or ingredient lists the items it accepts. Rows top first, null for an empty cell. */
export type ServerRecipe = { id: string; result: { item: string; count: number } } & (
  { shape: (string[] | null)[][]; ingredients?: undefined } | { ingredients: string[][]; shape?: undefined });

// Every combination up to this many, which covers vanilla's most (a barrel's 11 planks by 11 slabs). A pack's recipe with
// more pairs its choices up instead, as minecraft-data does: oak planks with oak slabs, birch with birch.
const MAX_VARIANTS = 128;

// The server's crafting recipes in minecraft-data's form, which the factory below was written for: by result item id,
// one recipe per variant, where cells that accept the same items take the same one (all oak or all birch planks).
// An item this registry doesn't know is left out of a cell's choices; a recipe left with nothing to put in a cell is skipped.
function recipeTable(list: ServerRecipe[], itemsByName: RecipeRegistry['itemsByName']) {
  const table: Record<number, RawRecipe[]> = {};
  const id = (name: string) => itemsByName[name.replace(/^minecraft:/, '')]?.id;
  for (const recipe of list) {
    const result = id(recipe.result.item);
    if (result === undefined) continue;
    const cells = recipe.shape ? recipe.shape.flat() : recipe.ingredients;
    const choices = new Map<string, number[]>();
    for (const cell of cells) {
      if (!cell) continue;
      const key = JSON.stringify(cell);
      if (!choices.has(key)) choices.set(key, cell.map(id).filter((item): item is number => item !== undefined));
    }
    if ([...choices.values()].some(items => !items.length)) continue;
    const groups = [...choices];
    let variants: Map<string, number>[];
    if (groups.reduce((product, [, items]) => product * items.length, 1) <= MAX_VARIANTS) {
      variants = [new Map()];
      for (const [key, items] of groups) variants = variants.flatMap(picked => items.map(item => new Map(picked).set(key, item)));
    } else {
      const longest = Math.max(...groups.map(([, items]) => items.length));
      variants = Array.from({ length: longest }, (_, i) => new Map(groups.map(([key, items]) => [key, items[i % items.length]])));
    }
    for (const picked of variants) {
      const pick = (cell: string[] | null) => cell ? picked.get(JSON.stringify(cell))! : null;
      (table[result] ??= []).push({ result: { id: result, count: recipe.result.count },
        ...(recipe.shape ? { inShape: recipe.shape.map(row => row.map(pick)) } : { ingredients: recipe.ingredients.map(pick) }) });
    }
  }
  return table;
}

// The game's own recipes, from the server: what this world's packs add, change or remove is in them.
// No runtime imports, native actions, inventory mutation or recipe-book lookup.
//
// Explicit corrections to upstream source defects:
// - Factories retain their own registry instead of overwriting module globals.
// - find checks result.metadata rather than the misspelled `meta` presence test;
//   numeric result enums remain metadata wildcards instead of throwing.
// - Deltas use the supplied outShape, not a second copy of inShape.
//
// Other upstream quirks remain: arrays passed to RecipeItem.fromEnum are treated
// as objects (the upstream `typeof === 'array'` branch is unreachable); falsy
// enum counts become 1; shape/ingredient consumption is one item per cell;
// zero deltas remain. Queries check net deltas, not ordered ingredient use, so
// synthetic recipes with returned ingredients may still need an initial seed.
// The server sends no remainders (outShape), even for cake's buckets.
export function createRecipeFactory(registry: RecipeRegistry, server: ServerRecipe[]) {
  // Converted lazily, each result item's recipes on the first query for it: a script that never crafts does no recipe work.
  let list = server, byResult: Map<string, ServerRecipe[]> | undefined;
  const recipes: Record<number, RawRecipe[]> = {};
  const recipesOf = (result: number) => {
    if (!(result in recipes)) {
      if (!byResult) {
        byResult = new Map();
        for (const recipe of list) {
          const name = recipe.result.item.replace(/^minecraft:/, '');
          const group = byResult.get(name);
          if (group) group.push(recipe); else byResult.set(name, [recipe]);
        }
      }
      const name = items[result]?.name;
      recipes[result] = recipeTable(name ? byResult.get(name) ?? [] : [], registry.itemsByName)[result] ?? [];
    }
    return recipes[result];
  };
  const items = registry.items || {};

  class RecipeItem implements RecipeItemAPI {
    name: string | null;
    constructor(public id: number, public metadata: number | null, public count: number) {
      this.name = items[id]?.name ?? null;
    }
    static fromEnum(value: EnumItem): RecipeItem {
      if (value === null) return new RecipeItem(-1, null, 1);
      if (typeof value === 'number') return new RecipeItem(value, null, 1);
      return new RecipeItem(value.id, value.metadata == null ? null : value.metadata, value.count || 1);
    }
    static clone(item: RecipeItemAPI): RecipeItem {
      return new RecipeItem(item.id, item.metadata, item.count);
    }
  }

  class Recipe implements RecipeAPI {
    result: RecipeItem;
    inShape: RecipeItem[][] | null;
    outShape: RecipeItem[][] | null;
    ingredients: RecipeItem[] | null;
    delta: RecipeItem[];
    requiresTable: boolean;
    constructor(recipe: RawRecipe) {
      this.result = RecipeItem.fromEnum(recipe.result);
      this.inShape = recipe.inShape ? reformatShape(recipe.inShape) : null;
      this.outShape = recipe.outShape ? reformatShape(recipe.outShape) : null;
      this.ingredients = recipe.ingredients ? reformatIngredients(recipe.ingredients) : null;
      this.delta = computeDelta(this);
      this.requiresTable = computeRequiresTable(this);
    }
    static find(itemType: number | string, metadata: number | null): Recipe[] {
      const results: Recipe[] = [];
      recipesOf(Number(itemType)).forEach(recipe => {
        const result = recipe.result;
        if (metadata == null || typeof result === 'number' || result.metadata == null || result.metadata === metadata) {
          results.push(new Recipe(recipe));
        }
      });
      return results;
    }
  }

  function computeRequiresTable(recipe: RecipeAPI) {
    let spaceLeft = 4;
    if (recipe.inShape) {
      if (recipe.inShape.length > 2) return true;
      for (const row of recipe.inShape) {
        if (row.length > 2) return true;
        for (const item of row) if (item) spaceLeft -= 1;
      }
    }
    if (recipe.ingredients) spaceLeft -= recipe.ingredients.length;
    return spaceLeft < 0;
  }

  function computeDelta(recipe: RecipeAPI) {
    const delta: RecipeItem[] = [];
    if (recipe.inShape) applyShape(recipe.inShape, -1);
    if (recipe.outShape) applyShape(recipe.outShape, 1);
    if (recipe.ingredients) {
      for (const item of recipe.ingredients) add(RecipeItem.clone(item));
    }
    add(RecipeItem.clone(recipe.result));
    return delta;

    function add(item: RecipeItem) {
      for (const d of delta) {
        if (d.id === item.id && d.metadata === item.metadata) {
          d.count += item.count;
          return;
        }
      }
      delta.push(item);
    }

    function applyShape(shape: RecipeItemAPI[][], direction: number) {
      for (const row of shape) {
        for (const source of row) {
          if (source.id !== -1) {
            const item = RecipeItem.clone(source);
            item.count = direction;
            add(item);
          }
        }
      }
    }
  }

  function normalizeMetadata(item: RecipeItem) {
    if (item.metadata == null || item.id === -1) return item;
    if (item.metadata >= 32767) {
      item.metadata = null;
      return item;
    }
    const itemData = items[item.id];
    if (itemData && itemData.variations) {
      const validMetadata = itemData.variations.map(v => v.metadata);
      if (validMetadata.indexOf(item.metadata) === -1) item.metadata = null;
    }
    return item;
  }

  function reformatShape(shape: EnumItem[][]) {
    const out = new Array(shape.length);
    for (let y = 0; y < shape.length; ++y) {
      const row = shape[y];
      const outRow = out[y] = new Array(row.length);
      for (let x = 0; x < outRow.length; ++x) outRow[x] = normalizeMetadata(RecipeItem.fromEnum(row[x]));
    }
    return out;
  }

  function reformatIngredients(ingredients: EnumItem[]) {
    const out = new Array(ingredients.length);
    for (let i = 0; i < out.length; ++i) {
      const item = normalizeMetadata(RecipeItem.fromEnum(ingredients[i]));
      item.count = -1;
      out[i] = item;
    }
    return out;
  }

  // After a pack changed the game's recipes.
  const setRecipes = (next: ServerRecipe[]) => {
    list = next;
    byResult = undefined;
    for (const result of Object.keys(recipes)) delete recipes[Number(result)];
  };
  return { Recipe, RecipeItem, setRecipes };
}

// Install once with createRecipeFactory(registry). Each call reads the current
// bot.inventory.count(id, metadata); hydrated Window supplies slot/metadata rules.
// craftingTable retains upstream truthiness semantics, without a native lookup.
export function installRecipeQueries(bot: Bot, { Recipe }: ReturnType<typeof createRecipeFactory>) {
  // Item names work as well as ids.
  function itemType(value: number | string) {
    if (typeof value !== 'string' || /^\d+$/.test(value)) return value;
    const item = bot.registry.itemsByName[value.replace(/^minecraft:/, '')];
    if (!item) throw Object.assign(new Error(`Unknown item name: ${value}`), { name: 'ActionError', code: 'InvalidItem' });
    return item.id;
  }

  function recipesFor(type: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Parameters<Bot['recipesFor']>[3]) {
    minResultCount = minResultCount ?? 1;
    const results: RecipeAPI[] = [];
    Recipe.find(itemType(type), metadata).forEach(recipe => {
      if (requirementsMetForRecipe(recipe, minResultCount, craftingTable)) results.push(recipe);
    });
    return results;
  }

  function recipesAll(type: number | string, metadata: number | null, craftingTable: Parameters<Bot['recipesAll']>[2]) {
    const results: RecipeAPI[] = [];
    Recipe.find(itemType(type), metadata).forEach(recipe => {
      if (!recipe.requiresTable || craftingTable) results.push(recipe);
    });
    return results;
  }

  function requirementsMetForRecipe(recipe: RecipeAPI, minResultCount: number, craftingTable: Parameters<Bot['recipesFor']>[3]) {
    if (recipe.requiresTable && !craftingTable) return false;
    const craftCount = Math.ceil(minResultCount / recipe.result.count);
    for (const d of recipe.delta) {
      if (bot.inventory.count(d.id, d.metadata) + d.count * craftCount < 0) return false;
    }
    return true;
  }

  const methods = { recipesFor, recipesAll } satisfies Pick<Bot, 'recipesFor' | 'recipesAll'>;
  Object.assign(bot, methods);
  return methods;
}
