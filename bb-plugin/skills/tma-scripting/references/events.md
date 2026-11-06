# Events, chat and displays

These add to the core interfaces in SKILL.md. Listen with `bot.on(event, listener)`, `once` and `off`; listeners run after the whole observed state for that moment is up to date.

Listeners keep running after the script that added them returns, so a script can set up reactions that last, then return at once:

```js
globalThis.home ??= bot.entity.position.clone();
bot.on('message', async (message, position, sender) => {
  if (sender && /come home/i.test(message.toString())) await bot.moveTo(home);
});
return 'listening';
```

Each later result shows what is still attached, e.g. `"listeners": { "message": 1 }`. Only one action runs at a time, so a listener's action and your next script's can collide (`MovementAlreadyRunning`, `action_already_running_cancel_or_wait`); stop or remove listeners before work they would interrupt.

- `message(ChatMessage, position, sender, verified)`: `position` is chat, system or game_info. `awaitMessage(...patterns, timeoutMs?)` resolves with the first matching text.
- `addChatPattern(name, regex)` and `addChatPatternSet(name, regexes)` emit `chat:<name>` with the matches; `removeChatPattern(nameOrId)` removes them.
- `health`, `death`, `forcedMove` and `physicsTick` (one per game tick received).
- Entity events pass the entity (and a cause, if any): `entitySpawn`, `entityGone`, `entityDead`, `entityHurt(victim, attacker)`, `entityEat`, `entitySwingArm`, `entityTaming`, `entityTamed` and others. `playerCollect(collector, collected)`: read the dropped item inside the callback.
- `soundEffectHeard(name, position, volume, pitch)` for sounds audible from the body; `particle(particle)` within 32 blocks (512 for long-distance particles).
- `blockUpdate(before, after)` for changed cells; `blockEntityData(block)` only while a listener is registered. `blockBreakProgressObserved` and `blockBreakProgressEnd` report others' mining within 32 blocks. `noteHeard`, `pistonMove` and `chestLidMove` report block actions.
- `title`, `title_times` and `title_clear` for on-screen titles.
- More than 256 queued sound, particle or block events between two observations ends the script, so avoid very busy areas.
- `writeBook(slot, pages)` and `signBook(slot, pages, author, title)` edit a writable book; your body signs.
- `scoreboards`, `scoreboard` (by display slot, also `list`, `sidebar`, `belowName`), `teams`, `bossBars` and `tablist` are current snapshots; changing them locally changes nothing in the game.
- `ChatMessage` and `MessageBuilder` parse and build rich text; `.toString()` gives plain text.

<!-- api -->
```ts
interface Bot {
  // Chat and events
  whisper(username: string, text: string | number): void;   // Send a private message to the named player.
  awaitMessage(...patterns: (string | RegExp | number)[]): Promise<string>;   // trailing number = timeout ms, default 20000
  on(event: 'message', listener: (message: ChatMessage, position: 'chat' | 'system' | 'game_info', sender: string | null, verified: boolean) => void): Bot;
  on(event: 'messagestr', listener: (message: string, position: 'chat' | 'system' | 'game_info', jsonMsg: ChatMessage, sender: string | null, verified: boolean) => void): Bot;
  on(event: 'chat' | 'whisper', listener: (username: string, message: string, translate: string, jsonMsg: ChatMessage, matches: null) => void): Bot;   // a player's or body's chat, or a whisper to you; your own chat included
  on(event: 'playerJoined' | 'playerLeft', listener: (player: Bot['players'][string]) => void): Bot;
  off(event: string, listener: (...args: never[]) => void): Bot;   // Remove a listener.
  removeAllListeners(event?: string): Bot;   // Remove your listeners for one event, or all of them.
  writeBook(slot: number, pages: string[]): Promise<void>;   // Replace the pages in a writable book.
  signBook(slot: number, pages: string[], author: string, title: string): Promise<void>;   // author ignored; your body signs
  tabComplete(text: string, assumeCommand?: boolean, sendBlockInSight?: boolean, timeoutMs?: number): Promise<unknown[]>;   // Request completions for the supplied text.
  addChatPattern(name: string, pattern: RegExp, options?: { repeat?: boolean; parse?: boolean }): number;   // Emit a named chat event when a message matches.
  addChatPatternSet(name: string, patterns: RegExp[], options?: { repeat?: boolean; parse?: boolean }): number;   // Emit a named chat event after the patterns match in order.
  removeChatPattern(nameOrId: string | number): void;   // Remove registrations by name or a single registration by ID.
  chatPatterns: unknown[];   // Inspect currently registered chat patterns.
  scoreboards: Record<string, ScoreBoard>;   // Observed scoreboards indexed by name.
  scoreboard: Record<string | number, ScoreBoard>;   // also list, sidebar, belowName
  teams: Record<string, Team>;   // Observed teams indexed by team ID.
  bossBars: BossBar[];   // Boss bars visible to the body.
  tablist: { header: ChatMessage; footer: ChatMessage };   // Header and footer shown in the player list.
  once(event: string, listener: (...args: never[]) => void): Bot;   // Listen for the next matching event.
  on(event: 'health' | 'death' | 'forcedMove' | 'physicsTick' | 'move' | 'title_clear', listener: () => void): Bot;
  on(event: 'entitySpawn' | 'entityGone' | 'entityMoved' | 'entityDead' | 'entityEat' | 'entityEatingGrass' | 'entitySwingArm'
    | 'entityCriticalEffect' | 'entityMagicCriticalEffect' | 'entityShakingOffWater' | 'entityTaming' | 'entityTamed',
    listener: (entity: Entity) => void): Bot;
  on(event: 'entityHurt', listener: (victim: Entity, attacker?: Entity) => void): Bot;
  on(event: 'playerCollect', listener: (collector: Entity, collected: Entity) => void): Bot;
  on(event: 'soundEffectHeard', listener: (name: string, position: Vec3, volume: number, pitch: number) => void): Bot;
  on(event: 'particle', listener: (particle: Particle) => void): Bot;
  on(event: 'blockUpdate', listener: (before: Block | null, after: Block | null) => void): Bot;
  on(event: 'blockEntityData', listener: (block: Block) => void): Bot;
  on(event: 'blockBreakProgressObserved', listener: (block: Block, stage: number, breaker?: Entity) => void): Bot;
  on(event: 'blockBreakProgressEnd', listener: (block: Block, breaker?: Entity) => void): Bot;
  on(event: 'noteHeard', listener: (block: Block, instrument: { id: number; name: string }, note: number) => void): Bot;
  on(event: 'pistonMove', listener: (block: Block, action: number, parameter: number) => void): Bot;
  on(event: 'chestLidMove', listener: (block: Block, openCount: number, partner: Block | null) => void): Bot;
  on(event: 'title', listener: (text: string, type: string) => void): Bot;
  on(event: 'title_times', listener: (fadeIn: number, stay: number, fadeOut: number) => void): Bot;
  on(event: 'error', listener: (error: Error) => void): Bot;
  on(event: `chat:${string}`, listener: (matches: unknown) => void): Bot;
}

interface ChatMessage {
  toMotd(language?: Record<string, string>): string;   // Render the text with Minecraft formatting codes.
  toString(): string;   // Render the message as plain text.
}

interface ScoreBoard {
  name: string;
  title: string;   // Displayed title.
  items: { name: string; value: number; displayName: ChatMessage }[];
}

interface Team {
  team: string;   // Team’s protocol identifier.
  name: ChatMessage;
  members: string[];   // Names of current team members.
  friendlyFire: number;   // Team friendly-fire flags.
  nameTagVisibility: string;   // Who can see members’ name tags.
  collisionRule: string;   // Which entities collide with members.
  color: string;   // Display color.
  prefix: ChatMessage;   // Text displayed before members’ names.
  suffix: ChatMessage;   // Text displayed after members’ names.
}

interface BossBar {
  entityUUID: string;   // Identifier of this boss bar.
  readonly title: ChatMessage | string;   // Displayed title.
  health: number;   // Observed health.
  color: string;   // Display color.
  dividers: number;   // Number of divisions drawn on the bar.
  shouldDarkenSky: boolean;   // Whether this boss bar darkens the sky.
  isDragonBar: boolean;   // Whether the bar uses dragon boss presentation.
  createFog: boolean;   // Whether the bar requests fog.
}

interface MessageBuilder {
  toString(): string;   // Serialize the built message as JSON.
}
```
<!-- /api -->
