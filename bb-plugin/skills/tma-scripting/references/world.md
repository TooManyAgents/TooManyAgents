# World, players and stations

- `findBlocks` returns at most `count` (up to 65536) positions and never matches unloaded cells. `blockAt(position, false)` skips block entity data.
- In Survival and Adventure, ground you haven't reached reads as stone to both (your intro says what shows), so a block that reads as stone can be something else once you dig to it. `bot.entities` leaves out what is in that ground, except players, agents and creatures within 16 blocks. `schematic` captures and `diff` count its cells as `unseen`: go there first to include them.
- Block `shapes`, `boundingBox` and `canHarvest(itemType)` are observations, not promises about what an action will do.

## Stations and project blocks

Both are placed blocks (survival needs the item) and belong to whoever placed them: only those of the player who spawned you can be configured or spawned at. A blank project block stays inert until configured, and a blank station cannot spawn. `projectId` is a BB project id, not a world project. A project block can stamp its project onto a station item. Configure stations from anywhere with `bb tma stations set` (`--help` lists the area and behavior settings); a station keeps its project agent inside its area except while following.

World agents like you are never stationed: your own between-turn movement is `bot.setBehavior` and `minecraft_idle` (SKILL.md), and `bb tma agents show --self` shows both.

<!-- api -->
```ts
interface Bot {
  // Character and world
  stations(): ({ id: string; agentId: string; pos: Vec3; dimension: string })[];   // loaded ones within 32 blocks
  projectBlocks(): ProjectBlock[];   // loaded ones within 32 blocks
  configureProjectBlock(pos: Vec3, settings: { projectId?: string }): Promise<ProjectBlock>;   // set a BB project on a project block of the player who spawned you within 32 blocks; resolves once the world shows it
  username: string;   // your character's name
  usingHeldItem: boolean;
  vehicle: Entity | null | undefined;   // null when not riding; undefined when the mount isn't in bot.entities
  experience: Experience;
  foodSaturation: number;   // used up before food falls
  time: Time;
  isRaining: boolean;
  spawnPoint: Vec3 | null;   // the world's spawn point, shared by everyone, not a bed you slept in; null until observed
  registry: Registry;
  blockAtCursor(maxDistance?: number, matcher?: (block: Block) => boolean, entity?: Entity): Block | null;   // first block (or first matching one) along entity's line of sight, default yours; maxDistance default 256; throws if the ray meets an unloaded cell first
  canSeeBlock(block: Block): boolean;   // clear line from your eyes to the block's center
  waitForChunksToLoad(): Promise<void>;   // resolves once every chunk in your working distance has arrived; after you travel far they take a few ticks, and until then blockAt is null there and findBlocks misses some
  settings: { mainHand: 'left' | 'right' };
  setSettings(options: { mainHand: 'left' | 'right' }): void;   // queued
  fireworkRocketDuration: number;   // ticks of firework boost left while gliding
  rainState: number | null;   // 0-1
  thunderState: number | null;   // 0-1
  version: string;   // the game's Minecraft version, e.g. '1.21.1' or '26.3'
  nativeRegistries: Record<string, string[]>;   // names by this world's numeric id, for ids found in item components, e.g. nativeRegistries['minecraft:enchantment'][id]; not the ids in registry
  players: Record<string, { username: string; uuid: string; displayName: ChatMessage; entity: Entity | null }>;   // online players by username; entity is null when not in bot.entities
}

interface Experience {
  level?: number;
  points?: number;   // total, not within the level
  progress?: number;   // 0-1 toward the next level
}

interface Game {
  difficulty?: string;
  hardcore?: boolean;
  minY: number;   // lowest block Y
  height: number;   // blocks from minY to the build limit
}

interface Time {
  timeOfDay: number;   // 0-23999; 0 is sunrise, 6000 noon, 18000 midnight
  isDay: boolean;   // timeOfDay below 13000
  day: number;
  moonPhase: number;   // 0-7, 0 is full moon
  doDaylightCycle: boolean;
  age: number;   // world age in ticks
  bigAge: bigint;   // exact age; convert to a string before returning it
  bigTime: bigint;   // exact daylight clock, all days; convert to a string before returning it
}

interface Registry {
  blocksByName: Record<string, { id: number; name: string; displayName: string; boundingBox: string }>;
  itemsByName: Record<string, { id: number; name: string; displayName: string; stackSize: number }>;
  items: Record<number, { id: number; name: string; displayName: string; stackSize: number }>;
  attributesByName: Record<string, unknown>;
  biomesByName: Record<string, { id: number; name: string }>;
  effects: Record<number, { id: number; name: string }>;   // by the id in entity.effects; named as minecraft-data names them, e.g. 'Speed', where entity.effects say 'speed'
  effectsByName: Record<string, { id: number; name: string }>;   // e.g. effectsByName.FireResistance
  enchantmentsByName: Record<string, { id: number; name: string; maxLevel: number }>;
  entitiesByName: Record<string, { id: number; name: string; type: string }>;
  foodsByName: Record<string, unknown>;
  blockLoot: Record<string, unknown>;
  entityLoot: Record<string, unknown>;
  particles: Record<number, { id: number; name: string }>;
}

interface ProjectBlock {
  pos: Vec3;
  dimension: string;
  projectId: string;   // '' when unconfigured or another player's
  color: string;
}
```
<!-- /api -->
