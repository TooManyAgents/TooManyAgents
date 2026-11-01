import type { Bot } from './api/index.js';
import type { createChatMessageClass } from './chat.js';
type ChatClass = ReturnType<typeof createChatMessageClass>;
type Row = { uuid: string; title: unknown; health: number; dividers: number; color: number; flags: number };
const colors = ['pink', 'blue', 'red', 'green', 'yellow', 'purple', 'white'];
const divisions = [0, 6, 10, 12, 20];

export function installBossBars(bot: Bot, ChatMessage: ChatClass) {
  class BossBar {
    declare entityUUID: string;
    declare health: number
    declare shouldDarkenSky: boolean;
    declare isDragonBar: boolean;
    declare createFog: boolean
    #title!: InstanceType<ChatClass> | string; #dividers!: number; #color!: string;
    constructor(uuid: string, title: unknown, health: number, dividers: number, color: number, flags: number) {
      this.entityUUID = uuid;
      this.title = title;
      this.health = health;
      this.dividers = dividers;
      this.color = color;
      setFlags(this, flags);
    }
    set title(value: unknown) {
      this.#title = value && typeof value === 'object' && 'type' in value && value.type === 'string' && 'value' in value
        ? value.value as string : ChatMessage.fromNotch(value) ?? (typeof value === 'string' ? value : '');
    }
    get title(): InstanceType<ChatClass> | string { return this.#title; }
    set dividers(value: number) { this.#dividers = divisions[value]; }
    get dividers() { return this.#dividers; }
    set color(value: number) { this.#color = colors[value]; }
    get color(): string { return this.#color; }
  }
  function setFlags(bar: BossBar, value: number) {
    bar.shouldDarkenSky = !!(value & 1);
    bar.isDragonBar = !!(value & 2);
    bar.createFog = !!(value & 4);
  }
  const bars = new Map<string, BossBar>(), previous = new Map<string, string>();
  const methods = { get bossBars() { return [...bars.values()]; } } satisfies Pick<Bot, 'bossBars'>;
  Object.defineProperty(bot, 'bossBars', { get: () => methods.bossBars });
  function update(rows: Row[] | undefined) {
    if (!rows) return;
    const present = new Set();
    for (const row of rows) {
      present.add(row.uuid);
      const key = JSON.stringify(row);
      if (previous.get(row.uuid) === key) continue;
      const old = bars.get(row.uuid);
      const bar = old ?? new BossBar(row.uuid, row.title, row.health, row.dividers, row.color, row.flags);
      if (old) {
        const last = JSON.parse(previous.get(row.uuid)!);
        if (JSON.stringify(last.title) !== JSON.stringify(row.title)) bar.title = row.title;
        bar.health = row.health; bar.dividers = row.dividers; bar.color = row.color; setFlags(bar, row.flags);
      }
      bars.set(row.uuid, bar); previous.set(row.uuid, key);
    }
    for (const uuid of bars.keys()) if (!present.has(uuid)) { bars.delete(uuid); previous.delete(uuid); }
  }
  return { update, methods };
}
