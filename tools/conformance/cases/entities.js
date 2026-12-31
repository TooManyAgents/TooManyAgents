// Entities: what the agent reads of creatures and objects around it, and what it does to them. The agent stands at the
// origin on grass, in Creative + commands (so it can't be hurt). Everything summoned is tagged conf; each case clears them first.
area({
  origin: [200, -60, 2000],
  mode: 'creative_commands',
  setup: ['difficulty peaceful', 'fill ~-8 ~ ~-8 ~8 ~5 ~8 minecraft:air', 'fill ~-8 ~-1 ~-8 ~8 ~-1 ~8 minecraft:grass_block'],
});

// The few command forms that changed after 1.21.1: item components became SNBT (1.21.5), each boat wood became its own
// entity and attributes lost their generic. prefix (1.21.2).
const old = bot.version === '1.21.1';
const forms = old
  ? { nameTag: `name_tag[custom_name='"Rex"']`,
      boat: ['summon minecraft:boat ~6 ~ ~6 {Tags:["conf"]}', 'data merge entity @e[type=minecraft:boat,tag=conf,limit=1] {Type:"spruce"}'],
      speed: 'minecraft:generic.movement_speed', carried: name => `{Name:"minecraft:${name}"}` }
  : { nameTag: 'name_tag[custom_name="Rex"]',
      boat: ['summon minecraft:spruce_boat ~6 ~ ~6 {Tags:["conf"]}'], speed: 'minecraft:movement_speed', carried: name => `"minecraft:${name}"` };
// A synchronized value by its name: keys differ between versions (26.3 adds age_locked after baby, for one).
const meta = (entity, name) => {
  const key = bot.registry.entitiesByName[entity.name].metadataKeys.indexOf(name);
  if (key < 0) throw new Error(`${entity.name} has no synchronized ${name}`);
  return entity.metadata[key];
};
const boatWood = boat => old ? ['oak', 'spruce', 'birch', 'jungle', 'acacia', 'cherry', 'dark_oak', 'mangrove', 'bamboo'][boat.metadata[11] ?? 0]
  : boat.name.replace(/_(chest_)?(boat|raft)$/, '');

// Peaceful again after a case that needed monsters: they stay until its oracles have run. The agent back at the
// origin, where a chase may have left it elsewhere.
const clear = ['difficulty peaceful', 'tp {agent} ~ ~ ~', 'kill @e[tag=conf]', 'kill @e[type=minecraft:item,distance=..40]', 'kill @e[type=minecraft:experience_orb,distance=..40]',
  'kill @e[type=minecraft:arrow,distance=..60]', 'fill ~-8 ~ ~-8 ~8 ~5 ~8 minecraft:air', 'fill ~-8 ~-1 ~-8 ~8 ~-1 ~8 minecraft:grass_block'];
// A still creature at (dx, 0, dz), then its own data.
const summon = (kind, dx, dz, data, dy = 0) => [`summon minecraft:${kind} ~${dx} ~${dy} ~${dz} {Tags:["conf"],NoAI:1b}`,
  ...(data ? [`data merge entity @e[type=minecraft:${kind},tag=conf,limit=1] ${data}`] : [])];
const near = (name, dx, dz) => bot.nearestEntity(e => e.name === name && e.position.distanceTo(at(dx, 0, dz)) < 1.5);
const stateName = id => Object.values(bot.registry.blocksByName).find(block => block.minStateId <= id && id <= block.maxStateId).name;
const native = (registry, id) => bot.nativeRegistries[`minecraft:${registry}`][id].replace('minecraft:', '');
const intArray = uuid => `[I;${uuid.replace(/-/g, '').match(/.{8}/g).map(hex => parseInt(hex, 16) | 0).join(',')}]`;
// Holds one of name in the first hotbar slot, the rest of the inventory empty.
const hold = async (name, count = 1) => {
  bot.setQuickBarSlot(0);
  await bot.creative.clearInventory();
  await bot.creative.setInventorySlot(36, new Item(name, count));
  await bot.waitForTicks(1);
};
// A dead creature stays a second, falling over, before it is gone.
const buried = () => bot.waitForTicks(25);

test('a creature reads back as the game has it', ['bot.nearestEntity', 'bot.entities', 'Entity.id', 'Entity.name', 'Entity.type',
  'Entity.displayName', 'Entity.position', 'Entity.health', 'Entity.onGround', 'Entity.isValid', 'Entity.alive', 'Entity.width',
  'Entity.height', 'Entity.eyePosition', 'Entity.yaw', 'Entity.pitch', 'Entity.airSupply', 'Entity.maxAirSupply', 'Entity.uuid'],
  { setup: [...clear, ...summon('sheep', 3, 0, '{Health:5f,Rotation:[90f,20f]}')] }, async t => {
    const sheep = bot.nearestEntity(e => e.name === 'sheep');
    if (bot.entities[sheep.id] !== sheep) throw new Error('nearestEntity is not the entity in bot.entities');
    const p = sheep.position;
    t.oracle(`execute if entity @e[type=minecraft:${sheep.name},x=${p.x},y=${p.y},z=${p.z},distance=..0.01]`);
    t.oracle(`data get entity ${sheep.uuid} Health`, sheep.health);
    t.oracle(`data get entity ${sheep.uuid} OnGround`, sheep.onGround ? 1 : 0);
    t.oracle(`data get entity ${sheep.uuid} Air`, sheep.airSupply);
    // The API's radians as the game's degrees: yaw 0 faces north, where the game's 180 does.
    const degrees = { yaw: Math.round(180 - sheep.yaw * 180 / Math.PI), pitch: Math.round(-sheep.pitch * 180 / Math.PI) };
    t.oracle(`data get entity ${sheep.uuid} Rotation[0]`, degrees.yaw);
    t.oracle(`data get entity ${sheep.uuid} Rotation[1]`, degrees.pitch);
    return { name: sheep.name, type: sheep.type, id: typeof sheep.id, displayName: typeof sheep.displayName, at: rel(p),
      health: sheep.health, onGround: sheep.onGround, isValid: sheep.isValid, alive: sheep.alive, size: [sheep.width, sheep.height],
      eye: Math.round((sheep.eyePosition.y - p.y) * 100) / 100, ...degrees, air: [sheep.airSupply, sheep.maxAirSupply] };
  });

test('metadata of farm animals and a villager', ['Entity.metadata', 'Entity.mainHand', 'bot.nativeRegistries'],
  { setup: [...clear,
    ...summon('sheep', -6, -4, '{Color:14b,Sheared:1b}'),
    ...summon('wolf', -3, -4, '{CollarColor:5b,Owner:[I;1,2,3,4]}'),
    ...summon('cat', 0, -4, '{variant:"minecraft:jellie"}'),
    ...summon('horse', 3, -4, '{Variant:513,Tame:1b}'),
    ...summon('villager', 6, -4, '{VillagerData:{profession:"minecraft:farmer",type:"minecraft:desert",level:3},LeftHanded:1b}')] },
  async t => {
    const sheep = near('sheep', -6, -4), wolf = near('wolf', -3, -4), cat = near('cat', 0, -4), horse = near('horse', 3, -4);
    const villager = near('villager', 6, -4);
    const data = meta(villager, 'villager_data');
    const facts = {
      sheepColor: meta(sheep, 'wool') & 15, sheared: !!(meta(sheep, 'wool') & 16),
      wolfCollar: meta(wolf, 'collar_color'), wolfTame: !!(meta(wolf, 'flags') & 4), wolfOwner: meta(wolf, 'owneruuid'),
      cat: native('cat_variant', meta(cat, 'variant')),
      horseVariant: meta(horse, 'type_variant'), horseTame: !!(meta(horse, 'flags') & 2),
      profession: native('villager_profession', data.villagerProfession), villagerType: native('villager_type', data.villagerType),
      villagerLevel: data.level, villagerHand: villager.mainHand,
    };
    t.oracle(`data get entity ${sheep.uuid} Color`, facts.sheepColor);
    t.oracle(`data get entity ${sheep.uuid} Sheared`, facts.sheared ? 1 : 0);
    t.oracle(`data get entity ${wolf.uuid} CollarColor`, facts.wolfCollar);
    t.oracle(`execute if data entity ${wolf.uuid} {Owner:${intArray(facts.wolfOwner)}}`);
    t.oracle(`execute if data entity ${cat.uuid} {variant:"minecraft:${facts.cat}"}`);
    t.oracle(`data get entity ${horse.uuid} Variant`, facts.horseVariant);
    t.oracle(`data get entity ${horse.uuid} Tame`, facts.horseTame ? 1 : 0);
    t.oracle(`execute if data entity ${villager.uuid} {VillagerData:{profession:"minecraft:${facts.profession}",type:"minecraft:${facts.villagerType}"}}`);
    t.oracle(`data get entity ${villager.uuid} VillagerData.level`, facts.villagerLevel);
    t.oracle(`data get entity ${villager.uuid} LeftHanded`, facts.villagerHand === 'left' ? 1 : 0);
    return facts;
  });

test('metadata of monsters', ['Entity.metadata'],
  { setup: [...clear, 'difficulty easy',
    ...summon('creeper', -4, -4, '{powered:1b}'),
    // Under a roof, or daylight sends the enderman away.
    'fill ~-1 ~3 ~-5 ~1 ~3 ~-3 minecraft:stone', ...summon('enderman', 0, -4, `{carriedBlockState:${forms.carried('melon')}}`),
    ...summon('slime', 4, -4, '{Size:2}')] },
  async t => {
    const creeper = near('creeper', -4, -4), enderman = near('enderman', 0, -4), slime = near('slime', 4, -4);
    const facts = { powered: meta(creeper, 'is_powered'), carried: stateName(meta(enderman, 'carry_state')),
      slimeSize: meta(slime, 'size'), types: [creeper.type, enderman.type, slime.type] };
    t.oracle(`data get entity ${creeper.uuid} powered`, facts.powered ? 1 : 0);
    t.oracle(`execute if data entity ${enderman.uuid} {carriedBlockState:${forms.carried(facts.carried)}}`);
    // The saved Size counts from 0.
    t.oracle(`data get entity ${slime.uuid} Size`, facts.slimeSize - 1);
    return facts;
  });

test('metadata of other creatures', ['Entity.metadata'],
  { setup: [...clear,
    ...summon('fox', -6, -4, '{Type:"snow"}'),
    ...summon('panda', -3, -4, '{MainGene:"brown",HiddenGene:"weak"}'),
    ...summon('bee', 0, -4, '{HasNectar:1b}'),
    ...summon('axolotl', 3, -4, '{Variant:3}'),
    ...summon('frog', 6, -4, '{variant:"minecraft:cold"}'),
    ...summon('tropical_fish', 0, 4, '{Variant:65536}')] },
  async t => {
    const fox = near('fox', -6, -4), panda = near('panda', -3, -4), bee = near('bee', 0, -4), axolotl = near('axolotl', 3, -4);
    const frog = near('frog', 6, -4), fish = near('tropical_fish', 0, 4);
    const genes = ['normal', 'lazy', 'worried', 'playful', 'brown', 'weak', 'aggressive'];
    const facts = { fox: ['red', 'snow'][meta(fox, 'type')], pandaGenes: [genes[meta(panda, 'main_gene')], genes[meta(panda, 'hidden_gene')]],
      beeNectar: !!(meta(bee, 'flags') & 8), axolotl: meta(axolotl, 'variant'), frog: native('frog_variant', meta(frog, 'variant')),
      fish: meta(fish, 'type_variant') };
    t.oracle(`execute if data entity ${fox.uuid} {Type:"${facts.fox}"}`);
    t.oracle(`execute if data entity ${panda.uuid} {MainGene:"${facts.pandaGenes[0]}",HiddenGene:"${facts.pandaGenes[1]}"}`);
    t.oracle(`data get entity ${bee.uuid} HasNectar`, facts.beeNectar ? 1 : 0);
    t.oracle(`data get entity ${axolotl.uuid} Variant`, facts.axolotl);
    t.oracle(`execute if data entity ${frog.uuid} {variant:"minecraft:${facts.frog}"}`);
    t.oracle(`data get entity ${fish.uuid} Variant`, facts.fish);
    return facts;
  });

test('metadata of objects', ['Entity.metadata', 'Entity.getDroppedItem', 'Entity.count', 'Item.name', 'Item.count'],
  { setup: [...clear, ...forms.boat,
    'summon minecraft:armor_stand ~-2 ~ ~6 {Tags:["conf"]}',
    'data merge entity @e[type=minecraft:armor_stand,tag=conf,limit=1] {ShowArms:1b,Small:1b,Pose:{Head:[10f,20f,30f]}}',
    'summon minecraft:item ~-4 ~ ~6 {Tags:["conf"],Item:{id:"minecraft:apple",count:3},PickupDelay:32767s}',
    'setblock ~-6 ~ ~7 minecraft:stone', 'summon minecraft:item_frame ~-6 ~ ~6 {Tags:["conf"],Facing:2b}',
    'item replace entity @e[type=minecraft:item_frame,tag=conf] container.0 with minecraft:compass',
    'setblock ~-8 ~ ~7 minecraft:stone', 'summon minecraft:painting ~-8 ~ ~6 {Tags:["conf"],facing:2b,variant:"minecraft:kebab"}',
    'summon minecraft:experience_orb ~7 ~ ~-7 {Tags:["conf"],Value:7}'] },
  async t => {
    const boat = bot.nearestEntity(e => e.position.distanceTo(at(6, 0, 6)) < 1.5);
    const stand = near('armor_stand', -2, 6), item = near('item', -4, 6), frame = near('item_frame', -6, 6);
    const painting = near('painting', -8, 6), orb = bot.nearestEntity(e => e.type === 'orb');
    const dropped = item.getDroppedItem(), framed = meta(frame, 'item');
    const head = meta(stand, 'head_pose');
    const facts = { boat: boatWood(boat), standSmall: !!(meta(stand, 'client_flags') & 1), standArms: !!(meta(stand, 'client_flags') & 4),
      standHead: [head.pitch, head.yaw, head.roll], dropped: [dropped.name, dropped.count],
      framed: [bot.registry.items[framed.itemId].name, framed.itemCount], painting: native('painting_variant', meta(painting, 'painting_variant').variantId),
      orb: [orb.name, orb.count], noItem: frame.getDroppedItem() };
    t.oracle(`data get entity ${stand.uuid} Small`, facts.standSmall ? 1 : 0);
    t.oracle(`data get entity ${stand.uuid} ShowArms`, facts.standArms ? 1 : 0);
    t.oracle(`data get entity ${stand.uuid} Pose.Head[1]`, facts.standHead[1]);
    t.oracle(`data get entity ${item.uuid} Item.count`, dropped.count);
    t.oracle(`execute if data entity ${item.uuid} {Item:{id:"minecraft:${dropped.name}"}}`);
    t.oracle(`execute if data entity ${frame.uuid} {Item:{id:"minecraft:${facts.framed[0]}"}}`);
    t.oracle(`execute if data entity ${painting.uuid} {variant:"minecraft:${facts.painting}"}`);
    t.oracle(`data get entity ${orb.uuid} Value`, orb.count);
    return facts;
  });

// A block state by its id, from the block table: the last property counts fastest, and a flag's first value is true.
const stateOf = id => {
  const block = Object.values(bot.registry.blocksByName).find(block => block.minStateId <= id && id <= block.maxStateId);
  const properties = {};
  let index = id - block.minStateId;
  for (const state of [...block.states].reverse()) {
    const value = index % state.num_values;
    index = Math.floor(index / state.num_values);
    properties[state.name] = state.type === 'bool' ? String(value === 0) : state.values[value];
  }
  return { name: block.name, properties };
};
// A block state in a particle as saved: 26.3 names a default state alone, else its id and the properties that differ.
const savedState = (name, properties) => old
  ? `{Name:"minecraft:${name}"${Object.keys(properties).length ? `,Properties:{${Object.entries(properties).map(([k, v]) => `${k}:"${v}"`)}}` : ''}}`
  : Object.keys(properties).length ? `{id:"minecraft:${name}",properties:{${Object.entries(properties).map(([k, v]) => `${k}:"${v}"`)}}}` : `"minecraft:${name}"`;
const cloud = (dx, dz, type, block, properties = {}) => `summon minecraft:area_effect_cloud ~${dx} ~ ~${dz} {Tags:["conf"],Duration:6000,Radius:1f,${
  old ? 'Particle' : 'custom_particle'}:{type:"minecraft:${type}",block_state:${savedState(block, properties)}}}`;

test('a cloud of block particles names its block state', ['Entity.metadata'],
  { setup: [...clear, cloud(3, 3, 'block', 'oak_stairs', { facing: 'east' }), cloud(-3, 3, 'falling_dust', 'sand')] }, async t => {
    const particles = [[3, 3], [-3, 3]].map(([dx, dz]) => meta(near('area_effect_cloud', dx, dz), 'particle'));
    const facts = particles.map(particle => ({ type: particle.type, state: stateOf(particle.data) }));
    for (const { type, state } of facts) {
      const defaults = stateOf(bot.registry.blocksByName[state.name].defaultState).properties;
      const changed = Object.fromEntries(Object.entries(state.properties).filter(([k, v]) => defaults[k] !== v));
      t.oracle(`execute if entity @e[type=minecraft:area_effect_cloud,tag=conf,nbt={${old ? 'Particle' : 'custom_particle'}:{type:"minecraft:${type}",block_state:${savedState(state.name, changed)}}}]`);
    }
    return facts;
  });

test('equipment, effects and attributes', ['Entity.equipment', 'Entity.heldItem', 'Entity.effects', 'Entity.effects[].id',
  'Entity.effects[].name', 'Entity.effects[].amplifier', 'Entity.effects[].duration', 'Entity.attributes'],
  { setup: [...clear, 'summon minecraft:armor_stand ~3 ~ ~ {Tags:["conf"]}',
    'item replace entity @e[type=minecraft:armor_stand,tag=conf] weapon.mainhand with minecraft:iron_sword',
    'item replace entity @e[type=minecraft:armor_stand,tag=conf] weapon.offhand with minecraft:shield',
    'item replace entity @e[type=minecraft:armor_stand,tag=conf] armor.feet with minecraft:golden_boots',
    'item replace entity @e[type=minecraft:armor_stand,tag=conf] armor.head with minecraft:diamond_helmet',
    ...summon('sheep', -3, 0),
    'effect give @e[type=minecraft:sheep,tag=conf] minecraft:regeneration 60 1',
    `attribute @e[type=minecraft:sheep,tag=conf,limit=1] ${forms.speed} base set 0.5`,
    `attribute @e[type=minecraft:sheep,tag=conf,limit=1] ${forms.speed} modifier add conformance:slow -0.25 add_value`] },
  async t => {
    const stand = near('armor_stand', 3, 0), sheep = near('sheep', -3, 0);
    const slots = ['weapon.mainhand', 'weapon.offhand', 'armor.feet', 'armor.legs', 'armor.chest', 'armor.head'];
    const worn = stand.equipment.map(item => item?.name ?? null);
    worn.forEach((name, i) => t.oracle(name ? `execute if items entity ${stand.uuid} ${slots[i]} minecraft:${name}`
      : `execute if items entity ${stand.uuid} ${slots[i]} *`, !!name));
    const effect = Object.values(sheep.effects)[0];
    if (native('mob_effect', effect.id) !== effect.name) throw new Error(`effect id ${effect.id} is not ${effect.name}`);
    t.oracle(`execute if data entity ${sheep.uuid} active_effects[{id:"minecraft:${effect.name}",amplifier:${effect.amplifier}b}]`);
    const speed = sheep.attributes[forms.speed.replace('minecraft:', '')];
    t.oracle(`attribute ${sheep.uuid} ${forms.speed} base get 100`, Math.round(speed.value * 100));
    t.oracle(`attribute ${sheep.uuid} ${forms.speed} get 100`, Math.round((speed.value + speed.modifiers[0].amount) * 100));
    return { worn, held: stand.heldItem?.name, effect: [effect.name, effect.amplifier, effect.duration > 1000 && effect.duration <= 1200],
      speed: [speed.value, speed.modifiers.map(m => [m.amount, m.operation])] };
  });

test('riders, water and lava', ['Entity.passengers', 'Entity.vehicle', 'Entity.isInWater', 'Entity.isInLava'],
  { setup: [...clear, ...summon('pig', 3, 0), ...summon('chicken', 3, 0),
    'ride @e[type=minecraft:chicken,tag=conf,limit=1] mount @e[type=minecraft:pig,tag=conf,limit=1]',
    // Each in a hole of its own, so neither flows.
    'setblock ~-3 ~-1 ~ minecraft:water', ...summon('cod', -3, 0, null, -1),
    'setblock ~-3 ~-1 ~3 minecraft:lava', ...summon('pig', -3, 3, null, -1), 'effect give @e[type=minecraft:pig,tag=conf] minecraft:fire_resistance infinite'] },
  async t => {
    await bot.waitForTicks(2);
    const pig = near('pig', 3, 0), chicken = bot.nearestEntity(e => e.name === 'chicken');
    const cod = near('cod', -3, 0), swimmer = near('pig', -3, 3);
    t.oracle(`execute as ${chicken.uuid} on vehicle if entity @s[type=minecraft:${chicken.vehicle.name}]`);
    t.oracle(`execute as ${pig.uuid} on passengers if entity @s[type=minecraft:${pig.passengers[0].name}]`);
    t.oracle(`execute if block ${xyz(cod.position)} minecraft:water`, cod.isInWater);
    t.oracle(`execute if block ${xyz(swimmer.position)} minecraft:lava`, swimmer.isInLava);
    return { vehicle: chicken.vehicle.name, passengers: pig.passengers.map(e => e.name), pigVehicle: pig.vehicle,
      codInWater: cod.isInWater, codInLava: cod.isInLava, pigInLava: swimmer.isInLava, pigInWater: swimmer.isInWater };
  });

test('the agent reads itself', ['bot.entity', 'bot.username', 'Entity.getCustomName', 'ChatMessage.toString', 'Entity.mainHand'], async t => {
  const self = bot.entity;
  const name = self.getCustomName().toString();
  t.oracle(`execute as ${self.uuid} if entity @s[type=minecraft:${self.name},name=${name}]`);
  t.oracle(`data get entity ${self.uuid} LeftHanded`, self.mainHand === 'left' ? 1 : 0);
  return { name: self.name, customName: name, username: bot.username, mainHand: self.mainHand };
});

test('attack kills a weak chicken', ['bot.attack', 'bot.swingArm', 'bot.lookAt', 'bot.event:entitySwingArm', 'bot.event:entityHurt',
  'bot.event:entityDead', 'bot.event:entityGone'], { setup: [...clear, ...summon('chicken', 2, 0, '{Health:1f}')] }, async t => {
  const chicken = near('chicken', 2, 0);
  const swung = nextEvent('entitySwingArm', { where: e => e === bot.entity });
  bot.swingArm('right');
  await swung;
  const hurt = nextEvent('entityHurt', { where: victim => victim === chicken });
  const dead = nextEvent('entityDead', { where: e => e === chicken });
  const gone = nextEvent('entityGone', { where: e => e === chicken });
  await bot.lookAt(chicken.position.offset(0, 0.4, 0));
  bot.attack(chicken);
  const [, attacker] = await hurt;
  await dead; await gone; await buried();
  t.oracle(`execute if entity ${chicken.uuid}`, false);
  return { attacker: attacker === bot.entity, isValid: chicken.isValid, alive: chicken.alive, health: chicken.health };
});

test('entityAtCursor sees what is in front and not through glass', ['bot.entityAtCursor', 'bot.look'],
  { setup: [...clear, ...summon('cow', 0, -2), 'setblock ~ ~1 ~2 minecraft:glass', ...summon('pig', 0, 3)] }, async t => {
    await bot.look(0, -0.4);   // north, down at the cow
    const north = bot.entityAtCursor();
    await bot.look(Math.PI, -0.4);   // south, at the glass before the pig
    const south = bot.entityAtCursor(5);
    t.oracle(`execute as ${north.uuid} if entity @s[type=minecraft:${north.name}]`);
    t.oracle(`execute if block ~ ~1 ~2 minecraft:glass`);
    return { north: north.name, south };
  });

test('fight ends a weak husk and gives up on an unharmed chicken', ['bot.fight'],
  { setup: [...clear, 'difficulty easy', 'summon minecraft:husk ~4 ~ ~ {Tags:["conf"]}',
    'data merge entity @e[type=minecraft:husk,tag=conf,limit=1] {Health:1f}', ...summon('chicken', -3, 0, '{Invulnerable:1b}')] },
  async t => {
    try {
      const husk = near('husk', 4, 0), chicken = near('chicken', -3, 0);
      const outcomes = [await bot.fight(husk), await bot.fight(chicken)];
      await buried();
      t.oracle(`execute if entity ${husk.uuid}`, false);
      t.oracle(`data get entity ${chicken.uuid} Health`, chicken.health);
      return { outcomes, chickenHealth: chicken.health };
    } finally { await bot.command('difficulty peaceful'); }
  });

// 26.3's copper sword ranks between iron and stone. Each fight is one blow at a chicken left with 1 health.
if (!old) test('fight draws the best sword carried, copper between iron and stone', ['bot.fight'],
  { setup: [...clear, ...[3, -3, 0].map((dx, i) => `summon minecraft:chicken ~${dx} ~ ~${i === 2 ? 3 : 0} {Tags:["conf"],NoAI:1b,Health:1f}`)] },
  async t => {
    const drawn = [];
    for (const [swords, dx, dz] of [[['copper_sword'], 3, 0], [['copper_sword', 'iron_sword'], -3, 0], [['stone_sword', 'copper_sword'], 0, 3]]) {
      await hold('stick');
      for (const [i, sword] of swords.entries()) await bot.creative.setInventorySlot(9 + i, new Item(sword, 1));
      await bot.waitForTicks(1);
      const outcome = await bot.fight(near('chicken', dx, dz));
      drawn.push([swords.join(' and '), bot.heldItem?.name ?? null, outcome]);
    }
    await buried();
    t.oracle(`execute if items entity {agent} weapon.mainhand minecraft:${drawn.at(-1)[1]}`);
    return { drawn };
  });

test('activateEntity shears, feeds and leashes', ['bot.activateEntity'],
  { setup: [...clear, ...summon('sheep', 2, 0), ...summon('cow', -2, 0), ...summon('cow', 0, 2)] }, async t => {
    const sheep = near('sheep', 2, 0), fed = near('cow', -2, 0), leashed = near('cow', 0, 2);
    // The shorn wool, lying or picked up: not a lead a cow leashed by an earlier run dropped when it was cleared.
    const wool = () => [...Object.values(bot.entities).filter(e => e.name === 'item').map(e => e.getDroppedItem().name), ...bot.inventory.items().map(item => item.name)]
      .filter(name => name.endsWith('_wool'));
    let shorn = [];
    for (const [item, entity] of [['shears', sheep], ['wheat', fed], ['lead', leashed]]) {
      await hold(item);
      await bot.lookAt(entity.position.offset(0, 0.5, 0));
      await bot.activateEntity(entity);
      if (item !== 'shears') continue;
      // Read as it falls: by the end it may be picked up and gone with the next thing held.
      for (let tick = 0; tick < 20 && !wool().length; tick++) await bot.waitForTicks(1);
      shorn = [...new Set(wool())];
    }
    await bot.waitForTicks(2);
    t.oracle(`data get entity ${sheep.uuid} Sheared`, meta(sheep, 'wool') & 16 ? 1 : 0);
    t.oracle(`execute unless data entity ${fed.uuid} {InLove:0}`);
    // The body holds the lead, not the player that stands in for its hands.
    t.oracle(`execute as ${leashed.uuid} on leasher if entity @s[name=${bot.username},type=!minecraft:player]`);
    return { sheared: !!(meta(sheep, 'wool') & 16), wool: shorn };
  });

test('a name tag names a sheep', ['bot.activateEntity', 'Entity.getCustomName', 'ChatMessage.toString'],
  // A named tag can't be made from its name alone: it comes from a chest.
  { setup: [...clear, 'setblock ~-3 ~ ~ minecraft:chest', `item replace block ~-3 ~ ~ container.0 with minecraft:${forms.nameTag}`,
    ...summon('sheep', 2, 0)] }, async t => {
    const sheep = near('sheep', 2, 0);
    await bot.creative.clearInventory();
    await bot.take(at(-3, 0, 0), 'name_tag', 1);
    await bot.equip('name_tag');
    await bot.activateEntity(sheep);
    await bot.waitForTicks(2);
    const name = sheep.getCustomName().toString();
    t.oracle(`execute if entity @e[type=minecraft:sheep,name=${name},distance=..4]`);
    return { name };
  });

test('wolves take bones until one is tamed', ['bot.activateEntity', 'bot.event:entityTaming', 'bot.event:entityTamed', 'bot.owner',
  'bot.players', 'bot.players[].uuid'],
  { setup: [...clear, ...summon('wolf', 2, 0), ...summon('wolf', -2, 0), ...summon('wolf', 0, 2), ...summon('wolf', 0, -2)] }, async t => {
    // Each bone tames a wolf one time in three; four wolves give both outcomes all but surely.
    const seen = new Set();
    bot.on('entityTaming', () => seen.add('taming'));
    bot.on('entityTamed', () => seen.add('tamed'));
    await hold('bone', 64);
    const wolves = [near('wolf', 2, 0), near('wolf', -2, 0), near('wolf', 0, 2), near('wolf', 0, -2)];
    for (const wolf of wolves) {
      for (let bones = 0; bones < 20 && !(meta(wolf, 'flags') & 4) && seen.size < 2; bones++) {
        await bot.lookAt(wolf.position.offset(0, 0.4, 0));
        await bot.activateEntity(wolf);
        await bot.waitForTicks(2);
      }
      if (seen.size === 2) break;
    }
    const tame = wolves.find(wolf => meta(wolf, 'flags') & 4);
    const owner = bot.players[bot.owner].uuid;
    t.oracle(`execute if data entity ${tame.uuid} {Owner:${intArray(meta(tame, 'owneruuid'))}}`);
    return { seen: [...seen].sort(), ownedByOwner: meta(tame, 'owneruuid') === owner };
  });

test('an armor stand and an item frame take what is held', ['bot.activateEntityAt', 'bot.activateEntity'],
  { setup: [...clear, 'summon minecraft:armor_stand ~2 ~ ~ {Tags:["conf"]}',
    'setblock ~ ~ ~3 minecraft:stone', 'summon minecraft:item_frame ~ ~ ~2 {Tags:["conf"],Facing:2b}'] }, async t => {
    const stand = near('armor_stand', 2, 0), frame = near('item_frame', 0, 2);
    await hold('diamond_helmet');
    await bot.activateEntityAt(stand, stand.position.offset(0, 1.7, 0));
    await hold('compass');
    await bot.activateEntity(frame);
    await bot.waitForTicks(2);
    const head = stand.equipment[5]?.name, framed = bot.registry.items[meta(frame, 'item')?.itemId]?.name;
    t.oracle(`execute if items entity ${stand.uuid} armor.head minecraft:${head}`);
    t.oracle(`execute if data entity ${frame.uuid} {Item:{id:"minecraft:${framed}"}}`);
    return { head, framed };
  });

test('a drawn bow shoots an arrow', ['bot.activateItem', 'bot.deactivateItem', 'bot.usingHeldItem', 'bot.event:entitySpawn'],
  { setup: clear }, async t => {
    await hold('bow');
    await bot.creative.setInventorySlot(37, new Item('arrow', 16));
    await bot.look(Math.PI, -0.3);
    bot.activateItem();
    await bot.waitForTicks(20);
    const drawing = bot.usingHeldItem;
    const shot = nextEvent('entitySpawn', { where: e => e.name === 'arrow' });
    bot.deactivateItem();
    const [arrow] = await shot;
    await bot.waitForTicks(1);
    t.oracle(`execute as ${arrow.uuid} if entity @s[type=minecraft:arrow]`);
    return { drawing, after: bot.usingHeldItem, arrow: arrow.type };
  });

test('entities appear, move and go', ['bot.event:entitySpawn', 'bot.event:entityMoved', 'bot.event:entityGone'],
  { setup: clear }, async t => {
    const spawned = nextEvent('entitySpawn', { where: e => e.name === 'rabbit' });
    await bot.command(`summon minecraft:rabbit ${xyz(at(3, 0, 0))} {Tags:["conf"],NoAI:1b}`);
    const [rabbit] = await spawned;
    const moved = nextEvent('entityMoved', { where: e => e === rabbit });
    await bot.command(`tp ${rabbit.uuid} ${xyz(at(3, 0, 3))}`);
    await moved;
    const there = rel(rabbit.position);
    // Beyond the working distance (48 blocks across), still in a loaded chunk.
    const gone = nextEvent('entityGone', { where: e => e === rabbit });
    await bot.command(`tp ${rabbit.uuid} ${xyz(at(50, 0, 3))}`);
    await gone;
    t.oracle(`execute as ${rabbit.uuid} positioned ${xyz(at(50, 0, 3))} if entity @s[dx=0,dy=0,dz=0]`);
    return { spawned: rabbit.name, movedTo: there, isValid: rabbit.isValid, inEntities: Object.values(bot.entities).includes(rabbit) };
  });

test('a lamb eats grass', ['bot.event:entityEatingGrass'],
  { setup: [...clear, 'fill ~-2 ~ ~2 ~2 ~1 ~6 minecraft:glass', 'fill ~-1 ~ ~3 ~1 ~1 ~5 minecraft:air', 'summon minecraft:sheep ~ ~ ~4 {Tags:["conf"],Age:-24000}'] },
  async t => {
    // A lamb eats every few seconds; the glass pen keeps it on this grass, with room to walk on to the next block.
    const [lamb] = await nextEvent('entityEatingGrass', { ms: 60000 });
    const where = xyz(lamb.position);
    await bot.waitForTicks(40);
    t.oracle(`execute positioned ${where} if block ~ ~-1 ~ minecraft:dirt`);
    return { eater: lamb.name, baby: meta(lamb, 'baby') };
  });

// A cow follows held food by a goal and a goat by a sensor in its brain, which Lithium rewrites on 26.3.
// A summoned goat starts without the waits a spawned one has before it rams or leaps, and would do those first.
const GOAT = 'summon minecraft:goat ~-5 ~ ~ {Tags:["conf"],Brain:{memories:{"minecraft:ram_cooldown_ticks":{value:6000},"minecraft:long_jump_cooling_down":{value:6000}}}}';
test('held food tempts a cow and a goat to the agent', [],
  { setup: [...clear, 'fill ~-7 ~ ~-7 ~7 ~1 ~7 minecraft:glass', 'fill ~-6 ~ ~-6 ~6 ~1 ~6 minecraft:air',
    'summon minecraft:cow ~5 ~ ~ {Tags:["conf"]}', GOAT] },
  async t => {
    await hold('wheat');
    // Each walks up to within three blocks; how soon depends on when it next looks for food.
    const beside = name => bot.nearestEntity(e => e.name === name)?.position.distanceTo(bot.entity.position) < 3.2;
    for (let tick = 0; tick < 400 && !(beside('cow') && beside('goat')); tick++) await bot.waitForTicks(1);
    t.oracle('execute at {agent} if entity @e[type=minecraft:cow,tag=conf,distance=..3.5]');
    t.oracle('execute at {agent} if entity @e[type=minecraft:goat,tag=conf,distance=..3.5]');
    return {};
  });

test('a wet wolf shakes itself dry', ['bot.event:entityShakingOffWater'],
  { setup: [...clear, 'fill ~-4 ~-1 ~-1 ~-2 ~2 ~1 minecraft:glass', 'setblock ~-3 ~ ~ minecraft:water', 'setblock ~-3 ~1 ~ minecraft:air',
    'summon minecraft:wolf ~-3 ~ ~ {Tags:["conf"]}'] },
  async t => {
    const wolf = bot.nearestEntity(e => e.name === 'wolf');
    await bot.waitForTicks(20);
    const shook = nextEvent('entityShakingOffWater', { where: e => e === wolf, ms: 10000 });
    await bot.command(`setblock ${xyz(at(-3, 0, 0))} minecraft:air`);
    await shook;
    t.oracle(`execute unless block ${xyz(at(-3, 0, 0))} minecraft:water`);
    return { shaker: wolf.name };
  });

test('a broken armor stand sheds particles', ['bot.event:particle', 'Particle.id', 'Particle.name', 'Particle.position', 'Particle.offset',
  'Particle.count', 'Particle.movementSpeed', 'Particle.longDistanceRender'],
  { setup: [...clear, 'summon minecraft:armor_stand ~2 ~ ~ {Tags:["conf"]}'] }, async t => {
    // Particles a command shows go to players only; these are the world's own.
    const stand = near('armor_stand', 2, 0);
    const seen = nextEvent('particle', { where: p => p.name === 'block' });
    await bot.lookAt(stand.position.offset(0, 1, 0));
    bot.attack(stand);
    const [p] = await seen;
    await buried();
    t.oracle(`execute if entity ${stand.uuid}`, false);
    if (bot.registry.particles[p.id].name !== p.name) throw new Error(`particle id ${p.id} is not ${p.name}`);
    const round = v => Math.round(v * 1000) / 1000;
    return { name: p.name, at: rel(p.position), offset: [p.offset.x, p.offset.y, p.offset.z].map(round), count: p.count,
      speed: round(p.movementSpeed), longDistance: p.longDistanceRender };
  });

test('a pig under water runs short of air', ['Entity.airSupply', 'Entity.maxAirSupply', 'Entity.isInWater'],
  { setup: [...clear, 'fill ~3 ~-3 ~3 ~3 ~-1 ~3 minecraft:water', ...summon('pig', 3, 3, null, -3)] }, async t => {
    const pig = bot.nearestEntity(e => e.name === 'pig');
    for (let tick = 0; tick < 100 && pig.airSupply >= pig.maxAirSupply - 20; tick += 5) await bot.waitForTicks(5);
    t.oracle(`execute if data entity ${pig.uuid} {Air:${pig.maxAirSupply}s}`, false);
    t.oracle(`execute as ${pig.uuid} at @s if block ~ ~1 ~ minecraft:water`);
    return { inWater: pig.isInWater, short: pig.airSupply < pig.maxAirSupply, max: pig.maxAirSupply };
  });

test('setSettings switches the main hand', ['bot.setSettings', 'bot.settings', 'bot.settings.mainHand', 'Entity.mainHand'], async t => {
  bot.setSettings({ mainHand: 'left' });
  await bot.waitForTicks(2);
  const left = [bot.settings.mainHand, bot.entity.mainHand];
  // The game is asked while it lasts.
  const game = (await bot.command('data get entity @s LeftHanded')).results[0].result;
  bot.setSettings({ mainHand: 'right' });
  await bot.waitForTicks(2);
  t.oracle(`data get entity ${bot.entity.uuid} LeftHanded`, bot.entity.mainHand === 'left' ? 1 : 0);
  return { left, game, right: [bot.settings.mainHand, bot.entity.mainHand] };
});
