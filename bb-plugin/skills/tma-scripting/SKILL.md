---
name: tma-scripting
description: "Write minecraft_run scripts that drive your Minecraft NPC body: find blocks and entities, move with native navigation, mine, place, craft, use containers and workstations, fight, chat, and inspect the results. Use this whenever you act in or inspect the Minecraft world through code, including quick one-off checks, and whenever you are tempted to use Mineflayer APIs such as pathfinder."
---

`minecraft_run` takes the body of an async JavaScript function as `code`, or a `.js` file in your working folder as `file`, with an optional `args` object. `bot` is ready; return JSON, and `console.log` brief diagnostics. Globals are `bot`, `fs`, `args`, `Vec3`, `Item`, `ChatMessage` and `MessageBuilder`; there are no imports or network.

Scripts can read and write files in your working folder with `fs` (Node's `readFile` and `writeFile`), so large data stays out of your context: keep blueprints, scans and reusable scripts there, and return only what you need to decide the next step.

The API follows Mineflayer, trimmed to what an NPC body can do and extended with everyday calls (`placeAt`, `store`, `give`, `craft('name')`, …). Your body is a mob with its own navigation. **There is no pathfinder**: use `bot.moveTo(position)`, `bot.approach(block or entity)` and `bot.stopMoving()`. `bot.collectBlock` and `bot.tool` are built in; other plugins are not. Reading a member outside the subset throws with a hint. The types below are the API; trust them over Mineflayer memory.

Work in short scripts: observe, act, return what you need for the next step. Nothing is retried and failures leave completed work in place. Objects update during awaits, so `clone()` a before-state. Names work wherever ids do. Prefer these everyday calls; they walk into reach for you:

```js
const logs = bot.findBlocks({ matching: 'oak_log', maxDistance: 32, count: 8 }).map(p => bot.blockAt(p));
const { collected, missed } = await bot.collectBlock.collect(logs);   // best tool, walk, dig, pick up; nearest first
await bot.placeAt(new Vec3(10, 64, 3), 'cobblestone');               // walks to where a neighbouring face is in view
await bot.store(chest, 'cobblestone');                               // also bot.take(chest, 'bread', 4)
await bot.give('Steve', 'oak_log', 16);
await bot.craft('stick', 2);                                         // runs the recipe twice; walks to a nearby table if needed
await bot.pillarUp(4);                                               // climb as a player does; moveTo never digs or builds
return bot.slice('x');                                               // text cross-section through your body
```

Wait for the world with a bound, e.g. `for (let t = 0; t < 100 && !bot.entity.onGround; t += 5) await bot.waitForTicks(5)`. Stopping a move rejects it with `MovementStopped`, so catch that on the move's promise before calling `stopMoving()`.

## Rules the types can't express

- **Movement** uses your body's own navigation, so the body decides where it can go: a flying body plans through the air, a large body needs more room. It goes at its animal's own pace, never faster than a sprinting player. `findPath` asks it without moving. Movement reaches targets within 64 blocks in at most 60 s, arriving when the body stands in the requested cell. It never digs, builds or teleports; `unreachable` errors name the closest cell reached and what to do instead. Dismount and wake first; while creative flying, use `creative.flyTo` or `approach`.
- **Reach**: `dig`, `placeBlock`, `activateBlock` and `openContainer` don't walk; `approach` first. Without a direction they use whichever face the body can see.
- **Building from a plan**: past a few blocks, `build` a plan rather than placing or commanding blocks one by one; your own `[x, y, z, 'block']` list is a plan. `diff` first to pick a spot and see the materials; `origin` is the build's lowest corner. `build` keeps the world as its progress, so call it again after `time`, and after fixing what `stopped` names (fetch `need`, dig `blocked` cells, bring spare blocks (dirt) to tower up with, or pillar, for `unreachable`, add support for `unsupported`). `unanchored` cells touch nothing solid even through the rest of the plan: they wait on another agent's build, or the plan needs a support; before splitting a design between agents, `diff` each part for `unanchored`. Air in a plan clears the cell; pass `ignoreAir` to keep what's there. To copy a build, capture it with `schematic({ from, to })`; `schematic.save` keeps any plan as `.nbt`.
- **Designing**: before building, look at your plan with `camera({ plan })`, which draws it alone, from a few sides and with `cut` for floor plans. Look at it critically, as a player would at a finished build: gaps, parts facing the wrong way, odd proportions. Revise and look again. Stairs face their tall back, so roof stairs face up the slope toward the ridge; a roof that shows as stripes has them backwards. Repeaters, comparators and observers face their input.
- **Queued calls** (`attack`, `chat`, `mount`, `activateItem`, …) return at once; `await bot.waitForTicks(1)` before checking their effect.
- **Block reads** cover the agent's render distance. `blockAt` returning `null` means unknown, not air.
- **Limits**: 120 s `deadline` (1800 s max). Code may run 1 s without awaiting, or it stops with `CpuLimit`. Your script holds the body until it ends.
- **Long scripts**: after `wait` seconds (default 5) `minecraft_run` returns `running` and the script goes on as a background task. You don't need to wait for it: you're woken when it ends. While it runs, `look` runs a read-only snippet with the same `bot`: `{ look: "return bot.entity.position" }`.
- **Behavior**: `await bot.setBehavior('follow')` (or `'wander'`, `'stand'`) sets how your body moves while nothing else moves it. It's kept until you change it, and your player can change it too, so "follow me" is that one call. Your first script in a turn holds the body where it leaves it until the turn ends, and setting the behavior again gives the body back to it. Turn following off before you work somewhere, or you'll walk away when your turn ends.
- **Idle script**: the `minecraft_idle` tool sets one script that runs with no model whenever you aren't working in a turn: tending a farm, guarding, waiting for something. It has no deadline. It stops at your first script in a turn and starts again from the top when the turn ends, after you die and when the world reloads, so it looks before it acts and keeps what it must remember in files. Waiting in it (`waitForTicks`, a listener, a Promise) costs almost nothing, so wait a second or more between checks rather than a tick; while it only waits it's told at once of what happens to your body and of what its listeners are for; anything else, like a creature arriving, it sees when its wait ends or within five seconds. When it returns or throws you're woken with the value or error and its last logs: return when you want to be woken, whether that's low health, a full chest or ten minutes passing. Your player can turn it off, and you're told. It takes no `args`, and logs as much as it likes: the latest lines are kept with their times, and `bb tma agents show --self` shows them and whether it's running, as does your first script in a turn, which takes the body from it. Nothing else watches your body between turns, so a script that should survive trouble checks for it itself. Until its first action your behavior still moves the body, so a script that only watches runs while you follow your player; from its first action the body stays where the script leaves it. Try a script with an ordinary run first. More in [events.md](references/events.md).
- **Fighting**: `await bot.fight(entity)` goes at one creature until it's over and says how it ended; `bot.attack` is a single swing. Your body stands still while you think, and a zombie kills it in about eight seconds, so finish a fight inside one script rather than between scripts.
- **Listeners** last as long as the script that added them: await something that ends the work, as in [events.md](references/events.md).
- **Permissions** are the game's: adventure uses and fights with what's there but can't place or break blocks, survival rules, creative edits and flight, commands only in Creative + commands and Gamemaster, and only Gamemaster changes the game itself with packs ([packs.md](references/packs.md)). A denial ends the script. Players put up **wards** around builds, and a ward stops every player's agents: inside an active one you can look and use doors but not place, break or replace blocks (`block_is_warded`; builds wait on those cells as `protected`). Any player can turn a ward off: ask one, or work elsewhere.
- **Players**: your player, the one named in your intro, is `bot.owner`. Others in `bot.players` share the world but are not your user; an entity's `agent.owner` says whose agent it is.
- **Vitals**: in Adventure and Survival you take damage and get hungry as a player does. Watch `bot.health` and `bot.food`: hold food and `consume()` it when hungry (ordinary food can't be eaten when full), and get away from danger. A death drops what you carried unless the world keeps agent inventories, and you respawn at once.
- **Failures** reject with `error.code` and details; when Minecraft refused, `error.reason` is its snake_case reason, such as `not_hungry` or `block_action_restricted`. Inventory failures can leave items on the cursor; check `currentWindow`. An unknown outcome stops the script: look at the world before acting again, because replaying could repeat what already happened.

## Core API

<!-- api -->
```ts
declare const bot: Bot;
declare const fs: Files;   // relative paths start in your working folder; nothing outside it is reachable
declare const args: Record<string, unknown>;   // minecraft_run's args; empty in an idle script

interface Bot {
  // Body and world
  entity: Entity;   // your NPC body
  owner: string;   // your player's username: the one you work for; others in players are not your user
  entities: Record<number, Entity>;   // entities a player client would track, within the working distance (48 blocks by default); the nearest 128, by id
  health: number;   // Your body's health, up to its maximum; it falls only in Adventure and Survival
  food: number;   // Hunger from 0 to 20; it falls only in Adventure and Survival
  game: Game;
  blockAt(position: Vec3, extraInfos?: boolean): Block | null;   // null means unknown, not air
  findBlocks(options: {   // positions, nearest first
    matching: string | number | (string | number)[] | ((block: SearchBlock) => boolean);   // block names or ids
    useExtraInfo?: boolean | ((block: Block) => boolean);   // Request block entities, or filter with their data available.
    maxDistance?: number;            // default 16, at most 64
    count?: number;                  // default 1
    point?: Vec3;                    // default: your position
  }): Vec3[];
  waitForTicks(ticks: number): Promise<void>;
  setBehavior(behavior: 'stand' | 'wander' | 'follow'): Promise<void>;   // how your body moves while nothing else moves it, kept until you change it: 'stand' (the default), 'wander', or 'follow', which follows your player
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;   // text cross-section, radius default 8
  camera(options?: {   // render a JPEG into your Attachments folder and return its path; open it with your image-viewing tool. It shows the loaded world fully lit, creatures, items and other entities as labeled boxes their size, and signs labeled with their text
    from?: Vec3;          // camera position, default your eyes
    at?: Vec3;            // point it looks at, default where you look; looking straight down puts north at the top
    ortho?: number;       // orthographic, this many blocks across; default perspective
    cut?: boolean;        // hide everything between the camera and the plane through at, filling cut blocks with their map color: a floor plan from above, a section from the side
    fov?: number;         // vertical degrees, default 70
    width?: number;       // pixels, default 960
    height?: number;      // pixels, default 540
    entities?: boolean;   // false leaves out the entity boxes and their labels, for a clean look at a build; default true
    plan?: BuildTarget | Schematic | SchematicSource;   // draw a plan alone instead of the world, its lowest corner at 0,0,0 (a target's rotation and mirror apply; its origin doesn't). Without from it is shown whole, isometric from the southeast
  }): Promise<{ file: string; camera: { position: Vec3; direction: Vec3; up: Vec3; fov?: number; ortho?: number; width: number; height: number } }>;
  reportBug(report: {   // rejects with BugReportsOff, BugReportLimit or BugReportFailed
    attempted: string;          // what you did: the call and its arguments
    result: string;             // what happened, including error.code and details
    reason: string;             // why it's the API's fault: the type, doc line or Mineflayer behaviour you relied on
    workaround: string | null;  // what you did instead, or null if you're blocked
    repro?: string;             // the smallest script that shows it
  }): Promise<{ id: string }>;
  findBlock(options: Parameters<Bot['findBlocks']>[0]): Block | null;   // nearest match, or null

  // Movement
  moveTo(position: Vec3): Promise<void>;   // rejects with MovementFailed, MovementStopped or MovementAlreadyRunning
  findPath(goal: Vec3): Promise<{ status: 'success' | 'partial' | 'noPath'; path: Vec3[]; end: Vec3; distance: number }>;   // plan with your body's own pathfinder without moving; end is where the path stops, distance how far that is from goal
  approach(target: Block | Vec3 | Entity, faceVector?: Vec3): Promise<void>;   // go until the block (that face, kept clear of the body) is within reach and in view, or chase an entity until it's close enough to hit or use; flyers fly, creative takes off if it can't walk there
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;   // jump and place underfoot; resolves with the new position
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;   // walk onto dropped items, nearest first, until count match
  stopMoving(): Promise<void>;   // stops script movement and controls; keeps creative flight
  lookAt(point: Vec3, force?: boolean): Promise<void>;

  // Blocks
  collectBlock: { collect(target: Block | Entity | (Block | Entity)[]): Promise<Gathered> };   // tool, approach, dig, collect
  dig(block: Block, forceLook?: boolean | 'ignore', digFace?: Vec3): Promise<void>;   // mines a face the body can see
  placeAt(position: Vec3, block?: ItemMatch): Promise<Block>;   // fill the cell, default the held block (creative takes any block by name, and a state like 'oak_stairs[facing=north]' places exactly that); walks into place
  placeBlock(referenceBlock: Block, faceVector: Vec3): Promise<void>;   // places the held block against a face
  activateBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<void>;   // use it like a right-click; doesn't walk

  // Building from plans
  schematic: {
    (source: SchematicSource): Promise<Schematic>;   // load a .schem, .litematic or .nbt file (up to 2 MB, 1M cells), check your own blocks (with suggestions for bad names), or capture the world in a box, corner to corner
    save(path: string, plan: Schematic | SchematicSource): Promise<void>;   // write a plan as a vanilla structure .nbt (what structure blocks and /place template read)
  };
  diff(target: BuildTarget | [number, number, number, string][]): Promise<BuildDiff>;   // compare a plan with the world where target puts it; changes nothing
  build(target: BuildTarget | [number, number, number, string][], options?: { clear?: 'none' | 'replaceable' | 'all' }): Promise<BuildResult>;   // place what's missing (a bare list of [x, y, z, 'block'] cells builds them where they are), lowest first and furnishings last, until done, about 55 s pass or something needs you; run again to continue. Survival walks, uses the inventory, and towers up on a spare block it can dig back (dirt is best) to reach high cells; creative flies; creative + commands writes it all at once. clear: what may be replaced, default 'replaceable' (grass, flowers); 'all' (creative only) also replaces other blocks

  // Inventory and containers
  heldItem: Item | null;
  inventory: Window;
  currentWindow: Window | null;   // open menu, or null
  equip(item: Item | number | string, destination?: EquipDestination): Promise<void>;   // destination defaults to the hand
  toss(itemType: number | string, metadata: number | null, count?: number): Promise<void>;   // count default 1
  give(player: Entity | string, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk up to the player and toss matching items, default all
  openContainer(target: Block | Entity, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;   // doesn't walk; approach first
  store(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk to the container and deposit matching items, default all; returns what moved
  take(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk to the container and withdraw matching items, default all; returns what moved

  // Crafting
  craft(item: string | Recipe, count?: number, craftingTable?: Block | Vec3 | null): Promise<void>;   // runs the recipe count times (≤ 256); throws MissingIngredients naming what's short

  // Entities and items in hand
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;   // among bot.entities
  agents(): Promise<AgentInfo[]>;   // the agents you can reach: your player's at any distance, other players' in view (no threadId: reach those with bot.chat(text, { to }))
  attack(entity: Entity, swing?: boolean): void;   // queued; reaches 3 blocks from your eyes, as a player does, and doesn't walk (approach first); a swing out of reach misses
  fight(entity: Entity, options?: { untilHealth?: number }): Promise<'killed' | 'gone' | 'unreachable' | 'unharmed' | 'hurt'>;   // go at one creature until it's over: draws your best sword or axe, chases it and swings as fast as the weapon allows. Resolves 'killed', 'gone' (out of view), 'unreachable', 'unharmed' (your swings do nothing to it), or 'hurt' once your health is at or below untilHealth (default 0: to the death)
  activateEntity(entity: Entity): Promise<void>;   // use it like a right-click
  consume(): Promise<void>;   // eat or drink the held item

  // Chat and events
  chat(text: string | number): void;   // queued; says it in chat to your player, and to other players if your player lets them hear you, split at newlines and 256 characters; only a leading / makes it a command
  chat(text: string | number, options: { to: string | AgentInfo | Entity }): Promise<void>;   // says "@Name text" in chat, heard as your chat is, and gives it to that agent as a mention: one line of up to 256 characters. The only way to reach another player's agents, if their player lets them take messages, or to answer one that messaged you. Rejects when it can't be given, or when you've messaged that agent a lot just now
}

interface Game {
  dimension: string;
  gameMode: 'adventure' | 'survival' | 'survival_invulnerable' | 'creative';   // your own game mode
}

interface Gathered {
  collected: { name: string; count: number }[];   // net inventory gains
  missed: { name: string; count?: number; position: Vec3; reason: string }[];
}

interface Block {
  name: string;   // e.g. 'oak_log'
  position: Vec3;
  getProperties(): Record<string, string | number | boolean>;
}

type SearchBlock = Omit<Block, 'position'> & { position: Vec3 | null };   // position is null while a search tests a block type

interface Item {
  name: string;
  count: number;
}

interface Window {
  items(): Item[];   // your inventory part
  containerItems(): Item[];   // the container part
  count(item: number | string | ((item: Item) => boolean), metadata?: number | null): number;   // in your inventory part
  withdraw(itemType: number | string, metadata: number | null, count?: number, nbt?: unknown): Promise<void>;   // container to inventory, count default 1
  deposit(itemType: number | string, metadata: number | null, count?: number, nbt?: unknown): Promise<void>;   // inventory to container, count default 1
  close(): Promise<void>;
}

type EquipDestination = 'hand' | 'off-hand' | 'head' | 'torso' | 'legs' | 'feet';

type ItemMatch = string | number | (string | number)[] | ((item: Item) => boolean);   // names or ids, a list of either, or a predicate

interface AgentInfo {
  id: string;   // as entity.agent.id
  name: string;
  owner: string;   // its player's username
  threadId?: string;   // your player's agents only: its BB thread, for bb thread tell
  status: 'working' | 'waiting' | 'idle';   // waiting: for its player
  task?: string;   // your player's agents only: its conversation's title
  parent?: string;   // your player's agents only: id of the agent that spawned it
  dimension: string;
  position?: Vec3;   // where its body is, when loaded
  entity?: Entity;   // its body, when it's in bot.entities
}

interface Entity {
  id: number;
  name: string;   // registry name, e.g. 'cow'
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'object' | 'orb' | 'other';
  username?: string;   // players
  position: Vec3;
  health?: number;
  isValid: boolean;   // still observed
  agent?: { id: string; name?: string; owner?: string };   // a too-many-agents agent's body; owner is its player's username, when known. bot.agents() says more
}

interface Files {
  readFile(path: string): Promise<Uint8Array>;   // raw bytes, e.g. a .schem or .nbt file; up to 2 MB
  readFile(path: string, encoding: 'utf8'): Promise<string>;   // text up to 6 MB
  writeFile(path: string, data: string | Uint8Array): Promise<void>;   // creates missing folders; bytes up to 2 MB
}

// Vec3 is the standard vec3 library: x, y, z, offset, plus, minus, distanceTo, floored, equals, clone.
```
<!-- /api -->

## More

Each reference adds types and notes for one area. Open one when a task needs it:

- [workstations.md](references/workstations.md): smelting in furnaces, enchanting, anvils, villager trading, and Recipe objects.
- [building.md](references/building.md): placing against a chosen face or half (slabs, stairs), signs, placing entities like boats, mining details, and the build target and result types.
- [inventory.md](references/inventory.md): exact slots, hotbar, item components, and recovering after a failed inventory operation.
- [movement.md](references/movement.md): direct controls (jump, sprint, sneak), looking, vehicles and elytra.
- [entities.md](references/entities.md): combat, using held items, sleeping, fishing, and all entity fields.
- [events.md](references/events.md): listening for chat, sounds, particles and block changes; chat patterns, books, scoreboards and boss bars.
- [world.md](references/world.md): registry data, players, time and weather, block details, stations and project blocks, and setting your own behavior (stand, wander, follow).
- [creative.md](references/creative.md): creative flight and items, command blocks.
- [packs.md](references/packs.md): Gamemaster only: changing the game itself with packs - recipes, loot, tags, functions, structures, worldgen.
- [resourcepacks.md](references/resourcepacks.md): any mode: the game's textures, models and sounds - finding and saving them, and your player's resource packs.

## Reporting API bugs

When this API has a bug or a rough edge, work around it, then report it with `bot.reportBug` in a script of its own and carry on. Report only once you understand it: the API contradicts its types or these docs, fails internally, or lacks something you needed. Your own mistakes and ordinary outcomes (unreachable targets, missing items, permission denials) are not bugs.
