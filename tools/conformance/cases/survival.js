// Survival: health, hunger, air, damage, a totem and experience. The agent is mortal here and can't run commands, so
// each setup does to it what the case needs (an effect that keeps working once the script runs) and drops what it
// needs at its feet. Its death is in survival_death.py.
area({
  origin: [800, -60, 2000],
  mode: 'survival',
  setup: ['ride {agent} dismount', 'fill ~-8 ~ ~-8 ~8 ~5 ~8 minecraft:air', 'fill ~-8 ~-1 ~-8 ~8 ~-1 ~8 minecraft:grass_block'],
});

// Back at the origin, healed, fed, and with nothing on or around it.
const fresh = ['difficulty peaceful', 'ride {agent} dismount', 'kill @e[type=minecraft:item,distance=..20]', 'kill @e[type=minecraft:experience_orb,distance=..20]',
  'fill ~-8 ~ ~-8 ~8 ~5 ~8 minecraft:air', 'fill ~-8 ~-1 ~-8 ~8 ~-1 ~8 minecraft:grass_block', 'fill ~-1 ~39 ~-1 ~1 ~39 ~2 minecraft:air',
  'tp {agent} ~ ~ ~ 180 0',
  'effect clear {agent}', 'data merge entity {agent} {Fire:0s,Health:20f}', 'effect give {agent} minecraft:saturation 1 20 true'];
// (The agent's body is a zombie, undead: instant health would hurt it, so health is set outright.)
const drop = (item, count = 1) => `summon minecraft:item ~ ~ ~1 {Item:{id:"minecraft:${item}",count:${count}}}`;
const hands = `NeoForgeData.too_many_agents_hands`;
const until = async (ready, ticks = 100) => { for (let tick = 0; tick < ticks && !ready(); tick += 2) await bot.waitForTicks(2); return ready(); };
const take = async item => { await bot.collect({ matching: item }); await bot.equip(item); };

test('food can\'t be eaten when full', ['bot.consume', 'bot.food', 'bot.equip'], { setup: [...fresh, drop('bread')] }, async t => {
  await take('bread');
  const full = await bot.consume().then(() => null, error => [error.code, error.reason]);
  t.oracle(`data get entity ${bot.entity.uuid} ${hands}.food.foodLevel`, bot.food);
  return { food: bot.food, full };
});

test('hunger lowers food and eating raises it', ['bot.food', 'bot.foodSaturation', 'bot.consume', 'bot.collect', 'bot.event:entityEat'],
  { setup: [...fresh, drop('bread', 2), 'difficulty easy', 'effect give {agent} minecraft:hunger 8 250 true'] }, async t => {
    // Hunger burns the saturation first, then food, which never falls in Peaceful. The next case's setup makes it Peaceful again.
    await until(() => bot.food < 18, 200);
    await until(() => !Object.values(bot.entity.effects).length);
    const hungry = { food: bot.food, saturation: bot.foodSaturation };
    await take('bread');
    const ate = nextEvent('entityEat', { where: e => e === bot.entity });
    await bot.consume();
    await ate;
    t.oracle(`data get entity ${bot.entity.uuid} ${hands}.food.foodLevel`, bot.food);
    t.oracle(`data get entity ${bot.entity.uuid} ${hands}.food.foodSaturationLevel`, Math.floor(bot.foodSaturation));
    return { hungry: hungry.food < 18, ate: bot.food > hungry.food, saturated: bot.foodSaturation > hungry.saturation };
  });

test('withering lowers health, as the game counts it', ['bot.health', 'bot.event:health', 'bot.event:entityHurt', 'Entity.effects'],
  { setup: [...fresh, 'effect give {agent} minecraft:wither 3 2 true'] }, async t => {
    const withering = Object.values(bot.entity.effects).map(e => [e.name, e.amplifier]);
    let lowest = bot.health;
    bot.on('health', () => { lowest = Math.min(lowest, bot.health); });
    await nextEvent('entityHurt', { where: victim => victim === bot.entity });
    await until(() => !Object.values(bot.entity.effects).length);
    const hurt = lowest < 20;
    t.oracle(`data get entity ${bot.entity.uuid} Health`, Math.floor(bot.health));
    return { withering, hurt };
  });

test('a fall hurts', ['bot.health', 'Entity.onGround'], { setup: [...fresh, 'tp {agent} ~ ~12 ~'] }, async t => {
  await until(() => bot.entity.onGround);
  await bot.waitForTicks(2);
  t.oracle(`data get entity ${bot.entity.uuid} Health`, Math.floor(bot.health));
  return { landed: bot.entity.onGround, hurt: bot.health < 20, at: rel(bot.entity.position) };
});

// Under a roof, since rain puts a fire out. (fresh clears it again.)
test('fire burns', ['bot.event:entityHurt', 'Entity.health'], { setup: [...fresh, 'fill ~-1 ~3 ~-1 ~1 ~3 ~1 minecraft:stone',
  'data merge entity {agent} {Fire:200s}'] }, async t => {
  // Healing can outpace a burn between two looks, so the hurt itself is what's seen.
  const [victim] = await nextEvent('entityHurt', { where: victim => victim === bot.entity });
  const health = victim.health;
  // Still burning: 200 ticks outlast the case.
  t.oracle(`execute if data entity ${bot.entity.uuid} {Fire:-1s}`, false);
  return { burnt: health < 20 };
});

// The agent's zombie body is undead, and the undead breathe under water: its air never runs low (see entities.js).

// The agent stands 40 blocks up on a two-block ledge with a totem; it takes it, then walks off.
test('a totem of undying saves the agent from a fall', ['bot.event:entityTotemUsed', 'bot.setControlState'],
  { setup: [...fresh, 'fill ~ ~39 ~ ~ ~39 ~1 minecraft:glass', 'tp {agent} ~ ~40 ~ 180 0',
    'summon minecraft:item ~ ~40 ~1 {Item:{id:"minecraft:totem_of_undying",count:1}}'] }, async t => {
    const totems = `execute if data entity ${bot.entity.uuid} ${hands}.inventory[{id:"minecraft:totem_of_undying"}]`;
    await bot.collect({ matching: 'totem_of_undying' });
    await bot.equip('totem_of_undying', 'off-hand');
    const before = bot.inventory.slots.filter(item => item?.name === 'totem_of_undying').length;
    const saved = nextEvent('entityTotemUsed', { where: e => e === bot.entity, ms: 20000 });
    await bot.look(0, 0);
    bot.setControlState('forward', true);
    await saved;
    bot.clearControlStates();
    await bot.waitForTicks(2);
    const after = bot.inventory.slots.filter(item => item?.name === 'totem_of_undying').length;
    t.oracle(totems, after);
    t.oracle(`execute if entity ${bot.entity.uuid}`);
    return { used: before - after, alive: bot.health > 0, effects: Object.values(bot.entity.effects).map(e => e.name).sort() };
  });

// A ring two blocks out and two high around the agent's cell, with no gap: built on foot from inside, it shuts the agent in.
test('a build done on foot that shuts the agent in says so', ['bot.build', 'BuildResult.stopped', 'BuildResult.placed', 'BuildResult.note'],
  { setup: [...fresh, drop('cobblestone', 33)] }, async t => {
    await bot.collect({ matching: 'cobblestone' });
    await bot.moveTo(at(0, 0, 0));
    const outside = await bot.build([[origin.x + 3, origin.y, origin.z, 'cobblestone']]);
    const ring = [];
    for (let dx = -2; dx <= 2; dx++) for (let dz = -2; dz <= 2; dz++)
      if (Math.abs(dx) === 2 || Math.abs(dz) === 2) for (const dy of [0, 1]) ring.push([dx, dy, dz]);
    const inside = await bot.build(ring.map(([dx, dy, dz]) => [origin.x + dx, origin.y + dy, origin.z + dz, 'cobblestone']));
    for (const [dx, dy, dz] of ring) t.oracle(`execute if block ~${dx} ~${dy} ~${dz} minecraft:cobblestone`);
    t.oracle(`execute as ${bot.entity.uuid} if entity @s[x=${origin.x - 1},y=${origin.y},z=${origin.z - 1},dx=2,dy=0,dz=2]`);
    return { outside: [outside.stopped, outside.note ?? null],
      inside: [inside.stopped, inside.placed, typeof inside.note === 'string' && inside.note.length > 0] };
  });

test('experience orbs raise the level', ['bot.experience', 'Experience.level', 'Experience.points', 'Experience.progress'],
  { setup: [...fresh, 'summon minecraft:experience_orb ~3 ~ ~ {Value:30}'] }, async t => {
    const before = { ...bot.experience };
    await bot.moveTo(at(3, 0, 0));
    await until(() => bot.experience.points >= before.points + 30);
    const { level, points, progress } = bot.experience;
    t.oracle(`data get entity ${bot.entity.uuid} ${hands}.XpTotal`, points);
    t.oracle(`data get entity ${bot.entity.uuid} ${hands}.XpLevel`, level);
    t.oracle(`data get entity ${bot.entity.uuid} ${hands}.XpP 1000`, Math.floor(progress * 1000));
    return { gained: points - before.points };
  });
