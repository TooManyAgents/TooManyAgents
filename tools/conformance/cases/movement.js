// Movement: walking, looking, direct controls, vehicles, gliding, sleeping and fishing. The agent starts each case
// at the origin on grass, in Creative + commands; it compares where moves end, never the way there.
area({
  origin: [400, -60, 2000],
  mode: 'creative_commands',
  setup: ['fill ~-12 ~ ~-12 ~12 ~8 ~12 minecraft:air', 'fill ~-12 ~-1 ~-12 ~12 ~-1 ~12 minecraft:grass_block'],
});

// The few command forms that changed after 1.21.1: item components became SNBT, the horse's saddle slot was renamed and
// SleepingX, Y and Z became one sleeping_pos (1.21.5), and each boat wood became its own entity (1.21.2).
const old = bot.version === '1.21.1';
const forms = old
  ? { lureRod: 'fishing_rod[enchantments={levels:{"minecraft:lure":3}}]', saddle: 'horse.saddle', boat: 'minecraft:boat', sleepingX: 'SleepingX' }
  : { lureRod: 'fishing_rod[enchantments={"minecraft:lure":3}]', saddle: 'saddle', boat: 'minecraft:oak_boat', sleepingX: 'sleeping_pos[0]' };

const clear = ['ride {agent} dismount', 'kill @e[tag=conf]', 'kill @e[type=minecraft:item,distance=..40]', 'fill ~-12 ~ ~-12 ~12 ~8 ~12 minecraft:air',
  'fill ~-12 ~-1 ~-12 ~12 ~-1 ~12 minecraft:grass_block', 'tp {agent} ~ ~ ~ 180 0'];
// The agent stands in this cell, as the game has it. (Selector coordinates are exact; a command's whole ones are block centres.)
const standsIn = position => { const p = position.floored(); return `execute as ${bot.entity.uuid} if entity @s[x=${p.x},y=${p.y},z=${p.z},dx=0,dy=0,dz=0]`; };
const near = (name, dx, dz) => bot.nearestEntity(e => e.name === name && e.position.distanceTo(at(dx, 0, dz)) < 1.5);
const hold = async (name, count = 1) => {
  bot.setQuickBarSlot(0);
  await bot.creative.clearInventory();
  await bot.creative.setInventorySlot(36, new Item(name, count));
  await bot.waitForTicks(1);
};
const failure = promise => promise.then(() => null, error => error.code);

test('moveTo walks to a cell', ['bot.moveTo', 'bot.entity', 'Entity.position', 'Entity.onGround'],
  { setup: [...clear, 'fill ~6 ~ ~-1 ~6 ~ ~1 minecraft:stone', 'setblock ~8 ~-1 ~3 minecraft:gold_block'] }, async t => {
    await bot.moveTo(at(8, 0, 3));
    t.oracle(standsIn(bot.entity.position));
    t.oracle(`execute as ${bot.entity.uuid} at @s if block ~ ~-1 ~ minecraft:gold_block`);
    return { at: rel(bot.entity.position), onGround: bot.entity.onGround };
  });

// Walks in glass corridors, so the only way is the one under test.
const corridor = (z, length) => [`fill ~0 ~ ~${z - 2} ~${length} ~5 ~${z - 2} minecraft:glass`, `fill ~0 ~ ~${z + 2} ~${length} ~5 ~${z + 2} minecraft:glass`,
  `fill ~${length} ~ ~${z - 1} ~${length} ~5 ~${z + 1} minecraft:glass`];
const walk = async goal => { const plan = await bot.findPath(goal); const code = await failure(bot.moveTo(goal));
  return { plan: [plan.status, rel(plan.end)], code, at: rel(bot.entity.position) }; };
const land = async () => { for (let tick = 0; tick < 20 && !bot.entity.onGround; tick++) await bot.waitForTicks(1); };
// The game's answer to a check made mid-case; t.oracle runs only after it.
const holds = async command => (await bot.command(command)).results[0]?.success === true;

test('moveTo climbs a flight of stairs and comes back down', ['bot.moveTo', 'bot.findPath'],
  { setup: [...clear, ...corridor(0, 8), 'fill ~2 ~ ~-1 ~2 ~ ~1 minecraft:oak_stairs[facing=east]', 'fill ~3 ~ ~-1 ~3 ~ ~1 minecraft:stone',
    'fill ~3 ~1 ~-1 ~3 ~1 ~1 minecraft:oak_stairs[facing=east]', 'fill ~4 ~ ~-1 ~4 ~1 ~1 minecraft:stone',
    'fill ~4 ~2 ~-1 ~4 ~2 ~1 minecraft:oak_stairs[facing=east]', 'fill ~5 ~ ~-1 ~7 ~2 ~1 minecraft:stone'] }, async t => {
    const up = await walk(at(6, 3, 0));
    const onPlatform = await holds(standsIn(at(6, 3, 0)));
    const down = await walk(at(0, 0, 0));
    t.oracle(standsIn(at(0, 0, 0)));
    return { up, onPlatform, down };
  });

// A walk steps up one block, not two, and never jumps: a gap between platforms two high is as good as a wall.
test('moveTo steps up one block, not two, and does not jump a gap', ['bot.moveTo', 'bot.findPath'],
  { setup: [...clear, ...corridor(-6, 10), 'fill ~3 ~ ~-7 ~4 ~ ~-5 minecraft:stone', ...corridor(6, 10), 'fill ~3 ~ ~5 ~4 ~1 ~7 minecraft:stone',
    'fill ~-10 ~ ~-1 ~-7 ~1 ~1 minecraft:stone', 'fill ~-5 ~ ~-1 ~-2 ~1 ~1 minecraft:stone'] }, async t => {
    const two = await walk(at(8, 0, 6));
    await bot.command(`tp @s ${xyz(at(0, 0, -6))}`);
    await land();
    const one = await walk(at(8, 0, -6));
    const over = await holds(standsIn(at(8, 0, -6)));
    await bot.command(`tp @s ${xyz(at(-9, 2, 0))}`);
    await land();
    const gap = await walk(at(-3, 2, 0));
    t.oracle(standsIn(at(-3, 2, 0)), false);
    return { one, over, two, gap };
  });

// A walk's goal is at most 64 blocks away: one 65 off is refused before moving, and one 64 along open ground is reached.
test('moveTo and findPath reach 64 blocks, and refuse a goal past 64', ['bot.moveTo', 'bot.findPath'],
  { setup: [...clear, 'fill ~-32 ~ ~-14 ~34 ~3 ~-14 minecraft:air', 'fill ~-32 ~-1 ~-14 ~34 ~-1 ~-14 minecraft:grass_block'] }, async t => {
    await bot.command(`tp @s ${xyz(at(-31, 0, -14))}`);
    await land();
    const plan = await bot.findPath(at(33, 0, -14));
    const code = await failure(bot.moveTo(at(34, 0, -14)));
    const refused = await holds(standsIn(at(-31, 0, -14)));
    const reached = await failure(bot.moveTo(at(33, 0, -14)));
    t.oracle(standsIn(at(33, 0, -14)));
    return { plan: [plan.status, rel(plan.end), plan.path.length], code, refused, reached };
  });

// Fills air above grass over a box of cells from the origin, clearing what a case built outside the area.
const reset = async (x1, z1, x2, z2) => {
  await bot.command(`fill ${xyz(at(x1, 0, z1))} ${xyz(at(x2, 4, z2))} minecraft:air`);
  await bot.command(`fill ${xyz(at(x1, -1, z1))} ${xyz(at(x2, -1, z2))} minecraft:grass_block`);
};

// A walk's way there may be longer than its goal is far, up to 96 blocks: 57 round two walls to a goal 50 off, while a
// goal 2 off at the far end of a lane 122 long is out of reach, and the failure says that length was why.
test('moveTo walks a long way round walls, but not past 96 blocks', ['bot.moveTo', 'bot.findPath'],
  { setup: [...clear, 'fill ~-25 ~ ~-7 ~25 ~3 ~7 minecraft:air', 'fill ~-25 ~-1 ~-7 ~25 ~-1 ~7 minecraft:grass_block',
    'fill ~-5 ~ ~-6 ~-5 ~2 ~6 minecraft:glass', 'fill ~15 ~ ~-6 ~15 ~2 ~6 minecraft:glass',
    'fill ~-31 ~-1 ~-23 ~32 ~2 ~-19 minecraft:glass', 'fill ~-30 ~ ~-22 ~31 ~2 ~-20 minecraft:air', 'fill ~-30 ~-1 ~-22 ~31 ~-1 ~-20 minecraft:grass_block',
    'fill ~-30 ~ ~-21 ~30 ~2 ~-21 minecraft:glass'] }, async t => {
    await bot.command(`tp @s ${xyz(at(-25, 0, 0))}`);
    await land();
    const walls = await walk(at(25, 0, 0));
    await bot.command(`tp @s ${xyz(at(-29, 0, -22))}`);
    await land();
    const plan = await bot.findPath(at(-29, 0, -20));
    const message = await bot.moveTo(at(-29, 0, -20)).then(() => '', error => error.message);
    const stayed = await holds(standsIn(at(-29, 0, -22)));
    await bot.command(`tp @s ${xyz(at(0, 0, 0))}`);
    await reset(-25, -7, 25, 7);
    await reset(-31, -23, 32, -19);
    return { walls, lane: [plan.status, message.includes('within the 96 blocks a walk goes'), stayed] };
  });

// Water costs three times as much as land, so a walk swims where going round is much longer, from open ground too, where
// vanilla's search runs out on dry land before it has swum five blocks. The river's ends are closed, so going round is far.

// Whether the agent has been in water since this was called.
const swimming = () => { const seen = { swam: false }; bot.on('physicsTick', () => { seen.swam ||= bot.entity.isInWater; }); return seen; };

test('moveTo swims across a river eight wide from open ground', ['bot.moveTo', 'bot.findPath', 'Entity.isInWater'],
  { setup: [...clear, 'fill ~2 ~-3 ~-12 ~9 ~-1 ~12 minecraft:water', 'fill ~2 ~ ~-13 ~9 ~3 ~-13 minecraft:glass', 'fill ~2 ~ ~13 ~9 ~3 ~13 minecraft:glass'] }, async t => {
    const seen = swimming();
    const river = await walk(at(11, 0, 0));
    t.oracle(standsIn(at(11, 0, 0)));
    const result = { river, swam: seen.swam };
    await reset(2, -13, 9, -13);
    await reset(2, 13, 9, 13);
    return result;
  });

test('moveTo swims out to an island ten off an open shore', ['bot.moveTo', 'bot.findPath', 'Entity.isInWater'],
  { setup: [...clear, 'fill ~-10 ~-3 ~-10 ~12 ~-1 ~10 minecraft:water', 'fill ~0 ~-3 ~-1 ~2 ~-1 ~1 minecraft:stone', 'tp {agent} ~-11 ~ ~ 180 0'] }, async t => {
    await land();
    const seen = swimming();
    const island = await walk(at(1, 0, 0));
    t.oracle(standsIn(at(1, 0, 0)));
    return { island, swam: seen.swam };
  });

// A walk takes a dry way round that is not much longer: a bridge three off the line rather than the river.
test('moveTo crosses a bridge a short way off rather than swim', ['bot.moveTo', 'bot.findPath', 'Entity.isInWater'],
  { setup: [...clear, 'fill ~2 ~-3 ~-12 ~9 ~-1 ~12 minecraft:water', 'fill ~2 ~-1 ~3 ~9 ~-1 ~3 minecraft:oak_planks'] }, async t => {
    const seen = swimming();
    const bridge = await walk(at(11, 0, 0));
    t.oracle(standsIn(at(11, 0, 0)));
    return { bridge, swam: seen.swam };
  });

test('moveTo and findPath into a sealed box', ['bot.moveTo', 'bot.findPath'],
  { setup: [...clear, 'fill ~5 ~-1 ~-1 ~7 ~2 ~1 minecraft:glass hollow'] }, async t => {
    const inside = at(6, 0, 0), open = at(-4, 0, 2);
    const sealed = await bot.findPath(inside), clear = await bot.findPath(open);
    const code = await failure(bot.moveTo(inside));
    t.oracle(standsIn(inside), false);
    t.oracle(`execute if block ${xyz(inside)} minecraft:air`);
    return { sealed: [sealed.status, sealed.distance > 0], clear: [clear.status, rel(clear.end), clear.distance, rel(clear.path.at(-1))],
      code };
  });

test('stopMoving stops a walk, and a second walk is refused', ['bot.moveTo', 'bot.stopMoving'], { setup: clear }, async t => {
  const far = at(0, 0, 12);
  const walk = failure(bot.moveTo(far));
  await bot.waitForTicks(5);
  const second = await failure(bot.moveTo(at(0, 0, -12)));
  await bot.stopMoving();
  const stopped = await walk;
  t.oracle(standsIn(far), false);
  return { stopped, second };
});

test('approach comes within reach of a block', ['bot.approach'], { setup: [...clear, 'setblock ~10 ~ ~ minecraft:chest'] }, async t => {
  const chest = bot.blockAt(at(10, 0, 0));
  await bot.approach(chest);
  t.oracle(`execute positioned ${xyz(chest.position)} if entity @e[type=minecraft:${bot.entity.name},name=${bot.username},distance=..5.5]`);
  // In reach: opening it doesn't walk.
  await (await bot.openContainer(chest)).close();
  return { nearChest: bot.entity.eyePosition.distanceTo(chest.position.offset(0.5, 0.5, 0.5)) < 5 };
});

test('approach comes within reach of a creature', ['bot.approach'],
  { setup: [...clear, 'summon minecraft:cow ~-9 ~ ~-6 {Tags:["conf"],NoAI:1b}'] }, async t => {
    const cow = near('cow', -9, -6);
    await bot.approach(cow);
    t.oracle(`execute as ${cow.uuid} at @s if entity @e[type=minecraft:${bot.entity.name},name=${bot.username},distance=..4]`);
    return { nearCow: bot.entity.position.distanceTo(cow.position) < 4 };
  });

test('pillarUp climbs on the held block', ['bot.pillarUp'], { setup: clear }, async t => {
  await hold('dirt', 16);
  const top = await bot.pillarUp(3);
  t.oracle(`execute if block ~ ~ ~ minecraft:dirt`);
  t.oracle(`execute if block ~ ~2 ~ minecraft:dirt`);
  t.oracle(standsIn(top));
  return { top: rel(top), at: rel(bot.entity.position) };
});

test('collect picks up dropped items by match', ['bot.collect', 'Gathered.collected', 'Gathered.missed', 'bot.event:playerCollect'],
  { setup: [...clear, 'summon minecraft:item ~4 ~ ~2 {Tags:["conf"],Item:{id:"minecraft:apple",count:3}}',
    'summon minecraft:item ~-3 ~ ~4 {Tags:["conf"],Item:{id:"minecraft:bread",count:2}}',
    'fill ~-7 ~ ~-7 ~-5 ~2 ~-5 minecraft:glass hollow', 'summon minecraft:item ~-6 ~ ~-6 {Tags:["conf"],Item:{id:"minecraft:apple",count:1}}'] },
  async t => {
    await bot.creative.clearInventory();
    const picked = [];
    bot.on('playerCollect', (collector, item) => { if (collector === bot.entity) picked.push(item.getDroppedItem()?.name); });
    const apples = await bot.collect({ matching: 'apple' });
    const rest = await bot.collect({ maxDistance: 8 });
    const inventory = `data get entity ${bot.entity.uuid} NeoForgeData.too_many_agents_hands.inventory`;
    for (const { name, count } of [...apples.collected, ...rest.collected])
      t.oracle(`${inventory}[{id:"minecraft:${name}"}].count`, count);
    return { apples: apples.collected, missed: apples.missed.map(m => [m.name, rel(m.position), m.reason.split(':').slice(0, 2).join(':')]), rest: rest.collected,
      picked: picked.sort() };
  });

test('look and lookAt turn as the game has it', ['bot.look', 'bot.lookAt', 'Entity.yaw', 'Entity.pitch'], { setup: clear }, async t => {
  await bot.look(Math.PI / 2, 0.5);   // west, up
  const west = { yaw: bot.entity.yaw, pitch: bot.entity.pitch };
  await bot.lookAt(bot.entity.eyePosition.offset(0, 0, 5));   // south, level
  const degrees = Math.round(180 - bot.entity.yaw * 180 / Math.PI);
  t.oracle(`data get entity ${bot.entity.uuid} Rotation[0]`, degrees);
  t.oracle(`data get entity ${bot.entity.uuid} Rotation[1]`, Math.round(-bot.entity.pitch * 180 / Math.PI));
  return { west: [Math.round(west.yaw * 100) / 100, Math.round(west.pitch * 100) / 100], south: (degrees + 360) % 360 };
});

test('controls walk, jump and sneak', ['bot.setControlState', 'bot.getControlState', 'bot.clearControlStates', 'Entity.velocity',
  'Entity.crouching', 'bot.event:move'], { setup: clear }, async t => {
  await bot.look(0, 0);   // north
  const moved = nextEvent('move');
  bot.setControlState('forward', true);
  await moved;
  await bot.waitForTicks(10);
  const walking = { forward: bot.getControlState('forward'), northward: bot.entity.velocity.z < 0 };
  bot.clearControlStates();
  await bot.waitForTicks(5);
  bot.setControlState('jump', true);
  let rose = false;
  for (let tick = 0; tick < 10 && !rose; tick++) { await bot.waitForTicks(1); rose = bot.entity.position.y > origin.y + 0.5; }
  bot.setControlState('jump', false);
  bot.setControlState('sneak', true);
  await bot.waitForTicks(5);
  const crouching = bot.entity.crouching;
  bot.clearControlStates();
  await bot.waitForTicks(10);
  t.oracle(standsIn(bot.entity.position));
  return { walking, rose, crouching, released: bot.getControlState('sneak'), north: rel(bot.entity.position)[2] < 0,
    standing: bot.entity.crouching };
});

test('a teleport is a forced move', ['bot.event:forcedMove', 'bot.event:physicsTick'], { setup: clear }, async t => {
  let ticks = 0;
  bot.on('physicsTick', () => ticks++);
  const forced = nextEvent('forcedMove');
  await bot.command(`tp @s ${xyz(at(3, 0, -3))}`);
  await forced;
  await bot.waitForTicks(5);
  t.oracle(standsIn(bot.entity.position));
  return { at: rel(bot.entity.position), ticked: ticks >= 5 };
});

const riding = (type) => `execute as ${bot.entity.uuid} on vehicle if entity @s[type=${type}]`;

test('a boat on water mounts, steers and dismounts', ['bot.mount', 'bot.moveVehicle', 'bot.dismount', 'bot.vehicle', 'Entity.vehicle',
  'Entity.passengers'], { setup: [...clear, 'fill ~-3 ~-1 ~2 ~3 ~-1 ~10 minecraft:water', `summon ${forms.boat} ~ ~-0.5 ~3 {Tags:["conf"]}`] },
  async t => {
    await bot.creative.clearInventory();
    const boat = bot.nearestEntity(e => e.position.distanceTo(at(0, 0, 3)) < 1.5 && e.type !== 'mob');
    await bot.approach(boat);
    bot.mount(boat);
    await bot.waitForTicks(5);
    const mounted = { vehicle: bot.vehicle === boat, entityVehicle: bot.entity.vehicle === boat, rider: boat.passengers[0] === bot.entity };
    const start = boat.position.clone();
    await bot.look(Math.PI, 0);   // south, down the pool
    bot.moveVehicle(0, 1);
    await bot.waitForTicks(30);
    bot.moveVehicle(0, 0);
    const moved = boat.position.distanceTo(start) > 2;
    bot.dismount();
    await bot.waitForTicks(5);
    t.oracle(riding(forms.boat), false);
    return { mounted, moved, after: bot.vehicle };
  });

test('a saddled horse carries the agent forward', ['bot.mount', 'bot.moveVehicle', 'bot.vehicle'],
  { setup: [...clear, 'summon minecraft:horse ~-4 ~ ~-3 {Tags:["conf"]}', 'data merge entity @e[type=minecraft:horse,tag=conf,limit=1] {Tame:1b}',
    `item replace entity @e[type=minecraft:horse,tag=conf] ${forms.saddle} with minecraft:saddle`] }, async t => {
    // Mounting with something in hand would use it on the horse.
    await bot.creative.clearInventory();
    const horse = near('horse', -4, -3);
    await bot.approach(horse);
    bot.mount(horse);
    await bot.waitForTicks(5);
    t.oracle(riding('minecraft:horse'));
    const start = horse.position.clone();
    await bot.look(0, 0);   // north
    bot.moveVehicle(0, 1);
    await bot.waitForTicks(20);
    bot.moveVehicle(0, 0);
    // Still riding: the oracle sees it, and the next case's setup dismounts.
    // 1.21.1 flags a saddled horse; from 1.21.5 the saddle is its equipment.
    const saddled = old ? !!(horse.metadata[bot.registry.entitiesByName.horse.metadataKeys.indexOf('flags')] & 4) : horse.equipment[7]?.name === 'saddle';
    return { vehicle: bot.vehicle?.name, saddled, north: horse.position.z < start.z - 2 };
  });

test('moveTo rides a saddled horse there, and a pig without its stick refuses', ['bot.mount', 'bot.moveTo', 'bot.vehicle'],
  { setup: [...clear, 'summon minecraft:horse ~-4 ~ ~-3 {Tags:["conf"]}', 'data merge entity @e[type=minecraft:horse,tag=conf,limit=1] {Tame:1b}',
    `item replace entity @e[type=minecraft:horse,tag=conf] ${forms.saddle} with minecraft:saddle`,
    // Before 1.21.5 a pig's saddle is a flag.
    old ? 'summon minecraft:pig ~4 ~ ~-3 {Tags:["conf"],Saddle:1b}' : 'summon minecraft:pig ~4 ~ ~-3 {Tags:["conf"],equipment:{saddle:{id:"minecraft:saddle",count:1}}}'] }, async t => {
    await bot.creative.clearInventory();
    const horse = near('horse', -4, -3), pig = near('pig', 4, -3);
    await bot.approach(horse);
    bot.mount(horse);
    await bot.waitForTicks(5);
    await bot.moveTo(at(8, 0, 6));
    // A horse is wider than a block: it stands in the cell with its middle on the cell's far corner.
    // Written with decimals, the command's point is that corner, not a block centre.
    const corner = at(9, 0, 7), horseThere = await holds(`execute positioned ${corner.x}.0 ${corner.y}.0 ${corner.z}.0 if entity @e[type=minecraft:horse,tag=conf,distance=..0.75]`);
    const rode = bot.vehicle === horse && await holds(riding('minecraft:horse'));
    bot.dismount();
    await bot.waitForTicks(5);
    await bot.approach(pig);
    bot.mount(pig);
    await bot.waitForTicks(5);
    t.oracle(riding('minecraft:pig'));
    const refused = await bot.moveTo(at(0, 0, 6)).then(() => null, error => error.message.match(/dismount_before_navigation\S*( \S+)?/)?.[0]);
    return { horseThere, rode, refused };
  });

test('a minecart takes the agent and lets it off', ['bot.mount', 'bot.dismount', 'bot.vehicle', 'Entity.passengers'],
  { setup: [...clear, 'fill ~3 ~ ~-6 ~3 ~ ~-1 minecraft:rail', 'summon minecraft:minecart ~3 ~ ~-2 {Tags:["conf"]}'] }, async t => {
    await bot.creative.clearInventory();
    const cart = near('minecart', 3, -2);
    await bot.approach(cart);
    bot.mount(cart);
    await bot.waitForTicks(5);
    const riders = cart.passengers.map(e => e === bot.entity);
    const vehicle = bot.vehicle?.name;
    bot.dismount();
    await bot.waitForTicks(5);
    t.oracle(riding('minecraft:minecart'), false);
    t.oracle(`execute as ${cart.uuid} on passengers if entity @s`, false);
    return { vehicle, riders, after: bot.vehicle, passengersAfter: cart.passengers.length };
  });

test('mount is refused by a minecart someone is in', ['bot.mount', 'bot.vehicle'],
  { setup: [...clear, 'fill ~3 ~ ~-6 ~3 ~ ~-1 minecraft:rail', 'summon minecraft:minecart ~3 ~ ~-2 {Tags:["conf"]}',
    'summon minecraft:chicken ~3 ~ ~-2 {Tags:["conf"],NoAI:1b}',
    'ride @e[type=minecraft:chicken,tag=conf,limit=1] mount @e[type=minecraft:minecart,tag=conf,limit=1]'] }, async t => {
    await bot.creative.clearInventory();
    const cart = near('minecart', 3, -2);
    await bot.approach(cart);
    bot.mount(cart);
    // A control the game refused is reported at the next call.
    const refused = await bot.waitForTicks(5).then(() => null, error => [error.code, error.reason]);
    t.oracle(riding('minecraft:minecart'), false);
    t.oracle(`execute as ${cart.uuid} on passengers if entity @s[type=minecraft:chicken]`);
    return { refused, vehicle: bot.vehicle, riders: cart.passengers.map(e => e.name) };
  });

test('elytraFly glides from a height and a rocket boosts it', ['bot.elytraFly', 'Entity.elytraFlying', 'bot.fireworkRocketDuration'],
  { setup: clear }, async t => {
    await hold('firework_rocket', 4);
    await bot.creative.setInventorySlot(6, new Item('elytra', 1));
    // Up only once equipped: a body that fell while the inventory was set, as it can under load, glided from too low to last.
    await bot.command('tp @s ~ ~20 ~ 180 0');
    for (let tick = 0; tick < 20 && bot.entity.onGround; tick++) await bot.waitForTicks(1);
    await bot.waitForTicks(4);
    await bot.elytraFly();
    await bot.waitForTicks(2);
    // Gliding is a moment; the game is asked while it lasts.
    const game = (await bot.command('data get entity @s FallFlying')).results[0].result;
    const gliding = bot.entity.elytraFlying;
    bot.activateItem();
    let boost = 0;
    for (let tick = 0; tick < 10 && !boost; tick++) { await bot.waitForTicks(1); boost = bot.fireworkRocketDuration; }
    for (let tick = 0; tick < 200 && !bot.entity.onGround; tick += 2) await bot.waitForTicks(2);
    // The glide ends on the body's next tick on the ground.
    await bot.waitForTicks(2);
    t.oracle(`data get entity ${bot.entity.uuid} FallFlying`, bot.entity.elytraFlying ? 1 : 0);
    return { worn: bot.entity.equipment[4]?.name, gliding, game, boosted: boost > 0, landed: bot.entity.onGround,
      after: bot.entity.elytraFlying };
  });

test('sleep in a bed at night, wake, and be refused by day', ['bot.sleep', 'bot.wake', 'Entity.isSleeping'],
  { setup: [...clear, 'setblock ~3 ~ ~ minecraft:red_bed[facing=east,part=foot]', 'setblock ~4 ~ ~ minecraft:red_bed[facing=east,part=head]',
    // A thunderstorm would let it sleep by day.
    'time set 18000', 'weather clear'] }, async t => {
    try {
      const bed = bot.blockAt(at(3, 0, 0));
      await bot.approach(bed);
      await bot.sleep(bed);
      await bot.waitForTicks(2);
      const asleep = bot.entity.isSleeping;
      const game = (await bot.command(`data get entity @s ${forms.sleepingX}`)).results[0];
      await bot.wake();
      await bot.waitForTicks(2);
      const awake = bot.entity.isSleeping;
      await bot.command('time set 6000');
      const byDay = await failure(bot.sleep(bed));
      t.oracle(`execute if data entity ${bot.entity.uuid} ${forms.sleepingX}`, false);
      return { asleep, inBed: game.success && game.result === bed.position.x + 1, awake, byDay };
    } finally { await bot.command('time set 6000'); }
  });

// A pool, and a Lure III rod from a chest: a bite comes within 15 s.
test('fish catches something', ['bot.fish'],
  { setup: [...clear, 'fill ~-2 ~-3 ~2 ~2 ~-1 ~6 minecraft:water', 'setblock ~-3 ~ ~ minecraft:chest',
    `item replace block ~-3 ~ ~ container.0 with minecraft:${forms.lureRod}`] }, async t => {
    await bot.creative.clearInventory();
    await bot.take(at(-3, 0, 0), 'fishing_rod', 1);
    await bot.equip('fishing_rod');
    await bot.lookAt(at(0.5, -1, 4.5));
    const caught = nextEvent('playerCollect', { where: (collector, item) => collector === bot.entity && item.name === 'item', ms: 40000 });
    await bot.fish();
    await caught;
    await bot.waitForTicks(2);
    // The rod and the catch.
    t.oracle(`execute if data entity ${bot.entity.uuid} NeoForgeData.too_many_agents_hands.inventory[1]`);
    return { kinds: bot.inventory.items().length };
  });
