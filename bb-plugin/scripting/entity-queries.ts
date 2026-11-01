import type { Bot, Entity } from './api/index.js';

export function installEntityQueries(bot: Bot) {
  const methods = { nearestEntity(match = (_entity: Entity) => true) {
    let closest = null, distance = Number.MAX_VALUE;
    for (const entity of Object.values(bot.entities)) {
      if (entity === bot.entity || !match(entity)) continue;
      const candidate = bot.entity.position.distanceSquared(entity.position);
      if (candidate < distance) { closest = entity; distance = candidate; }
    }
    return closest;
  } } satisfies Pick<Bot, 'nearestEntity'>;
  Object.assign(bot, methods);
  return methods;
}
