import type { Vec3 } from 'vec3';
import type { Bot, Block, Entity, Particle, AgentInfo } from './index.js';

export interface ChatAPI {
  /** queued; says it in chat to the player who spawned you, and to other players if that player lets them hear you, split at newlines and 256 characters; only a leading / makes it a command @core */
  chat(text: string | number): void;
  /** to an agent by its id or bot.agents() entry, never its name (names can repeat): says "@Name text" in chat, heard as your chat is, and gives it to that agent as a mention: one line of up to 256 characters. The only way to reach other players' agents, if whoever spawned them lets them take messages, or to answer one that messaged you. Rejects when it can't be given, or when you've messaged that agent a lot just now @core */
  chat(text: string | number, options: { to: string | AgentInfo | Entity }): Promise<void>;
  /** queued; to a player, or an agent by name. Another player gets it only if the player who spawned you lets others hear you; an agent gets it only as a 'whisper' event in a script it is running, so use chat(text, { to }) to reach an agent */
  whisper(username: string, text: string | number): void;
  /** resolves with the first message whose plain text equals a string or matches a RegExp; a trailing number is the timeout in ms (default 20000), after which it rejects */
  awaitMessage(...patterns: (string | RegExp | number)[]): Promise<string>;
  on(event: 'message', listener: (message: ChatMessage, position: 'chat' | 'system' | 'game_info', sender: string | null, verified: boolean) => void): Bot;
  on(event: 'messagestr', listener: (message: string, position: 'chat' | 'system' | 'game_info', jsonMsg: ChatMessage, sender: string | null, verified: boolean) => void): Bot;
  /** a player's or agent's chat, or a whisper to you; your own chat included */
  on(event: 'chat' | 'whisper', listener: (username: string, message: string, translate: string, jsonMsg: ChatMessage, matches: null) => void): Bot;
  on(event: 'playerJoined' | 'playerLeft', listener: (player: Bot['players'][string]) => void): Bot;
  off(event: string, listener: (...args: never[]) => void): Bot;
  removeAllListeners(event?: string): Bot;
  /** replaces all pages of the writable book at bot.inventory.slots[slot] */
  writeBook(slot: number, pages: string[]): Promise<void>;
  /** makes it a written book; author is ignored, you sign */
  signBook(slot: number, pages: string[], author: string, title: string): Promise<void>;
  /** only text and timeoutMs (default 5000) are used */
  tabComplete(text: string, assumeCommand?: boolean, sendBlockInSight?: boolean, timeoutMs?: number): Promise<unknown[]>;
  /** emits 'chat:<name>' with the matched messages, or with parse: true their capture groups; repeat (default true) keeps it for later matches; returns an id */
  addChatPattern(name: string, pattern: RegExp, options?: { repeat?: boolean; parse?: boolean }): number;
  /** as addChatPattern, once successive messages match each pattern in order */
  addChatPatternSet(name: string, patterns: RegExp[], options?: { repeat?: boolean; parse?: boolean }): number;
  /** a name removes all its patterns, an id just that one */
  removeChatPattern(nameOrId: string | number): void;
  chatPatterns: unknown[];
  scoreboards: Record<string, ScoreBoard>;
  /** by display slot: 0 or list, 1 or sidebar, 2 or belowName */
  scoreboard: Record<string | number, ScoreBoard>;
  teams: Record<string, Team>;
  bossBars: BossBar[];
  tablist: { header: ChatMessage; footer: ChatMessage };
  once(event: string, listener: (...args: never[]) => void): Bot;
  on(event: 'health' | 'death' | 'forcedMove' | 'physicsTick' | 'move' | 'title_clear', listener: () => void): Bot;
  on(event: 'entitySpawn' | 'entityGone' | 'entityMoved' | 'entityDead' | 'entityEat' | 'entityEatingGrass' | 'entitySwingArm'
    | 'entityCriticalEffect' | 'entityMagicCriticalEffect' | 'entityShakingOffWater' | 'entityTaming' | 'entityTamed',
    listener: (entity: Entity) => void): Bot;
  /** a totem of undying just saved it from dying; bot.entity when it's you */
  on(event: 'entityTotemUsed', listener: (entity: Entity) => void): Bot;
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

export interface ChatMessage {
  /** text with § formatting codes */
  toMotd(language?: Record<string, string>): string;
  /** plain text */
  toString(): string;
}

export interface ScoreBoard {
  name: string;
  title: string;
  /** highest value first */
  items: { name: string; value: number; displayName: ChatMessage }[];
}

export interface Team {
  /** the team's id; name is its display name */
  team: string;
  name: ChatMessage;
  members: string[];
  /** bit flags: 1 friendly fire, 2 see invisible teammates */
  friendlyFire: number;
  nameTagVisibility: string;
  collisionRule: string;
  /** e.g. 'red' */
  color: string;
  prefix: ChatMessage;
  suffix: ChatMessage;
}

export interface BossBar {
  entityUUID: string;
  readonly title: ChatMessage | string;
  /** progress, 0 to 1 */
  health: number;
  color: string;
  dividers: number;
  shouldDarkenSky: boolean;
  isDragonBar: boolean;
  createFog: boolean;
}

export interface MessageBuilder {
  /** JSON text */
  toString(): string;
}
