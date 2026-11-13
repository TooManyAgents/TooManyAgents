import type minecraftData from 'minecraft-data';
type Data = ReturnType<typeof minecraftData>;
export type VersionData = Pick<Data, 'blocksArray' | 'blockCollisionShapes' | 'biomesArray' | 'itemsArray'
  | 'foodsArray' | 'instrumentsArray' | 'materials' | 'enchantmentsArray' | 'entitiesArray'
  | 'effectsArray' | 'attributesArray' | 'particlesArray' | 'language'> & {
  blockLootArray: Data['blockLoot'][string][];
  entityLootArray: Data['entityLoot'][string][];
};
export function selectRegistryData(load: typeof minecraftData): VersionData;
