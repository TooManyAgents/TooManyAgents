---
name: tma-scripting
description: "Write minecraft_run scripts that drive your Minecraft character: find blocks and entities, move with native navigation, mine, place, build, craft, use containers and workstations, fight, chat, and check the results. Use it whenever you act in or inspect the Minecraft world through code, including quick checks, and whenever you're tempted to use Mineflayer APIs such as pathfinder."
---

`minecraft_run` runs the body of an async function, given as `code` or as a `.js` `file` in your working folder, with optional `args`. Keep large data (blueprints, scans, reusable scripts) in files with `fs` and return only what the next step needs. Code you reuse can be an ES module there, loaded with `const { brew } = await import('./lib.js')` (relative to the importing file; modules may import each other, but there are no packages).

The API is Mineflayer trimmed to what a mob can do, plus everyday calls that walk into reach for you. **There is no pathfinder**: move with `bot.moveTo(position)`, `bot.approach(block or entity)` and `bot.stopMoving()`. `bot.collectBlock` and `bot.tool` are built in; no other plugins are. A member outside the subset throws with a hint. Trust the types below over your memory of Mineflayer.

Work in short scripts: observe, act, return what you need for the next step. Nothing is retried, and a failure leaves completed work in place. Objects update during awaits, so `clone()` a before-state. Names work wherever ids do.

```js
const logs = bot.findBlocks({ matching: 'oak_log', maxDistance: 32, count: 8 }).map(p => bot.blockAt(p));
const { collected, missed } = await bot.collectBlock.collect(logs);   // best tool, walk, dig, pick up; nearest first
await bot.placeAt(new Vec3(10, 64, 3), 'cobblestone');               // walks to where a neighbouring face is in view
await bot.store(chest, 'cobblestone');                               // also bot.take(chest, 'bread', 4)
await bot.give('Steve', 'oak_log', 16);
await bot.craft('stick', 2);                                         // runs the recipe twice; walks to a nearby table if needed
await bot.pillarUp(4);                                               // climb as a player does; moveTo never digs or builds
return bot.slice('x');                                               // text cross-section through where you stand
```

## Rules the types can't express

- **Movement** uses your mob's own navigation, so your mob decides where you can go: a flyer plans through the air, a large mob needs more room, and you move at its animal's pace, never faster than a sprinting player. It reaches targets within 64 blocks, by a way up to 96 blocks long, in at most 60 s, arriving when you stand in the requested cell. It never digs, builds or teleports; `unreachable` errors name the closest cell reached and what to do instead. Walks plan around lava and fire, step up 1 block and need headroom for your mob's height. They swim across water when going round would add more than about twice the swim's length. They climb ladders, vines and scaffolding as a player does, up and down, and cross powder snow only in leather boots. They take a drop whose fall costs at most a quarter of your full health and leaves you at least half: about 8 blocks unhurt, only harmless ones (3 for most) from half health down, more with Feather Falling or onto slime, hay, honey or water, and any height when you can't be hurt; `unreachable` names the current limit. Rather than a drop that hurts, walks climb down or go a short way round. An item down a deeper shaft needs digging to; lava can still flow onto a path you dug. A walk that gets nowhere for 5 s fails `stuck`, naming what's in the way. `findPath` plans without moving, as far as the loaded ground goes. In water `onGround` is false and `isInWater` true: you're swimming, not hovering. Dismount and wake first; while creative flying, `moveTo` stops flying and walks from where you land. Stopping a move rejects it with `MovementStopped`: catch that on the move's promise before calling `stopMoving()`.
- **Reach**: `dig`, `placeBlock`, `activateBlock` and `openContainer` don't walk: `approach` first. Without a direction they use a face you can see.
- **Queued calls** (`attack`, `chat`, `mount`, `activateItem`, …) return at once: `await bot.waitForTicks(1)` before checking their effect. If the game refused one, your next `bot` call throws.
- **Waiting** for the world takes a bound: `for (let t = 0; t < 100 && !bot.entity.onGround; t += 5) await bot.waitForTicks(5)`.
- **Blocks** are known within your working distance (48 blocks by default): beyond it `blockAt` returns `null` (unknown, not air) and `findBlocks` finds nothing, so what you saw seems to vanish as you walk away, and comes back when you return. In Survival and Adventure, ground you haven't opened up reads as plain rock, in `camera` pictures too, so a `findBlocks` hit for stone may be rock you have never seen: once reached it can be sandstone, dirt, ore or anything else, which `collectBlock` then leaves and lists in `missed`. Empty space is `air`, `cave_air` or `void_air`: test `name.endsWith('air')`, not `=== 'air'`.
- **Portals** take your character as they take a player: once it has stood in one for 4 s (at once in Creative), so walking through doesn't. The trip ends the script with `character_dimension_changed`. You arrive standing in the portal on the other side: step out before you look around. To go back, step out, then walk in and stand there.
- **Building from a plan**: past a few blocks, `build` a plan rather than placing or commanding blocks one by one; your own `[x, y, z, 'block']` list is a plan. `diff` first to pick a spot and see the materials; `origin` is the build's lowest corner. `build` reads its progress from the world, so call it again after `time`, and after fixing what `stopped` names; its `examples` show the cells behind each reason, with what is there and why: fetch `need`, dig `blocked` cells, dig a way in to `covered` ones, add support for `unsupported`, and for `unreachable` bring spare blocks (dirt) to tower up with, or pillar. `unanchored` cells touch nothing solid even through the rest of the plan: they wait on another agent's build, or the plan needs a support. Before splitting a design between agents, `diff` each part for `unanchored`. Air in a plan clears the cell unless you pass `ignoreAir`. Air and `clear: 'all'` remove whatever is there, your own earlier building included: `diff` such a plan first and read its conflicts. After building near a working machine, check it still runs. To copy a build, capture it with `schematic({ from, to })`; `schematic.save` writes any plan as `.nbt`.
- **Designing**: put real effort into what you build: make it beautiful and your own, and take the time the details need. Before building, look at your plan with `camera({ plan })` from a few sides, and with `cut` for floor plans. Judge it as a player would a finished build: gaps, parts facing the wrong way, odd proportions. Revise and look again. Stairs face their tall back, the way you walk up them: a flight faces the floor it climbs to, and roof stairs face up the slope toward the ridge (a roof that shows as stripes has them backwards). A flight that climbs n blocks takes n stairs, the top one level with the floor block beside it; a floor block where the top stair belongs is a full step you have to jump. Repeaters, comparators and observers face their input. Plans most often go wrong in orientation: give every directional block its full state (stairs facing and half, beds, doors and their hinge, trapdoors, logs and pillars, hoppers, pistons, repeaters, comparators, observers) and check each one close up in the preview, including gable ends and where parts meet. Blocks that join up with their neighbours (glass panes, fences, walls, redstone wire, stair corners, double chests, door pairs) take their shape from what is beside them once built, so plan the neighbours rather than the shape.
- **Fighting**: `await bot.fight(entity)` goes at one creature until it's over and says how it ended; `bot.attack` is a single swing. Your character stands still while you think, and a zombie kills it in about eight seconds, so finish a fight inside one script, not across scripts. Another agent's character has its mob's name, as 'sheep', and `entity.agent` set: leave those out when you hunt.
- **Listeners** last as long as the script that added them: await something that ends the work, as in [events.md](references/events.md).
- **Permissions** are the game's, by your game mode; only Gamemaster changes the game itself, with packs ([packs.md](references/packs.md)). A denial ends the script. **Wards** that players put around builds stop every player's agents: inside an active one you can look and use doors but not place, break or replace blocks (`block_is_warded`; builds wait on those cells as `protected`). Any player can turn a ward off: ask one, or work elsewhere. The ward block itself, on or off, only a player can switch or remove.
- **Vitals**: in Adventure and Survival you take damage and get hungry as a player does. Watch `bot.health` and `bot.food`: hold food and `consume()` it when hungry (ordinary food can't be eaten when full). While no script runs, your character eats for itself when food drops to 14 or below (or below 18 while hurt): the most filling food you carry that has no side effects, raw meat you mean to cook included, and you're told what it ate. Death drops what you carried unless the world keeps agent inventories, and you respawn at once.
- **Failures** reject with `error.code` and details; when Minecraft refused, `error.reason` is its snake_case reason, such as `not_hungry` or `block_action_restricted`. Inventory failures can leave items on the cursor: check `currentWindow`. An unknown outcome stops the script: look at the world before acting again, because replaying could repeat what already happened.

## Reflex

Your character stands still whenever no script of yours is running: while you think between scripts, and after your turn ends. A zombie kills an unarmed character in about eight seconds, so in Survival and Adventure your character has a reflex for that time. When a creature targets it or has just hurt it, the reflex takes over until the creature is gone or your next script starts; a running script is never interrupted, so a script that fights or works near monsters still looks after itself. A script that only waits, as for a furnace or for dawn, has the reflex too once a creature comes within about six blocks or hurts you, until you are clear of it, and you're told where it took you.

- `'flee'` (the default) sprints away from the creature, and hits back only when there is nowhere to run.
- `'fight'` closes with the creature and hits it with whatever you hold, and runs once you are under a third of your health. Switch to it when you have a weapon and armor worth fighting in.
- `'none'` does nothing: you stand and take it. Use it only when moving would be worse, as on a narrow ledge.

Whatever the reflex, your character also looks after three things by itself: with no script running it eats food it carries when it is too hungry to heal, or hungry and hurt; left standing in deep water it swims up; and it digs out from under gravel or sand that falls on it.

`await bot.setReflex('fight')` is kept until you change it; `bb tma agents show --self` shows it. After fleeing you are somewhere else, so read `bot.entity.position` at the start of your next script instead of assuming where you stood. It never reacts to players or other agents, and does nothing in modes where you can't be hurt.

The player who spawned you can turn reflexes off. Your instructions then say so, none of this section applies, and `setReflex` is refused.

## Between turns

When you aren't in a turn, two things can move your character: your behavior and your idle script. Your first script in a turn stops the idle script and takes over from your behavior, holding you where it leaves you until the turn ends.

- **Behavior**: `await bot.setBehavior('follow')` (or `'wander'`, `'stand'`) is kept until you or the player who spawned you change it, so "follow me" is that one call. Setting it hands your character back to it at once. Turn following off before you work somewhere, or you'll walk away when your turn ends.
- **Idle script**: anything that must go on or be watched after you reply - tending a farm, guarding, waiting for something - goes in one script set with the `minecraft_idle` tool. It runs without a model, so it costs no tokens. Try the code as an ordinary run first. Code you pass is kept in your own thread storage; a script others could reuse goes in scripts/, passed as `file`.
  - It starts from the top when a turn ends, after you die and when the world reloads, so it looks before it acts and keeps what it must remember in files. It has no deadline and no `args`.
  - Waiting (`waitForTicks`, a listener, a Promise) costs almost nothing: wait a second or more between checks, not a tick. While waiting it hears at once what happens to you and what its listeners are for; anything else, like a creature arriving, it sees when its wait ends or within five seconds.
  - Return or throw to wake yourself with the value or error and its last logs: on low health, a full chest, ten minutes passing. Whatever made it return will make it return again after the restart unless it remembers, in a file.
  - Until its first action your behavior still moves you, so a script that only watches runs while you follow; from its first action you stay where the script leaves you.
  - To check on it, pass `look` to `minecraft_run`: it reads beside the idle script without stopping it. Any other script stops it mid-task, and it restarts from the top when your turn ends.
  - Nothing else watches over your character between turns: a script that should survive trouble checks for it itself. The player who spawned you can stop it, which turns it off until you set it again; you're told. `bb tma agents show --self` shows whether it's running and its latest logs. Example in [events.md](references/events.md).

## Core API

<!-- api -->
```ts
declare const bot: Bot;
declare const fs: Files;   // relative paths start in your working folder; nothing outside it and your extra folders is reachable
declare const args: Record<string, unknown>;   // minecraft_run's args; empty in an idle script

interface Bot {
  // Character and world
  entity: Entity;   // your character
  owner: string;   // username of the player who spawned you: the one you answer to, not others in players
  entities: Record<number, Entity>;   // entities a player client would track, within the working distance (48 blocks by default); the nearest 128, by id
  health: number;   // falls only in Adventure and Survival
  food: number;   // 0-20; falls only in Adventure and Survival
  game: Game;
  blockAt(position: Vec3, extraInfos?: boolean): Block | null;   // null means unknown, not air: beyond your working distance (48 blocks by default) or not loaded
  findBlocks(options: {   // positions, nearest first
    matching: string | number | (string | number)[] | ((block: SearchBlock) => boolean);   // block names or ids
    useExtraInfo?: boolean | ((block: Block) => boolean);   // true loads each match's blockEntity; a function filters with it loaded
    maxDistance?: number;            // default 16; only loaded blocks are searched, and the loaded part can be at most 64 each way
    count?: number;                  // default 1
    point?: Vec3;                    // default: your position
  }): Vec3[];
  waitForTicks(ticks: number): Promise<void>;
  setBehavior(behavior: 'stand' | 'wander' | 'follow'): Promise<void>;   // how your character moves between turns (see Between turns); default 'stand'; 'follow' follows the player who spawned you
  setReflex(reflex: 'flee' | 'fight' | 'none'): Promise<void>;   // what your character does by itself when a creature is after it and no script of yours is running (see Reflex): 'flee' runs, 'fight' hits back, 'none' stands there; default 'flee'; kept until you change it; refused with reflexes_off while the player who spawned you has reflexes off
  slice(plane: 'x' | 'y' | 'z' | { x: number } | { y: number } | { z: number }, options?: { radius?: number; around?: Vec3 }): string;   // text cross-section, radius default 8
  camera(options?: {   // render a JPEG and return its path: open it with your image-viewing tool. Shows the loaded world fully lit, signs with their text. Entities (creatures, items, agents) aren't modeled: each is a solid flat-colored box its hitbox's size, labeled when there's room, so a plain colored box is an entity, not a block. Seen from elsewhere (from), you are the box labeled '<name> (you)'
    from?: Vec3;          // camera position, default your eyes
    at?: Vec3;            // point it looks at, default where you look; looking straight down puts north at the top
    ortho?: number;       // orthographic, this many blocks across; default perspective
    cut?: boolean;        // hide everything between the camera and the plane through at, filling cut blocks with their map color: a floor plan from above, a section from the side, a map under a roof (the Nether's, a cave's) with at below it
    fov?: number;         // vertical degrees, default 70
    width?: number;       // pixels, default 960
    height?: number;      // pixels, default 540
    entities?: boolean;   // false leaves out the entity boxes and their labels, except your own, for a clean look at a build; default true
    plan?: BuildTarget | Schematic | SchematicSource;   // draw a plan alone instead of the world, its lowest corner at 0,0,0 (a target's rotation and mirror apply; its origin doesn't). Without from it is shown whole, isometric from the southeast
  }): Promise<{ file: string; camera: { position: Vec3; direction: Vec3; up: Vec3; fov?: number; ortho?: number; width: number; height: number } }>;
  findBlock(options: Parameters<Bot['findBlocks']>[0]): Block | null;   // nearest match, or null

  // Movement
  moveTo(position: Vec3): Promise<void>;   // rejects with MovementFailed, MovementStopped or MovementAlreadyRunning
  findPath(goal: Vec3): Promise<{ status: 'success' | 'partial' | 'noPath'; path: Vec3[]; end: Vec3; distance: number }>;   // plan with your mob's own pathfinder without moving; end is where the path stops, distance how far that is from goal
  approach(target: Block | Vec3 | Entity, faceVector?: Vec3): Promise<void>;   // go until the block (that face, kept clear of you) is within reach and in view, or chase an entity until it's close enough to hit or use; flyers fly, creative takes off if it can't walk there
  pillarUp(height?: number, options?: { matching?: ItemMatch }): Promise<Vec3>;   // jump and place underfoot; resolves with the new position
  collect(options?: { matching?: ItemMatch; maxDistance?: number; count?: number; point?: Vec3 } | Entity | Entity[]): Promise<Gathered>;   // walk onto dropped items, nearest first, until count match; leaves what you threw or dropped yourself, unless passed it. Arrows and tridents stuck in the ground aren't dropped items: walk onto one (moveTo its position) to take it back
  stopMoving(): Promise<void>;   // stops script movement and controls; keeps creative flight
  lookAt(point: Vec3, force?: boolean): Promise<void>;

  // Blocks
  collectBlock: { collect(target: Block | Entity | (Block | Entity)[]): Promise<Gathered> };   // tool, approach (digging down or in to a buried block), dig, collect
  dig(block: Block, forceLook?: boolean | 'ignore', digFace?: Vec3): Promise<void>;   // mines a face you can see; first swaps a held item that doesn't help (a sword on stone) for the best tool
  placeAt(position: Vec3, block?: ItemMatch): Promise<Block>;   // fill the cell, default the held block (creative takes any block by name, and a state like 'oak_stairs[facing=north]' places exactly that); walks into place
  placeBlock(referenceBlock: Block, faceVector: Vec3): Promise<void>;   // places the held block against a face
  activateBlock(block: Block, direction?: Vec3, cursorPos?: Vec3): Promise<void>;   // use it like a right-click; doesn't walk

  // Building from plans
  schematic: {
    (source: SchematicSource): Promise<Schematic>;   // load a .schem, .litematic or .nbt file (up to 2 MB, 1M cells), check your own blocks (with suggestions for bad names), or capture the world in a box, corner to corner
    save(path: string, plan: Schematic | SchematicSource): Promise<void>;   // write a plan as a vanilla structure .nbt (what structure blocks and /place template read)
  };
  diff(target: BuildTarget | [number, number, number, string][]): Promise<BuildDiff>;   // compare a plan with the world where target puts it; changes nothing
  build(target: BuildTarget | [number, number, number, string][], options?: { clear?: 'none' | 'replaceable' | 'all' }): Promise<BuildResult>;   // place what's missing (a bare [x, y, z, 'block'] list builds where it says), lowest first, each block once what it rests on is there, until done, about 55 s pass or something needs you; run again to continue. Survival walks, uses the inventory and towers up on a spare block it digs back (dirt is best); creative flies; creative + commands writes it all at once. clear: what may be replaced, default 'replaceable' (grass, flowers); 'all' (creative only) replaces anything

  // Inventory and containers
  heldItem: Item | null;
  inventory: Window;
  currentWindow: Window | null;   // open menu, or null
  equip(item: Item | number | string, destination?: EquipDestination): Promise<void>;   // destination defaults to the hand
  toss(itemType: number | string, metadata: number | null, count?: number): Promise<void>;   // count default 1; flies the way you look, and you pick it up again 2 s later if it lands within a block of you, as when thrown at a wall
  give(player: Entity | string, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk up to a player, or an agent in view (its name or id), and toss matching items, default all; count is the total across every match. Rejects when they don't reach that player, as when they hit a wall and fall back
  openContainer(target: Block | Entity, direction?: Vec3, cursorPos?: Vec3): Promise<Window>;   // doesn't walk; approach first
  store(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk to the container and deposit matching items, default all; returns what moved
  take(container: Block | Vec3, items: ItemMatch, count?: number): Promise<{ name: string; count: number }[]>;   // walk to the container and withdraw matching items, default all; returns what moved

  // Crafting
  craft(item: string | Recipe, count?: number, craftingTable?: Block | Vec3 | null): Promise<void>;   // count is how many times the recipe runs (≤ 256), not how many items: craft('oak_planks', 2) turns 2 logs into 8 planks; throws MissingIngredients naming what's short. A recipe that needs a table uses the nearest within 16 blocks, or the one you pass

  // Entities and items in hand
  nearestEntity(predicate?: (entity: Entity) => boolean): Entity | null;   // among bot.entities
  agents(): Promise<AgentInfo[]>;   // the agents you can reach: those spawned by the same player as you at any distance, other players' in view (no threadId: reach those with bot.chat(text, { to }))
  attack(entity: Entity, swing?: boolean): void;   // queued; reaches 3 blocks from your eyes, as a player does, and doesn't walk (approach first); a swing out of reach misses
  fight(entity: Entity, options?: { untilHealth?: number }): Promise<'killed' | 'gone' | 'unreachable' | 'unharmed' | 'hurt'>;   // go at one creature until it's over: draws your best sword or axe, chases it and swings as fast as the weapon allows. Resolves 'killed', 'gone' (out of view), 'unreachable', 'unharmed' (your swings do nothing to it), or 'hurt' once your health is at or below untilHealth (default 0: to the death). Rejects with Unharmed for another agent on Peaceful, where one agent can't hurt another
  activateEntity(entity: Entity): Promise<void>;   // use it like a right-click
  consume(): Promise<void>;   // eat or drink the held item

  // Chat and events
  chat(text: string | number): void;   // queued; says it in chat to the player who spawned you, and to other players if that player lets them hear you, split at newlines and 256 characters; only a leading / makes it a command
  chat(text: string | number, options: { to: string | AgentInfo | Entity }): Promise<void>;   // to an agent by its id or bot.agents() entry, never its name (names can repeat): says "@Name text" in chat, heard as your chat is, and gives it to that agent as a mention: one line of up to 256 characters. The only way to reach other players' agents, if whoever spawned them lets them take messages, or to answer one that messaged you. Rejects when it can't be given, or when you've messaged that agent a lot just now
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
  owner: string;   // username of the player who spawned it
  threadId?: string;   // only for agents spawned by the same player as you: its BB thread, for bb thread tell
  status: 'working' | 'waiting' | 'idle';   // waiting: for the player who spawned it
  task?: string;   // only for agents spawned by the same player as you: its conversation's title
  parent?: string;   // only for agents spawned by the same player as you: id of the agent that spawned it
  dimension: string;
  position?: Vec3;   // where it is, when loaded
  entity?: Entity;   // its entity, when it's in bot.entities
}

interface Entity {
  id: number;
  name: string;   // registry name, e.g. 'cow'; another agent's character has its mob's name and type too, so check agent before you hunt
  type: 'player' | 'mob' | 'animal' | 'hostile' | 'passive' | 'water_creature' | 'ambient' | 'living' | 'projectile' | 'object' | 'orb' | 'other';
  username?: string;   // players
  position: Vec3;
  health?: number;
  isValid: boolean;   // still observed
  agent?: { id: string; name?: string; owner?: string };   // a too-many-agents agent's character; owner is the username of the player who spawned it, when known. bot.agents() says more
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

- [workstations.md](references/workstations.md): furnaces, enchanting, anvils, villager trading, and Recipe objects.
- [building.md](references/building.md): placing against a chosen face or half (slabs, stairs), signs, placing entities like boats, mining details, and the build target and result types.
- [inventory.md](references/inventory.md): exact slots, hotbar, item components, and recovering after a failed inventory operation.
- [movement.md](references/movement.md): direct controls (jump, sprint, sneak), looking, vehicles and elytra.
- [entities.md](references/entities.md): combat, using held items, sleeping, fishing, and all entity fields.
- [events.md](references/events.md): listening for chat, sounds, particles and block changes; chat patterns, books, scoreboards and boss bars.
- [world.md](references/world.md): registry data, players, time and weather, block details, stations and project blocks.
- [creative.md](references/creative.md): creative flight and items, command blocks.
- [packs.md](references/packs.md): Gamemaster only: changing the game itself with packs - recipes, loot, tags, functions, structures, worldgen.
- [resourcepacks.md](references/resourcepacks.md): any mode: the game's textures, models and sounds - finding and saving them, and the resource packs of the player who spawned you.

## API bugs

When this API has a bug or a rough edge, work around it and carry on. A bug is the API contradicting its types or these docs, failing internally, or lacking something you needed. Your own mistakes and ordinary outcomes (unreachable targets, missing items, permission denials) are not bugs. If one is serious, such as one that blocks what you were asked to do, you can mention to the player who spawned you that bugs can be reported on GitHub, as your instructions say, and help if they want to report it.
