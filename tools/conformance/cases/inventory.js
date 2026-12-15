// The agent's own inventory, held items, equipment and item data, in survival. The agent stands at the origin facing a
// supply chest two blocks east; a bin chest two blocks west takes whatever the last case left, and a box chest two blocks
// north is a clean place to move things to.
area({
  origin: [600, -60, 1000],
  mode: 'survival',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air'],
});

const bin = () => bot.blockAt(at(-2, 0, 0));
const box = () => bot.blockAt(at(0, 0, -2));
/** Setup commands: fresh chests, the supply holding these items ('minecraft:apple 3'), nothing lying around. */
const supply = (...items) => ['kill @e[type=item,distance=..16]', 'kill @e[type=arrow,distance=..48]',
  ...[['~-2 ~ ~', 'east'], ['~2 ~ ~', 'west'], ['~ ~ ~-2', 'south']].flatMap(([pos, facing]) =>
    [`setblock ${pos} minecraft:air`, `setblock ${pos} minecraft:chest[facing=${facing}]`]),
  ...items.map((item, slot) => `item replace block ~2 ~ ~ container.${slot} with ${item}`)];

/** Empties the hands, armor and inventory into the bin, then takes everything in the supply chest. */
async function stocked() {
  for (const slot of ['off-hand', 'head', 'torso', 'legs', 'feet']) await bot.unequip(slot);
  await bot.store(bin(), () => true);
  return bot.take(at(2, 0, 0), () => true);
}
const find = name => bot.inventory.items().find(item => item.name === name);
const failure = async promise => { try { await promise; return null; } catch (error) { return error.code ?? error.name; } };
const thrown = name => `execute if items entity @e[type=item,distance=..12] contents minecraft:${name}`;

const native = (registry, id) => bot.nativeRegistries[`minecraft:${registry}`][id];
const text = tag => tag?.type === 'string' ? tag.value : tag?.value?.text?.value;
const itemName = id => bot.registry.items[id].name;

// What each of a stack's components says, as names and plain values.
const readers = {
  enchantments: data => data.enchantments.map(e => [native('enchantment', e.id), e.level]),
  stored_enchantments: data => data.enchantments.map(e => [native('enchantment', e.id), e.level]),
  damage: data => data,
  repair_cost: data => data,
  custom_name: data => text(data),
  lore: data => data.map(text),
  potion_contents: data => native('potion', data.potionId),
  written_book_content: data => ({ title: data.rawTitle, author: data.author, generation: data.generation, pages: data.pages.map(p => text(p.content)) }),
  writable_book_content: data => data.pages.map(p => p.content),
  container: data => data.contents.map((s, slot) => s.itemCount && [slot, itemName(s.itemId), s.itemCount]).filter(Boolean),
  bundle_contents: data => data.contents.map(s => [itemName(s.itemId), s.itemCount]),
  charged_projectiles: data => data.projectiles.map(s => [itemName(s.itemId), s.itemCount]),
  banner_patterns: data => data.layers.map(l => [native('banner_pattern', l.pattern.patternId), l.colorId]),
  fireworks: data => ({ flight: data.flightDuration, explosions: data.explosions.map(e => [e.shape, e.colors, e.hasTrail]) }),
  profile: data => data.name,
  map_id: data => data,
  trim: data => [native('trim_material', data.material.materialId), native('trim_pattern', data.pattern.patternId)],
  dyed_color: data => data.color,
  suspicious_stew_effects: data => data.effects.map(e => [native('mob_effect', e.effect), e.duration]),
  can_break: data => data.predicates.map(p => p.blockSet.blockIds.map(id => native('block', id))),
  can_place_on: data => data.predicates.map(p => p.blockSet.blockIds.map(id => native('block', id))),
  unbreakable: data => data,
  max_stack_size: data => data,
  custom_data: data => Object.fromEntries(Object.entries(data.value).map(([k, v]) => [k, v.value])),
  lodestone_tracker: data => ({ ...data.globalPosition.position, tracked: data.tracked }),
  instrument: data => native('instrument', data.instrumentId),
};

// structures/inventory_items.nbt: a chest of 27 stacks, each with different item data (see the facts), saved on 1.21.1.
// Later versions upgrade it as they load it.
test('a chest of rich items decodes', ['bot.openContainer', 'bot.nativeRegistries', 'Window.containerItems', 'Window.close', 'Item.name',
  'Item.count', 'Item.slot', 'Item.type', 'Item.stackSize', 'Item.displayName', 'Item.metadata', 'Item.componentMap', 'Item.components',
  'Item.removedComponents', 'Item.nbt', 'Item.customName', 'Item.customLore', 'Item.enchants', 'Item.durabilityUsed', 'Item.maxDurability',
  'Item.repairCost', 'Item.spawnEggMobName', 'Item.blocksCanDestroy', 'Item.blocksCanPlaceOn', 'Registry.items', 'Registry.items[].name'],
  { setup: ['setblock ~2 ~ ~2 minecraft:air', 'place template conformance:inventory_items ~2 ~ ~2'] }, async t => {
    const window = await bot.openContainer(bot.blockAt(at(2, 0, 2)));
    const stacks = window.containerItems();
    await window.close();
    const items = stacks.map(item => {
      const components = Object.fromEntries([...item.componentMap].map(([type, { data }]) => [type, readers[type] ? readers[type](data) : '?']));
      return { slot: item.slot, name: item.name, count: item.count, components, removed: item.removedComponents.map(c => c.type) };
    });
    const at0 = stacks[0], stick = stacks[2], egg = stacks.find(i => i.name.endsWith('spawn_egg'));
    // The game holds each stack as read: built from what was decoded, so a wrong value fails.
    const check = (slot, predicate = '') => {
      const item = items.find(i => i.slot === slot);
      t.oracle(`execute if items block ~2 ~ ~2 container.${slot} minecraft:${item.name}${predicate}`, item.count);
    };
    const enchanted = list => `[${list.map(([id, level]) => `{enchantments:"${id}",levels:${level}}`).join(',')}]`;
    const c = slot => items.find(i => i.slot === slot).components;
    for (const item of items) check(item.slot);
    check(0, `[damage=${c(0).damage},repair_cost=${c(0).repair_cost},enchantments~${enchanted(c(0).enchantments)}]`);
    check(1, `[damage=${c(1).damage},${items[1].removed.map(type => '!' + type).join(',')}]`);
    check(2, '[custom_name,lore]');
    // The potion predicate is the potion since 1.21.2, a field of a map.
    const potion = name => bot.version === '1.21.1' ? `"${name}"` : `{potions:"${name}"}`;
    check(3, `[potion_contents~${potion(c(3).potion_contents)}]`);
    check(4, `[potion_contents~${potion(c(4).potion_contents)}]`);
    check(5, `[potion_contents~${potion(c(5).potion_contents)}]`);
    const book = c(6).written_book_content;
    check(6, `[written_book_content~{title:"${book.title}",author:"${book.author}",generation:${book.generation},pages:{size:${book.pages.length}}}]`);
    check(7, `[writable_book_content~{pages:{size:${c(7).writable_book_content.length}}}]`);
    check(8, `[container~{items:{contains:[${c(8).container.map(([, name, count]) => `{items:"minecraft:${name}",count:${count}}`)}]}}]`);
    check(9, `[bundle_contents~{items:{contains:[${c(9).bundle_contents.map(([name, count]) => `{items:"minecraft:${name}",count:${count}}`)}]}}]`);
    check(11, `[fireworks~{flight_duration:${c(11).fireworks.flight},explosions:{size:${c(11).fireworks.explosions.length}}}]`);
    check(13, `[map_id=${c(13).map_id}]`);
    check(14, `[trim~{material:"${c(14).trim[0]}",pattern:"${c(14).trim[1]}"}]`);
    check(18, `[stored_enchantments~${enchanted(c(18).stored_enchantments)}]`);
    check(21, `[max_stack_size=${c(21).max_stack_size},custom_data~{tag:${c(21).custom_data.tag}}]`);
    check(26, `[instrument="${c(26).instrument}"]`);
    return {
      items,
      sword: { type: at0.type === bot.registry.itemsByName.diamond_sword.id, stackSize: at0.stackSize, metadata: at0.metadata, nbt: at0.nbt,
        enchants: at0.enchants.enchantments.length, durabilityUsed: at0.durabilityUsed, maxDurability: at0.maxDurability, repairCost: at0.repairCost,
        components: at0.components.length, removed: at0.removedComponents.length, canDestroy: at0.blocksCanDestroy, canPlaceOn: at0.blocksCanPlaceOn },
      stick: { customName: text(stick.customName), lore: stick.customLore.map(text), displayName: stick.displayName, durabilityUsed: stick.durabilityUsed },
      egg: egg.spawnEggMobName,
      // The stack's own max_stack_size, which the game enforces, is its stackSize.
      pearl: { stackSize: stacks[21].stackSize, max: c(21).max_stack_size, default: bot.registry.itemsByName.ender_pearl.stackSize },
    };
  });

test('the inventory window and its layout', ['bot.inventory', 'bot.currentWindow', 'bot.take', 'Window.type', 'Window.title',
  'Window.slots', 'Window.items', 'Window.count', 'Window.inventoryStart', 'Window.inventoryEnd', 'Window.hotbarStart',
  'Window.craftingResultSlot', 'Window.selectedItem', 'Window.findInventoryItem', 'Window.firstEmptyInventorySlot',
  'Window.firstEmptyHotbarSlot', 'Window.firstEmptyContainerSlot', 'Window.emptySlotCount'],
  { setup: supply('minecraft:apple 10', 'minecraft:oak_log 3', 'minecraft:apple 64') }, async t => {
    const took = await stocked();
    const inv = bot.inventory, apple = bot.registry.itemsByName.apple.id;
    // The supply chest is empty: everything came over.
    t.oracle('execute if items block ~2 ~ ~ container.* *', false);
    return {
      took: took.sort((a, b) => a.name.localeCompare(b.name)), open: bot.currentWindow,
      type: inv.type, title: inv.title, slots: inv.slots.length, start: inv.inventoryStart, end: inv.inventoryEnd,
      hotbar: inv.hotbarStart, result: inv.craftingResultSlot, cursor: inv.selectedItem,
      items: inv.items().map(item => [item.slot, item.name, item.count]),
      counts: [inv.count('apple'), inv.count(apple), inv.count(item => item.name === 'oak_log'), inv.count('minecraft:apple', 0)],
      found: [inv.findInventoryItem('apple')?.slot, inv.findInventoryItem(apple, null, true)?.slot, inv.findInventoryItem('stone')],
      empty: [inv.firstEmptyInventorySlot(), inv.firstEmptyInventorySlot(false), inv.firstEmptyHotbarSlot(), inv.firstEmptyContainerSlot(), inv.emptySlotCount()],
    };
  });

test('store and take move only what matches', ['bot.store', 'bot.take'],
  { setup: supply('minecraft:apple 10', 'minecraft:bread 4', 'minecraft:torch 8') }, async t => {
    await stocked();
    const stored = await bot.store(box(), ['apple', 'bread'], 12);
    const back = await bot.take(box(), item => item.name === 'bread');
    const all = await bot.store(box(), bot.registry.itemsByName.torch.id);
    const refused = await failure(bot.store(box(), null));
    t.oracle('execute if items block ~ ~ ~-2 container.* minecraft:apple', 10);
    t.oracle('execute if items block ~ ~ ~-2 container.* minecraft:bread', false);
    t.oracle('execute if items block ~ ~ ~-2 container.* minecraft:torch', 8);
    return { stored, back, all, refused, left: bot.inventory.items().map(item => [item.name, item.count]) };
  });

test('equip fills every equipment slot', ['bot.equip', 'bot.heldItem', 'Entity.equipment', 'Entity.heldItem'],
  { setup: supply('minecraft:stone_sword', 'minecraft:shield', 'minecraft:iron_helmet', 'minecraft:iron_chestplate',
    'minecraft:iron_leggings', 'minecraft:iron_boots', 'minecraft:shield') }, async t => {
    await stocked();
    await bot.equip('stone_sword');
    await bot.equip(find('shield'), 'off-hand');
    // The off-hand already holds a shield like the other one: that is equipped, and the other stays where it is.
    const again = await failure(bot.equip('shield', 'off-hand'));
    t.oracle('execute if data entity {agent} NeoForgeData.too_many_agents_hands.inventory[{id:"minecraft:shield"}]', 2);
    await bot.equip(find('iron_helmet'), 'head');
    await bot.equip(find('iron_chestplate'), 'torso');
    await bot.equip(bot.registry.itemsByName.iron_leggings.id, 'legs');
    await bot.equip('iron_boots', 'feet');
    const missing = await failure(bot.equip('diamond'));
    const nowhere = await failure(bot.equip(find('apple') ?? bot.heldItem, 'belt'));
    await bot.waitForTicks(2);
    for (const [slot, name] of [['weapon.mainhand', 'stone_sword'], ['weapon.offhand', 'shield'], ['armor.head', 'iron_helmet'],
      ['armor.chest', 'iron_chestplate'], ['armor.legs', 'iron_leggings'], ['armor.feet', 'iron_boots']])
      t.oracle(`execute if items entity {agent} ${slot} minecraft:${name}`, 1);
    return { held: bot.heldItem.name, entityHeld: bot.entity.heldItem?.name, equipment: bot.entity.equipment.map(item => item?.name ?? null),
      slots: [5, 6, 7, 8, 45].map(slot => bot.inventory.slots[slot]?.name), missing, nowhere, again };
  });

test('unequip empties every equipment slot', ['bot.unequip'],
  { setup: supply('minecraft:stone_sword', 'minecraft:shield', 'minecraft:iron_helmet', 'minecraft:iron_boots') }, async t => {
    await stocked();
    await bot.equip('stone_sword');
    await bot.equip('shield', 'off-hand');
    await bot.equip('iron_helmet', 'head');
    await bot.equip('iron_boots', 'feet');
    for (const slot of ['hand', 'off-hand', 'head', 'feet', 'torso']) await bot.unequip(slot);
    const nowhere = await failure(bot.unequip('belt'));
    await bot.waitForTicks(2);
    t.oracle('execute if items entity {agent} armor.* *', false);
    t.oracle('execute if items entity {agent} weapon.* *', false);
    return { held: bot.heldItem, equipment: bot.entity.equipment.filter(Boolean).length,
      inventory: bot.inventory.items().map(item => item.name).sort(), nowhere };
  });

test('setQuickBarSlot picks what is held', ['bot.setQuickBarSlot', 'bot.quickBarSlot'],
  { setup: supply('minecraft:stone_sword', 'minecraft:torch 5') }, async t => {
    await stocked();
    await bot.moveSlotItem(find('torch').slot, 38);
    bot.setQuickBarSlot(2);
    await bot.waitForTicks(2);
    let refused;
    try { bot.setQuickBarSlot(9); } catch (error) { refused = error.code; }
    t.oracle(`execute if items entity {agent} weapon.mainhand minecraft:${bot.heldItem.name}`, bot.heldItem.count);
    return { selected: bot.quickBarSlot, held: [bot.heldItem.name, bot.heldItem.count], refused };
  });

test('clickWindow picks up, places, quick-moves, swaps and throws', ['bot.clickWindow', 'bot.moveSlotItem'],
  { setup: supply('minecraft:apple 10', 'minecraft:bread 2') }, async t => {
    await stocked();
    const slots = () => bot.inventory.slots.map((item, slot) => item && [slot, item.name, item.count]).filter(Boolean);
    const start = find('apple').slot;
    await bot.lookAt(at(5, 1, -5), true);   // away from the chests and where give puts the player
    await bot.clickWindow(start, 0, 0);                  // the stack onto the cursor
    const cursor = [bot.inventory.selectedItem.name, bot.inventory.selectedItem.count];
    await bot.clickWindow(20, 1, 0);                     // one into 20
    await bot.clickWindow(21, 0, 0);                     // the rest into 21
    const placed = slots();
    await bot.clickWindow(21, 0, 1);                     // quick-move 21 to the hotbar
    const quick = slots();
    await bot.clickWindow(20, 4, 2);                     // swap 20 with hotbar 4
    await bot.clickWindow(40, 0, 4);                     // throw one from hotbar 4
    await bot.moveSlotItem(find('bread').slot, 30);
    const before = slots();
    await bot.clickWindow(find('apple').slot, 0, 0);
    await bot.clickWindow(-999, 0, 0);                   // drop the cursor's 9
    const errors = [await failure(bot.clickWindow(30, 0, 5)), await failure(bot.clickWindow(30, 7, 0)),
      await failure(bot.clickWindow(99, 0, 0)), await failure(bot.clickWindow(-999, 0, 1))];
    t.oracle(thrown('apple'), 10);
    t.oracle('execute if items block ~2 ~ ~ container.* *', false);
    return { cursor, placed, quick, before, after: slots(), errors };
  });

test('toss and tossStack drop items', ['bot.toss', 'bot.tossStack', 'Entity.getDroppedItem'],
  { setup: supply('minecraft:apple 10', 'minecraft:bread 3') }, async t => {
    await stocked();
    await bot.lookAt(at(5, 1, -5), true);   // away from the chests and where give puts the player
    await bot.toss('apple', null, 4);
    await bot.tossStack(find('bread'));
    const missing = await failure(bot.toss('diamond', null, 1));
    const nothing = await failure(bot.tossStack(null));
    await bot.waitForTicks(10);
    // Counted by item: the game may merge dropped stacks or not.
    const dropped = {};
    for (const entity of Object.values(bot.entities)) {
      if (entity.name !== 'item') continue;
      const item = entity.getDroppedItem();
      dropped[item.name] = (dropped[item.name] ?? 0) + item.count;
    }
    t.oracle(thrown('apple'), 4);
    t.oracle(thrown('bread'), 3);
    return { dropped, left: bot.inventory.count('apple'), missing, nothing };
  });

test('give tosses items to a player, who collects them', ['bot.give', 'bot.owner', 'bot.event:playerCollect'],
  { setup: [...supply('minecraft:apple 5', 'minecraft:bread 2'), 'clear @s', 'tp @s ~ ~ ~3'] }, async t => {
    await stocked();
    const collected = nextEvent('playerCollect', { ms: 8000, where: collector => collector.username === bot.owner });
    const given = await bot.give(bot.owner, 'apple', 3);
    const [collector, item] = await collected;
    // The player picks up the rest over the next ticks.
    for (let i = 0; i < 40 && Object.values(bot.entities).some(entity => entity.name === 'item'); i++) await bot.waitForTicks(2);
    const nobody = await failure(bot.give('nobody_here', 'apple'));
    const none = await failure(bot.give(bot.owner, 'diamond'));
    t.oracle('execute if items entity @s container.* minecraft:apple', 3);
    return { given, collector: collector.username === bot.owner, item: item.getDroppedItem?.()?.name ?? null, left: bot.inventory.count('apple'), nobody, none };
  });

// The player stands close beyond a glass wall, so the agent tosses from where it is and the apples fall back on its side.
test('give fails when the items don\'t reach the player', ['bot.give', 'bot.owner'],
  { setup: [...supply('minecraft:apple 3'), 'clear @s', 'tp {agent} ~ ~ ~', 'fill ~-1 ~ ~1 ~1 ~2 ~1 minecraft:glass', 'tp @s ~ ~ ~2.5'] },
  async t => {
    // The wall stood throughout; clearing it leaves the arena as the next case expects.
    t.oracle('fill ~-1 ~ ~1 ~1 ~2 ~1 minecraft:air', 9);
    await stocked();
    const refused = await failure(bot.give(bot.owner, 'apple'));
    t.oracle('execute if items entity @s container.* minecraft:apple', false);
    return { refused };
  });

test('consume refuses food when full', ['bot.consume'],
  { setup: [...supply('minecraft:cooked_beef 5'), 'effect give {agent} minecraft:saturation 1 255'] }, async t => {
    await stocked();
    await bot.equip('cooked_beef');
    let refused;
    try { await bot.consume(); } catch (error) { refused = { code: error.code, reason: error.reason }; }
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:cooked_beef', 5);
    return { refused, food: bot.food };
  });

test('consume eats always-edible food and drinks at full hunger', ['bot.consume', 'bot.food'],
  { setup: [...supply('minecraft:golden_apple 3', 'minecraft:potion'),
    'effect give {agent} minecraft:saturation 1 255'] }, async t => {
    await stocked();
    const full = bot.food;
    await bot.equip('golden_apple');
    await bot.consume();
    await bot.equip('potion');
    await bot.consume();
    const apples = bot.inventory.count('golden_apple');
    await bot.store(box(), 'golden_apple');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:glass_bottle', 1);
    t.oracle('execute if items block ~ ~ ~-2 container.* minecraft:golden_apple', apples);
    return { full, apples, held: bot.heldItem.name };
  });

test('activateItem draws a bow and deactivateItem looses an arrow', ['bot.activateItem', 'bot.deactivateItem', 'bot.usingHeldItem'],
  { setup: supply('minecraft:bow', 'minecraft:arrow 5', 'minecraft:shield') }, async t => {
    await stocked();
    await bot.equip('bow');
    await bot.equip('shield', 'off-hand');
    await bot.lookAt(at(0, 2, 12), true);
    const idle = bot.usingHeldItem;
    bot.activateItem();
    await bot.waitForTicks(20);
    const drawing = bot.usingHeldItem;
    bot.deactivateItem();
    await bot.waitForTicks(5);
    const loosed = bot.usingHeldItem;
    bot.activateItem(true);
    await bot.waitForTicks(5);
    const shielding = bot.usingHeldItem;
    bot.deactivateItem();
    await bot.waitForTicks(5);
    t.oracle('execute if entity @e[type=arrow,distance=..48]');
    return { idle, drawing, loosed, shielding, after: bot.usingHeldItem, arrows: bot.inventory.count('arrow') };
  });

test('writeBook and signBook write books', ['bot.writeBook', 'bot.signBook'],
  { setup: supply('minecraft:writable_book', 'minecraft:writable_book', 'minecraft:apple') }, async t => {
    await stocked();
    const [first, second] = bot.inventory.items().filter(item => item.name === 'writable_book').map(item => item.slot);
    await bot.writeBook(first, ['Hello', 'World']);
    await bot.signBook(second, ['Signed page'], 'someone else', 'Conformance');
    const notBook = await failure(bot.writeBook(find('apple').slot, ['x']));
    const written = bot.inventory.slots[first], signed = bot.inventory.slots[second];
    await bot.equip(written);
    await bot.equip(signed, 'off-hand');
    t.oracle('execute if items entity {agent} weapon.mainhand minecraft:writable_book[writable_book_content~{pages:{size:2}}]', 1);
    t.oracle('execute if items entity {agent} weapon.offhand minecraft:written_book[written_book_content~{title:"Conformance",pages:{size:1}}]', 1);
    const book = signed.componentMap.get('written_book_content').data;
    return { pages: written.componentMap.get('writable_book_content').data.pages.map(page => page.content),
      signed: [signed.name, book.rawTitle, book.author === bot.username, book.pages.map(page => text(page.content))], notBook };
  });

test('items made in a script and the item tables', ['Item', 'Registry.itemsByName', 'Registry.itemsByName[].id', 'Registry.itemsByName[].name',
  'Registry.itemsByName[].displayName', 'Registry.itemsByName[].stackSize', 'Registry.items[].id', 'Registry.items[].displayName',
  'Registry.items[].stackSize', 'Registry.foodsByName', 'Registry.enchantmentsByName', 'Registry.enchantmentsByName[].id',
  'Registry.enchantmentsByName[].name', 'Registry.enchantmentsByName[].maxLevel'], async () => {
  const sword = new Item('diamond_sword', 1), pearls = new Item(bot.registry.itemsByName.ender_pearl.id, 3);
  const byName = bot.registry.itemsByName.cooked_beef, byId = bot.registry.items[byName.id];
  const sharpness = bot.registry.enchantmentsByName.sharpness;
  return {
    sword: [sword.name, sword.count, sword.stackSize, sword.maxDurability, sword.durabilityUsed, sword.componentMap.size],
    pearls: [pearls.name, pearls.count, pearls.stackSize],
    beef: [byName.name, byName.displayName, byName.stackSize, byId.id === byName.id, byId.name, byId.displayName, byId.stackSize],
    food: Object.keys(bot.registry.foodsByName.cooked_beef ?? {}).length > 0,
    sharpness: [sharpness.name, sharpness.maxLevel, Number.isInteger(sharpness.id)],
    unknown: (() => { try { new Item('no_such_item', 1); return null; } catch (error) { return error.name; } })(),
  };
});
