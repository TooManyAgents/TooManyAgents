---
name: tma-scripting
description: "Write minecraft_run scripts that drive your Minecraft NPC body: find blocks and entities, move with native navigation, mine, place, craft, use containers and workstations, fight, chat, and inspect the results. Use this whenever you act in or inspect the Minecraft world through code, including quick one-off checks, and whenever you are tempted to use Mineflayer APIs such as pathfinder."
---

Use `minecraft_run` with an async JavaScript function body. `bot` is already initialized; return JSON and use `console.log` for brief diagnostics. Globals are `bot`, `Vec3`, `Item`, `ChatMessage` and `MessageBuilder`. There are no imports, filesystem or network.

This is a deliberate Mineflayer subset for a singleplayer NPC, not a player connection. Your body is a Minecraft mob with its own navigation, so **Pathfinder is not implemented**: use `await bot.moveTo(position)`, `bot.approach(block)` and `bot.stopMoving()` instead of `bot.pathfinder` and goals. Of Mineflayer's plugins, `bot.collectBlock.collect` and `bot.tool.equipForBlock` are built in; `loadPlugin`, pvp and autoEat are unavailable, and so are `bot.health`/`bot.food` (use `bot.entity.health`). Reading a member outside the subset throws with a hint. The types below are the API; prefer them to Mineflayer memory.

Work in short scripts: observe, act, then return what you need to decide the next step. Nothing is retried for you and a failure leaves completed work in place, so a few steps per call keeps outcomes easy to read and recover from. Observed objects update during awaits; copy values such as `position.clone()` for a before-state.

```js
const logs = bot.findBlocks({ matching: 'oak_log', maxDistance: 32, count: 8 }).map(p => bot.blockAt(p));
if (!logs.length) return 'no logs nearby';
// Equips the best tool, walks into reach, digs and picks up the drops, nearest block first.
const { collected, missed } = await bot.collectBlock.collect(logs);
return { collected, missed, logs: bot.inventory.count(i => i.name.endsWith('_log')) };
```

The body picks up dropped items within about a block, as a player does. `bot.collect({ matching: 'oak_log', maxDistance: 16, count: 8 })` walks onto nearby drops, nearest first, until it has `count` matching items. `bot.approach(block)` walks to the nearest spot with the block within reach and a face in view; use it before digging, placing against or opening a block. These calls report targets they couldn't get in `missed` with a reason and carry on with the rest.

When the world must advance, wait with a bound. An unbounded loop just runs into the script deadline and tells you nothing:

```js
for (let ticks = 0; ticks < 100 && !bot.entity.onGround; ticks += 5) await bot.waitForTicks(5);
```

Stopping a move rejects it with `MovementStopped`; attach a handler first:

```js
const moving = bot.moveTo(bot.entity.position.offset(12, 0, 0))
  .catch(error => { if (error.code !== 'MovementStopped') throw error; });
await bot.waitForTicks(5);
await bot.stopMoving();
await moving;
```

`moveTo` never digs or builds. To climb out of a pit or up to a high block, pillar as a player does: `await bot.pillarUp(4)` steps to the middle of the cell, then jumps and places a block under its feet each time. It places only `{ matching }` blocks if given; otherwise the held block, then dirt, cobblestone or similar filler. It throws `Blocked` if something is overhead.

Item and block names work wherever an id does: `findBlocks`, `equip`, `toss`, `deposit`, `withdraw`, recipes, and `bot.inventory.count('cobblestone')` (which also takes a function of Item). Reach for these everyday calls first; `placeBlock`, `openContainer` and Recipe objects are there when you need finer control:

```js
await bot.placeAt(new Vec3(10, 64, 3), 'cobblestone');   // holds it, walks to where a neighbouring face is in view, places
await bot.store(chestBlock, 'cobblestone');              // walk to the chest, deposit all matching, close; returns what moved
await bot.take(chestBlock, 'bread', 4);
await bot.give(player, 'oak_log', 16);                   // walk up to the player and toss the items to them
await bot.craft('stick', 2);                             // runs the recipe twice (8 sticks); uses and walks to the nearest table if needed
return bot.slice('x');                                   // a text cross-section through your body; also 'y', 'z' or { x: -41 }
```

## Rules the types cannot express

- **Movement** prepares terrain independently of the player's location, targets within 64 blocks, at most 60 s of game time. Arrival means within 0.9 blocks of the requested cell. It does not dig, build or teleport; choose a standable destination. When `moveTo` or `approach` can't walk there, the `unreachable` error names the closest walkable cell and what to do instead. Active world agents keep a configurable area simulated around themselves. Resource limits can reject a request; nothing is retried automatically. Dismount, wake and end flight/gliding first. Different species navigate differently. Starting during another native action can reject with `action_already_running_cancel_or_wait`.
- **Reach**: dig/placeBlock/activate/open need reach and do not walk; `bot.approach(block)` first (`placeAt`, `store`, `take` and `collectBlock` walk for you). Without a direction, activate/open use whichever face of the block the body can see.
- **Queued calls** (`attack`, `activateItem`, `deactivateItem`, `mount`, `dismount`, `updateSign`, `chat`, `whisper`) return immediately; `await bot.waitForTicks(1)` before inspecting. Misuse of these emits an `error` event instead of throwing.
- **Block reads** cover the chunks within the agent's render distance (a player setting, 16-96 blocks). `null` from `blockAt` means unknown, not air. `waitForChunksToLoad` waits for delivery and never forces loading.
- **Items**: use `null` metadata for modern items. Type-only filters can match several component variants. `toss` drops items deliberately. Recipes are pinned planning data; the native menu decides.
- **Limits**: deadline 120 s by default, 300 s max. Code may run at most 1 s without awaiting, or it stops with `CpuLimit`; memory and output are bounded. Your script holds the body until it ends.
- **Permissions** are native: survival follows normal rules, creative allows creative edits/flight, only Creative + commands allows commands. A denial such as `creative_mode_required` ends the script and can bypass try/catch.
- **Failures** reject with `error.code` and details; completed work remains. Inventory failures can leave items on the cursor or partial crafts/trades, so inspect `currentWindow` and slots. A lost native reply is an unknown outcome: execution stops. Inspect the world before acting again, because blindly replaying could repeat a mutation that already happened. Errors report the failing line of your script.

## Stations and behavior

These APIs are for world agents in the singleplayer integrated server. World
agents have physical access from their project and are never stationed or confined.
Place station and project blocks with ordinary block placement; survival needs the
item, while creative can use creative items.

- `bot.stations()` and `bot.projectBlocks()` return synchronous arrays of loaded
  blocks whose centers are within 32 blocks of your body in its dimension. Rows
  include `pos` (a `Vec3`) and `dimension`. Stations include their settings, `id` and `agentId`
  (empty when free); project blocks include `projectId` and `color`.
- `await bot.configureProjectBlock(pos, { projectId })` updates a nearby project
  block. It requires a loaded block within 32 blocks and returns its updated row.
  It doesn't accept a world project. Blank blocks stay inert until configured.
- Configure stations anywhere with `bb tma stations set`; see its `--help`.

Station `behaviors` map `working`, `wants_you`, `idle` to `{ type: ... }`, with
stand, wander, follow, jump, spin or look (at the player). Area and behaviors
apply to an occupant immediately; instructions, execution pins and body affect
future spawns. Blank execution pins inherit BB project defaults. Station
instructions precede the first task.

Set your own behavior with `bb tma agents set --self --behavior stand` (also
`wander` or `follow`); `bb tma agents show --self` shows it. The first script or
physical action holds that behavior, through approvals and other waits, until the
turn finishes or is stopped; it then resumes from where you are. Turns without
physical work do not pause it.

## Core API

```ts
declare const bot: Bot;

type ItemMatch = string | number | (string | number)[] | ((item: Item) => boolean);   // item names or ids
interface Gathered { collected: { name: string; count: number }[]; missed: { name: string; count?: number; position: Vec3; reason: string }[] }

interface Bot {
  // Body and world
  entity: Entity;                    // your NPC body
  username: string;
  entities: Record<number, Entity>;  // observed entities by id
  heldItem: Item | null;
  inventory: Window;
  currentWindow: Window | null;
  usingHeldItem: boolean;
  vehicle: Entity | null;
  experience: Experience;
  game: Game;
  time: Time;
  isRaining: boolean;
  spawnPoint: Vec3 | null;          // null until observed
  registry: Registry;

  // Observation
  blockAt(position: Vec3): Block | null;
  findBlocks(options: {
    matching: string | number | (string | number)[] | ((block: Block) => boolean);   // block names or ids
    maxDistance?: number;            // default 16, at most 64
    count?: number;                  // default 1
    point?: Vec3;                    // default: your position
  }): Vec3[];                        // positions, nearest first
  blockAtCursor(maxDistance?: number, matcher?: (block: Block) => boolean, entity?: Entity): Block | null;
  canSeeBlock(block: Block): boolean;
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;
  waitForChunksToLoad(): Promise<void>;
  waitForTicks(ticks: number): Promise<void>;

  // Movement (native navigation; rejects with MovementFailed | MovementStopped | MovementAlreadyRunning)
  moveTo(position: Vec3): Promise<void>;
  approach(block: Block | Vec3, faceVector?: Vec3): Promise<void>;   // walk until the block (that face, kept clear of the body) is within reach and in view
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;   // jump and place underfoot; resolves with the new position
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;   // text cross-section, radius default 8
  collectBlock: { collect(target: Block | Entity | (Block | Entity)[]): Promise<Gathered> };   // tool, approach, dig, collect
  tool: { equipForBlock(block: Block, options?: { requireHarvest?: boolean }): Promise<void> };   // fastest tool that still drops it
  stopMoving(): Promise<void>;       // stops script movement and controls; keeps creative flight
  lookAt(point: Vec3, force?: boolean): Promise<void>;
  mount(entity: Entity): void;
  dismount(): void;

  // Blocks
  canDigBlock(block: Block): boolean;
  dig(block: Block, forceLook?: boolean): Promise<void>;   // mines a face the body can see
  placeAt(position: Vec3, block?: ItemMatch): Promise<Block>;   // fill the cell, default the held block; walks into place
  placeBlock(referenceBlock: Block, faceVector: Vec3): Promise<void>;   // places the held block against a face
  placeEntity(referenceBlock: Block, faceVector: Vec3): Promise<Entity>; // boats, spawn eggs, armor stands
  activateBlock(block: Block): Promise<void>;

  // Entities and items in hand
  attack(entity: Entity): void;
  activateEntity(entity: Entity): Promise<void>;
  activateItem(offhand?: boolean): void;
  deactivateItem(): void;
  consume(): Promise<void>;
  fish(): Promise<void>;
  sleep(bed: Block): Promise<void>;
  wake(): Promise<void>;
  updateSign(block: Block, text: string, back?: boolean): void; // open the sign editor first; ≤4 lines of 45 chars

  // Inventory
  equip(item: Item | number | string, destination: EquipDestination): Promise<void>;
  unequip(destination: EquipDestination): Promise<void>;
  toss(itemType: number | string, metadata: number | null, count?: number): Promise<void>; // count default 1
  give(player: Entity | string, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // default all matching

  // Containers and workstations (close windows when done)
  openContainer(target: Block | Entity): Promise<Window>;
  store(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // default all matching
  take(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;
  openFurnace(block: Block): Promise<Furnace>;
  openEnchantmentTable(block: Block): Promise<EnchantmentTable>;
  openAnvil(block: Block): Promise<Anvil>;
  openVillager(entity: Entity): Promise<Villager>;

  // Crafting
  craft(item: string | Recipe, count?: number, craftingTable?: Block | Vec3): Promise<void>; // runs the recipe count times (≤ 256); throws MissingIngredients naming what's short
  recipesFor(item: number | string, metadata: number | null, minResultCount: number | null, craftingTable: Block | null): Recipe[]; // affordable now
  recipesAll(item: number | string, metadata: number | null, craftingTable: Block | null): Recipe[];

  // Chat (split at newlines and 256 chars; a leading '/' is a command)
  chat(text: string): void;
  whisper(username: string, text: string): void;
  awaitMessage(...patterns: (string | RegExp | number)[]): Promise<string>; // trailing number = timeout ms, default 20000
  on(event: 'message', listener: (message: ChatMessage, position: 'chat' | 'system' | 'game_info', sender: string | null, verified: boolean) => void): Bot;
  off(event: string, listener: Function): Bot;
  writeBook(slot: number, pages: string[]): Promise<void>;
  signBook(slot: number, pages: string[], author: string, title: string): Promise<void>; // author ignored; your body signs

  // Tell the developers about a bug in this API; see "Reporting API bugs"
  reportBug(report: {
    attempted: string;          // what you did: the call and its arguments
    result: string;             // what happened, including error.code and details
    reason: string;             // why it's the API's fault: the type, doc line or Mineflayer behaviour you relied on
    workaround: string | null;  // what you did instead, or null if you're blocked
    repro?: string;             // the smallest script that shows it
  }): Promise<{ id: string }>;  // rejects with BugReportsOff, BugReportLimit or BugReportFailed
}

interface Experience { level: number }
interface Game { dimension: string; gameMode: 'survival' | 'creative'; difficulty: string }
interface Time { timeOfDay: number; isDay: boolean }
interface Registry {
  blocksByName: Record<string, { id: number; name: string; displayName: string }>;
  itemsByName: Record<string, { id: number; name: string; displayName: string; stackSize: number }>;
}

type EquipDestination = 'hand' | 'off-hand' | 'head' | 'torso' | 'legs' | 'feet';

interface Entity {
  id: number;
  uuid: string;
  name: string;                      // registry name, e.g. 'cow'
  displayName: string;
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'orb' | 'other';
  username?: string;                 // players
  position: Vec3;
  health?: number;
  onGround: boolean;
  isValid: boolean;                  // still observed
  alive?: boolean;
  crouching?: boolean;
  isSleeping?: boolean;
  isInWater?: boolean;
  isInLava?: boolean;
  elytraFlying?: boolean;
  airSupply?: number;
  maxAirSupply?: number;
  equipment: (Item | null)[];        // [mainHand, offHand, feet, legs, chest, head]
  effects: Record<number, { id: number; amplifier: number; duration: number }>;
  agent?: { id: string };            // another too-many-agents NPC
  getCustomName(): ChatMessage | null;
  getDroppedItem(): Item | null;     // for dropped item entities
}

interface Block {
  name: string;                      // e.g. 'oak_log'
  displayName: string;
  type: number;
  position: Vec3;
  diggable: boolean;
  biome: { name: string };
  blockEntity?: unknown;
  getProperties(): Record<string, string | number | boolean>;
}

interface Item {
  name: string;
  displayName: string;
  type: number;
  count: number;
  stackSize: number;
  slot: number;
  customName: unknown;               // text component or null
  customLore: unknown;               // text components or null
  enchants: unknown;                 // native enchantment component data
  durabilityUsed: number;
  maxDurability: number;
}

interface Window {
  items(): Item[];                   // your inventory part
  containerItems(): Item[];          // the container part
  count(item: number | string | ((item: Item) => boolean)): number;   // in your inventory part
  withdraw(itemType: number | string, metadata: number | null, count?: number): Promise<void>; // count default 1
  deposit(itemType: number | string, metadata: number | null, count?: number): Promise<void>;
  close(): Promise<void>;
}

interface Furnace extends Window {
  inputItem(): Item | null; fuelItem(): Item | null; outputItem(): Item | null;
  fuel: number; progress: number;    // fractions 0..1
  putInput(itemType: number, metadata: number | null, count: number): Promise<void>;
  putFuel(itemType: number, metadata: number | null, count: number): Promise<void>;
  takeInput(): Promise<Item>; takeFuel(): Promise<Item>; takeOutput(): Promise<Item>;
}

interface EnchantmentTable extends Window {
  enchantments: { level: number; expected: { enchant: number; level: number } }[]; // 3 offers
  targetItem(): Item | null;
  putTargetItem(item: Item): Promise<void>;
  putLapis(item: Item): Promise<void>;
  enchant(choice: 0 | 1 | 2): Promise<Item>;
  takeTargetItem(): Promise<Item>;
}

interface Anvil extends Window {
  rename(item: Item, name: string): Promise<void>;                 // name ≤ 35 chars
  combine(first: Item, second: Item, name?: string): Promise<void>;
}

interface Villager extends Window {
  trades: Trade[];
  trade(index: number, times?: number): Promise<void>;             // times ≤ 256; omitted = all remaining
}

interface Trade { costA: Item; inputItem2: Item | null; outputItem: Item; tradeDisabled: boolean }

interface RecipeItem { id: number; name: string | null; count: number }   // name is null for an empty cell
interface Recipe {
  result: RecipeItem;
  inShape: RecipeItem[][] | null;
  ingredients: RecipeItem[] | null;
  delta: RecipeItem[];               // net inventory change of one craft: ingredients negative, result positive
  requiresTable: boolean;
}

interface ChatMessage { toString(): string }
// Vec3 is the standard vec3 library: x, y, z, offset, plus, minus, distanceTo, floored, equals, clone.
```

## Reporting API bugs

When this API has a bug or a rough edge, find a workaround first, then report it with `bot.reportBug` in a script of its own, then keep working on your task. Report only after you understand what happened: the API contradicts its types or these docs, fails internally, or lacks something you needed. Your own script mistakes and ordinary world outcomes, such as an unreachable target, a missing item or a permission denial, are not bugs. The player can turn reports off, and each conversation can send a few; either way, don't stop to retry.

## More

The core API covers most tasks. Open a reference only when a task needs something it lacks:

- [advanced.d.ts](references/advanced.d.ts): types for everything else available. Check it before concluding something is impossible.
- [actions.md](references/actions.md): when you need direct movement controls, precise placement (hit point, offhand, slab half), vehicles, creative flight/items or commands.
- [inventory.md](references/inventory.md): when you need exact slots, a specific component variant, merchant details, or recovery after a failed inventory operation.
- [observations.md](references/observations.md): when you need events (sounds, particles, block updates, entity hurt), chat patterns, registries or scoreboards.

## Bodies and stations

Station radius is 0–49 (square width `2r+1`), height 1–99 upwards from the block;
defaults are radius 1 and height 3. Only stationed project agents are confined,
except while following. **B** toggles view-only station-area outlines.

World agents use `--behavior stand|wander|follow`. Wander stays near
where it began. `bb tma agents set --self --behavior` changes it; the first script or physical
action pauses it until the turn ends, and it resumes from where the body is. Project agents use per-status `behaviors`
(`working`, `wants_you`, `idle`), each with a `type` of stand, wander, follow, jump,
spin or look (at the player). A station supplies these for its occupant. Omitted at
spawn, behaviors and mode come from the parent, then Mod settings.

World-agent `--mode` accepts `survival`, `creative`, or `creative_commands`
(Creative + commands). Only `creative_commands` allows Minecraft commands; both
Creative modes allow Creative physical actions. A child cannot gain physical
abilities its caller lacks.

Project colors are Minecraft dye names (such as `light_blue`), configured in
Minecraft’s project settings and persisted in BB, shared across worlds. Agents have no individual color setting.


Agents in **This world** get physical tools; other project agents get screens only.
World agents can spawn into their world project or a non-world project. Project
agents spawn only into their own project; children derive access from their project.
Stations and project blocks are placed blocks. Configure stations with `bb tma stations set`
and nearby project blocks with `bot.configureProjectBlock`.
A project block can stamp its project onto a station item without changing its
other settings. Neither block accepts a world project; a blank station cannot spawn.
