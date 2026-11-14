import type { Vec3 } from 'vec3';
import type { Bot, Block, Entity, Particle, AgentInfo } from './index.js';

export interface ChatAPI {
  /** queued; says it in chat to your player, and to other players if your player lets them hear you, split at newlines and 256 characters; only a leading / makes it a command @core */
  chat(text: string | number): void;
  /** says "@Name text" in chat, heard as your chat is, and gives it to that agent as a mention: one line of up to 256 characters. The only way to reach another player's agents, if their player lets them take messages, or to answer one that messaged you. Rejects when it can't be given, or when you've messaged that agent a lot just now @core */
  chat(text: string | number, options: { to: string | AgentInfo | Entity }): Promise<void>;
  /** Send a private message to the named player, or body; another player gets it only if your player lets other players hear you. */
  whisper(username: string, text: string | number): void;
  /** trailing number = timeout ms, default 20000 */
  awaitMessage(...patterns: (string | RegExp | number)[]): Promise<string>;
  on(event: 'message', listener: (message: ChatMessage, position: 'chat' | 'system' | 'game_info', sender: string | null, verified: boolean) => void): Bot;
  on(event: 'messagestr', listener: (message: string, position: 'chat' | 'system' | 'game_info', jsonMsg: ChatMessage, sender: string | null, verified: boolean) => void): Bot;
  /** a player's or body's chat, or a whisper to you; your own chat included */
  on(event: 'chat' | 'whisper', listener: (username: string, message: string, translate: string, jsonMsg: ChatMessage, matches: null) => void): Bot;
  on(event: 'playerJoined' | 'playerLeft', listener: (player: Bot['players'][string]) => void): Bot;
  /** Remove a listener. */
  off(event: string, listener: (...args: never[]) => void): Bot;
  /** Remove your listeners for one event, or all of them. */
  removeAllListeners(event?: string): Bot;
  /** Replace the pages in a writable book. */
  writeBook(slot: number, pages: string[]): Promise<void>;
  /** author ignored; your body signs */
  signBook(slot: number, pages: string[], author: string, title: string): Promise<void>;
  /** Request completions for the supplied text. */
  tabComplete(text: string, assumeCommand?: boolean, sendBlockInSight?: boolean, timeoutMs?: number): Promise<unknown[]>;
  /** Emit a named chat event when a message matches. */
  addChatPattern(name: string, pattern: RegExp, options?: { repeat?: boolean; parse?: boolean }): number;
  /** Emit a named chat event after the patterns match in order. */
  addChatPatternSet(name: string, patterns: RegExp[], options?: { repeat?: boolean; parse?: boolean }): number;
  /** Remove registrations by name or a single registration by ID. */
  removeChatPattern(nameOrId: string | number): void;
  /** Inspect currently registered chat patterns. */
  chatPatterns: unknown[];
  /** Observed scoreboards indexed by name. */
  scoreboards: Record<string, ScoreBoard>;
  /** also list, sidebar, belowName */
  scoreboard: Record<string | number, ScoreBoard>;
  /** Observed teams indexed by team ID. */
  teams: Record<string, Team>;
  /** Boss bars visible to the body. */
  bossBars: BossBar[];
  /** Header and footer shown in the player list. */
  tablist: { header: ChatMessage; footer: ChatMessage };
  /** Listen for the next matching event. */
  once(event: string, listener: (...args: never[]) => void): Bot;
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

export interface ChatMessage {
  /** Render the text with Minecraft formatting codes. */
  toMotd(language?: Record<string, string>): string;
  /** Render the message as plain text. */
  toString(): string;
}

export interface ScoreBoard {
  name: string;
  /** Displayed title. */
  title: string;
  items: { name: string; value: number; displayName: ChatMessage }[];
}

export interface Team {
  /** Team’s protocol identifier. */
  team: string;
  name: ChatMessage;
  /** Names of current team members. */
  members: string[];
  /** Team friendly-fire flags. */
  friendlyFire: number;
  /** Who can see members’ name tags. */
  nameTagVisibility: string;
  /** Which entities collide with members. */
  collisionRule: string;
  /** Display color. */
  color: string;
  /** Text displayed before members’ names. */
  prefix: ChatMessage;
  /** Text displayed after members’ names. */
  suffix: ChatMessage;
}

export interface BossBar {
  /** Identifier of this boss bar. */
  entityUUID: string;
  /** Displayed title. */
  readonly title: ChatMessage | string;
  /** Observed health. */
  health: number;
  /** Display color. */
  color: string;
  /** Number of divisions drawn on the bar. */
  dividers: number;
  /** Whether this boss bar darkens the sky. */
  shouldDarkenSky: boolean;
  /** Whether the bar uses dragon boss presentation. */
  isDragonBar: boolean;
  /** Whether the bar requests fog. */
  createFog: boolean;
}

export interface MessageBuilder {
  /** Serialize the built message as JSON. */
  toString(): string;
}
