import type minecraftData from 'minecraft-data';
type Data = ReturnType<typeof minecraftData>;
export type VersionData = Pick<Data, 'blocksArray' | 'blockCollisionShapes' | 'biomesArray' | 'itemsArray'
  | 'foodsArray' | 'instrumentsArray' | 'materials' | 'enchantmentsArray' | 'entitiesArray'
  | 'effectsArray' | 'attributesArray' | 'particlesArray' | 'language'> & {
  // The pinned PC table uses numeric cells and nonempty result stacks.
  recipes: Parameters<typeof import('./recipes.js').createRecipeFactory>[0]['recipes'];
  blockLootArray: Data['blockLoot'][string][];
  entityLootArray: Data['entityLoot'][string][];
};
export function selectRegistryData(load: typeof minecraftData): VersionData;
