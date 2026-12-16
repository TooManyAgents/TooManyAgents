# Events, chat and displays

Listen with `bot.on(event, listener)`, `once` and `off`. Listeners run once the whole observed state for that moment is up to date.

Listeners end with their script, and only one action runs at a time: an action started in a listener collides with the script's own (`MovementAlreadyRunning`, `action_already_running_cancel_or_wait`). So let listeners note what happened, and one loop that keeps the script running do the acting. As an idle script, this guards a spot between your turns and wakes you by returning:

```js
const home = bot.entity.position.clone();
let asked;
bot.on('chat', (username, message) => { if (/need you/i.test(message)) asked = username; });
while (!asked) {
  const foe = bot.nearestEntity(e => e.type === 'hostile' && !e.agent && e.position.distanceTo(home) < 12);
  if (foe) {
    if (await bot.fight(foe, { untilHealth: 8 }) === 'hurt') return `badly hurt by ${foe.name}`;
  } else if (bot.entity.position.distanceTo(home) > 3) await bot.moveTo(home).catch(() => {});
  else await bot.waitForTicks(20);
}
return `${asked} asked for me`;
```

Waiting is nearly free. Listening to `physicsTick`, `move` or `entityMoved` makes every tick observed and costs much more, so poll with `waitForTicks` when a few ticks late is fine.

- `chat` comes from the player who spawned you (`bot.owner`), and from other players and their agents if that player lets you hear them.
- `message` brings that chat as `chat`, and what the game tells you alone, such as your commands' replies, as `system` (`game_info` for the action bar). Messages sent to every player, such as `/say`, `/tellraw @a`, deaths and advancements, never arrive.
- In `playerCollect(collector, collected)`, read the dropped item inside the callback.
- Range: `soundEffectHeard` is what you can hear; `particle` within 32 blocks (512 for long-distance particles); `blockBreakProgressObserved` and `blockBreakProgressEnd` report others' mining within 32 blocks; `noteHeard`, `pistonMove` and `chestLidMove` within 64.
- More than 256 queued sound, particle or block events between two observations end the script, so avoid very busy areas.
- `scoreboards`, `scoreboard`, `teams`, `bossBars` and `tablist` are snapshots; changing them changes nothing in the game.
- `ChatMessage` and `MessageBuilder` parse and build rich text.

<!-- api -->
```ts
interface Bot {
  // Chat and events
  whisper(username: string, text: string | number): void;   // queued; to a player, or an agent by name. Another player gets it only if the player who spawned you lets others hear you; an agent gets it only as a 'whisper' event in a script it is running, so use chat(text, { to }) to reach an agent
  awaitMessage(...patterns: (string | RegExp | number)[]): Promise<string>;   // resolves with the first message whose plain text equals a string or matches a RegExp; a trailing number is the timeout in ms (default 20000), after which it rejects
  on(event: 'message', listener: (message: ChatMessage, position: 'chat' | 'system' | 'game_info', sender: string | null, verified: boolean) => void): Bot;
  on(event: 'messagestr', listener: (message: string, position: 'chat' | 'system' | 'game_info', jsonMsg: ChatMessage, sender: string | null, verified: boolean) => void): Bot;
  on(event: 'chat' | 'whisper', listener: (username: string, message: string, translate: string, jsonMsg: ChatMessage, matches: null) => void): Bot;   // a player's or agent's chat, or a whisper to you; your own chat included
  on(event: 'playerJoined' | 'playerLeft', listener: (player: Bot['players'][string]) => void): Bot;
  off(event: string, listener: (...args: never[]) => void): Bot;
  removeAllListeners(event?: string): Bot;
  writeBook(slot: number, pages: string[]): Promise<void>;   // replaces all pages of the writable book at bot.inventory.slots[slot]
  signBook(slot: number, pages: string[], author: string, title: string): Promise<void>;   // makes it a written book; author is ignored, you sign
  tabComplete(text: string, assumeCommand?: boolean, sendBlockInSight?: boolean, timeoutMs?: number): Promise<unknown[]>;   // only text and timeoutMs (default 5000) are used
  addChatPattern(name: string, pattern: RegExp, options?: { repeat?: boolean; parse?: boolean }): number;   // emits 'chat:<name>' with the matched messages, or with parse: true their capture groups; repeat (default true) keeps it for later matches; returns an id
  addChatPatternSet(name: string, patterns: RegExp[], options?: { repeat?: boolean; parse?: boolean }): number;   // as addChatPattern, once successive messages match each pattern in order
  removeChatPattern(nameOrId: string | number): void;   // a name removes all its patterns, an id just that one
  chatPatterns: unknown[];
  scoreboards: Record<string, ScoreBoard>;
  scoreboard: Record<string | number, ScoreBoard>;   // by display slot: 0 or list, 1 or sidebar, 2 or belowName
  teams: Record<string, Team>;
  bossBars: BossBar[];
  tablist: { header: ChatMessage; footer: ChatMessage };
  once(event: string, listener: (...args: never[]) => void): Bot;
  on(event: 'health' | 'death' | 'forcedMove' | 'physicsTick' | 'move' | 'title_clear', listener: () => void): Bot;
  on(event: 'entitySpawn' | 'entityGone' | 'entityMoved' | 'entityDead' | 'entityEat' | 'entityEatingGrass' | 'entitySwingArm'
    | 'entityCriticalEffect' | 'entityMagicCriticalEffect' | 'entityShakingOffWater' | 'entityTaming' | 'entityTamed',
    listener: (entity: Entity) => void): Bot;
  on(event: 'entityTotemUsed', listener: (entity: Entity) => void): Bot;   // a totem of undying just saved it from dying; bot.entity when it's you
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
  toMotd(language?: Record<string, string>): string;   // text with § formatting codes
  toString(): string;   // plain text
}

interface ScoreBoard {
  name: string;
  title: string;
  items: { name: string; value: number; displayName: ChatMessage }[];   // highest value first
}

interface Team {
  team: string;   // the team's id; name is its display name
  name: ChatMessage;
  members: string[];
  friendlyFire: number;   // bit flags: 1 friendly fire, 2 see invisible teammates
  nameTagVisibility: string;
  collisionRule: string;
  color: string;   // e.g. 'red'
  prefix: ChatMessage;
  suffix: ChatMessage;
}

interface BossBar {
  entityUUID: string;
  readonly title: ChatMessage | string;
  health: number;   // progress, 0 to 1
  color: string;
  dividers: number;
  shouldDarkenSky: boolean;
  isDragonBar: boolean;
  createFog: boolean;
}

interface MessageBuilder {
  toString(): string;   // JSON text
}
```
<!-- /api -->
