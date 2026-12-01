import type minecraftData from 'minecraft-data';
type Data = ReturnType<typeof minecraftData>;
/** The game's static tables in minecraft-data's shapes, as ScriptGameData builds them and scripts.ts flattens the loot. */
export type VersionData = Pick<Data, 'blocksArray' | 'blockCollisionShapes' | 'biomesArray' | 'itemsArray'
  | 'foodsArray' | 'instrumentsArray' | 'materials' | 'enchantmentsArray' | 'entitiesArray'
  | 'effectsArray' | 'attributesArray' | 'particlesArray' | 'language'> & {
  blockLootArray: Data['blockLoot'][string][];
  entityLootArray: Data['entityLoot'][string][];
};
