# World, players and stations

These add to the core interfaces in SKILL.md.

- `findBlocks` searches loaded chunks within `maxDistance` (at most 64) and returns up to 65536 positions; unloaded cells never match. `useExtraInfo` loads block entity data, or filters with it. `blockAt(position, false)` skips block entity data.
- `blockAtCursor(maxDistance, matcher, entity)` traces a line of sight. Block `shapes`, `boundingBox` and `canHarvest(itemType)` are observations, not promises about what an action will do.
- `bot.registry` maps names to ids and details for blocks, items, entities, biomes, effects, enchantments and foods, plus loot hints. `nativeRegistries` holds world-specific component ids; don't assume they match protocol ids.
- `players` maps names to player records, with `entity` once observed; `owner` is your player's name. `time` has `timeOfDay`, `isDay`, `day`, `moonPhase` and exact bigint `bigAge`/`bigTime` (convert bigints to strings before returning them). `rainState` and `thunderState` are strengths 0-1.

## Stations, project blocks and behavior

Stations and project blocks are placed blocks; survival needs the item. `bot.stations()` and `bot.projectBlocks()` list loaded ones within 32 blocks. `await bot.configureProjectBlock(pos, { projectId })` sets a nearby project block's project (not a world project); a blank one stays inert until configured, and a blank station cannot spawn. A project block can stamp its project onto a station item. Configure stations anywhere with `bb tma stations set`. Stations and project blocks belong to whoever placed them: only your player's can be configured or spawned at.

A station's area is a square of radius 0-49 (width `2r+1`) that reaches `up` and `down` 0-99 blocks from the station's layer, default radius 1, up 2 and down 0. Only stationed project agents are confined to it, except while following. Its behaviors map `working`, `wants_you` and `idle` to a `{ type }` of stand, wander, follow, jump, spin or look (at your player); area and behaviors apply to its occupant at once, the rest to future spawns.

World agents like you are never stationed. Set how your body moves between turns with `bot.setBehavior` (stand, wander, follow) and a script for it to run then with `minecraft_idle` (see Behavior and Idle script in SKILL.md); `bb tma agents show --self` shows both. Your first script or physical action in a turn holds your body until the turn ends; it then resumes from where you are. World-agent `--mode` is `adventure`, `survival`, `creative`, `creative_commands` or `gamemaster`; the last two allow commands, and `gamemaster` also changes the game with packs. Adventure carries nothing and changes nothing by hand: it walks, looks, rides and uses doors, levers, buttons and chests (to look inside).

<!-- api -->
```ts
interface Bot {
  // Body and world
  stations(): ({ id: string; agentId: string; pos: Vec3; dimension: string })[];   // List loaded stations within 32 blocks of the body.
  projectBlocks(): ProjectBlock[];   // List loaded project blocks within 32 blocks of the body.
  configureProjectBlock(pos: Vec3, settings: { projectId?: string }): Promise<ProjectBlock>;   // Set the project on a nearby block and wait for its observed state.
  username: string;   // In-game player name.
  usingHeldItem: boolean;   // Whether the body is currently using its held item.
  vehicle: Entity | null | undefined;   // Mount, null when unmounted, or undefined for an unobserved mount.
  experience: Experience;   // Latest observed experience totals.
  foodSaturation: number;   // Food saturation, used up before hunger falls.
  time: Time;   // Daylight clock and world age in ticks.
  isRaining: boolean;   // Whether rain is active in this world.
  spawnPoint: Vec3 | null;   // null until observed
  registry: Registry;   // Game data for this Minecraft version and world.
  blockAtCursor(maxDistance?: number, matcher?: (block: Block) => boolean, entity?: Entity): Block | null;   // Trace the entity’s line of sight to the nearest matching block.
  canSeeBlock(block: Block): boolean;   // Test whether this block is visible from the body’s eyes.
  waitForChunksToLoad(): Promise<void>;   // Wait for nearby observed columns to finish loading.
  settings: { mainHand: 'left' | 'right' };   // Observed body preferences.
  setSettings(options: { mainHand: 'left' | 'right' }): void;   // Queue a change to the body’s preferred hand.
  fireworkRocketDuration: number;   // Remaining ticks of firework boost while gliding.
  rainState: number | null;   // Rain strength from zero to one, or null if unavailable.
  thunderState: number | null;   // Thunder strength from zero to one, or null if unavailable.
  version: string;   // Minecraft version used by this body.
  nativeRegistries: Record<string, string[]>;   // world-specific component holder IDs
  players: Record<string, { username: string; uuid: string; displayName: ChatMessage; entity: Entity | null }>;   // Player list indexed by username.
}

interface Experience {
  level?: number;   // Current experience level.
  points?: number;   // Total experience points earned.
  progress?: number;   // Fraction of progress to the next level.
}

interface Game {
  difficulty?: string;   // Difficulty when reported by the world.
  hardcore?: boolean;   // Whether the world is hardcore, when reported.
  minY: number;   // Lowest buildable Y coordinate.
  height: number;   // Height in blocks.
}

interface Time {
  timeOfDay: number;   // Daylight clock modulo 24,000 ticks.
  isDay: boolean;   // Whether the daylight clock indicates daytime.
  day: number;   // Day number on the daylight clock.
  moonPhase: number;   // Moon phase from zero to seven.
  doDaylightCycle: boolean;   // Whether daylight time advances.
  age: number;   // World age as a number of ticks.
  bigAge: bigint;   // Exact world age in ticks.
  bigTime: bigint;   // Exact daylight clock in ticks.
}

interface Registry {
  blocksByName: Record<string, { id: number; name: string; displayName: string; boundingBox: string }>;   // Block definitions indexed by registry name.
  itemsByName: Record<string, { id: number; name: string; displayName: string; stackSize: number }>;   // Item definitions indexed by registry name.
  items: Record<number, { id: number; name: string; displayName: string; stackSize: number }>;
  attributesByName: Record<string, unknown>;   // Attribute definitions indexed by name.
  biomesByName: Record<string, { id: number; name: string }>;   // World biome definitions indexed by resource name.
  effects: Record<number, { id: number; name: string }>;   // Status effect definitions indexed by numeric ID.
  effectsByName: Record<string, { id: number; name: string }>;   // Status effect definitions indexed by name.
  enchantmentsByName: Record<string, { id: number; name: string; maxLevel: number }>;   // Enchantment definitions indexed by name.
  entitiesByName: Record<string, { id: number; name: string; type: string }>;   // Entity definitions indexed by registry name.
  foodsByName: Record<string, unknown>;   // Food definitions indexed by item name.
  blockLoot: Record<string, unknown>;   // Loot entries indexed by block name.
  entityLoot: Record<string, unknown>;   // Loot entries indexed by entity name.
  particles: Record<number, { id: number; name: string }>;   // Particle definitions indexed by numeric ID.
}

interface ProjectBlock {
  pos: Vec3;   // Block coordinates in its dimension.
  dimension: string;   // Dimension name.
  projectId: string;   // Assigned project, or an empty string for an unconfigured block.
  color: string;   // Configured display color.
}
```
<!-- /api -->
