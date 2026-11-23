import type { Bot, Time } from './api/index.js';
interface WorldState {
  dayTime: string; gameTime: string; doDaylightCycle: boolean; isRaining: boolean;
  rainState: number | null; thunderState: number | null;
}
export function installState(bot: Bot) {
  const time: { [K in keyof Time]: Time[K] | null } = {
    doDaylightCycle: null, bigTime: null, timeOfDay: null,
    day: null, isDay: null, moonPhase: null, bigAge: null, age: null
  };
  // Hydration fills the clock before scripts can see the bot.
  bot.time = time as Time;
  Object.assign(bot, { isRaining: null, rainState: null, thunderState: null });
  let previous: { health?: number; food?: number; foodSaturation?: number; isAlive?: boolean } | undefined;

  function long(value: string, name: string) {
    if (typeof value !== 'string' || !/^-?\d{1,19}$/.test(value)) throw new TypeError(`Missing native ${name} decimal string`);
    const result = BigInt(value);
    if (BigInt.asIntN(64, result) !== result) throw new RangeError(`Native ${name} exceeds signed long`);
    return result;
  }
  function strength(value: number | null, name: string) {
    if (value === null) return null;
    if (!Number.isFinite(value) || value < 0 || value > 1) throw new RangeError(`Invalid native ${name}`);
    return value;
  }

  // Mutate all public fields first. bot.ts emits these tuples only after the rest
  // of the snapshot is hydrated. First hydration establishes state without events.
  return function updateState(next: { worldState: WorldState; body: { health?: number; alive?: boolean };
                                       hands: { food: number; foodSaturation: number } }) {
    const world = next.worldState, body = next.body;
    if (!world || !body || !next.hands) throw new TypeError('State requires worldState, body and hands snapshots');
    const bigTime = long(world.dayTime, 'dayTime'), bigAge = long(world.gameTime, 'gameTime');
    if (typeof world.doDaylightCycle !== 'boolean' || typeof world.isRaining !== 'boolean') {
      throw new TypeError('State requires native daylight-cycle and rain booleans');
    }
    // Native dayTime is already the actual clock, not the packet's sign/sentinel
    // encoding for a stopped clock. In particular, frozen zero remains zero.
    const clock = Number(bigTime);
    const timeOfDay = clock % 24000, day = Math.floor(clock / 24000);
    Object.assign(time, { doDaylightCycle: world.doDaylightCycle, bigTime, timeOfDay,
      day, isDay: timeOfDay >= 0 && timeOfDay < 13000, moonPhase: day % 8, bigAge, age: Number(bigAge) } satisfies Time);
    bot.isRaining = world.isRaining;
    bot.rainState = strength(world.rainState, 'rainState');
    bot.thunderState = strength(world.thunderState, 'thunderState');

    const state = {
      health: Number.isFinite(body.health) ? body.health : undefined,
      food: next.hands.food, foodSaturation: next.hands.foodSaturation,
      isAlive: typeof body.alive === 'boolean' ? body.alive : undefined
    };
    Object.assign(bot, { health: state.health, food: state.food, foodSaturation: state.foodSaturation });
    const events: [string][] = [];
    if (previous) {
      const died = previous.isAlive === true && state.isAlive === false && state.health! <= 0;
      // As in Mineflayer, one 'health' event covers health, food and saturation.
      if (previous.health !== state.health || previous.food !== state.food
          || previous.foodSaturation !== state.foodSaturation || died) events.push(['health']);
      if (died) events.push(['death']);
    }
    previous = state;
    return events;
  };
}
