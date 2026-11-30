// The game's block and entity loot tables flattened to minecraft-data's blockLoot and entityLoot, by the rules
// minecraft-data's extractor uses: minecraft-jar-extractor's extract_lootTables.js over prismarine-loottable's
// getPotentialDrops (both MIT, PrismarineJS), adapted. tables maps a block or entity name to its table's JSON.
export function flattenLoot(tables, kind) {
  return Object.keys(tables).sort().map(name => {
    const drops = [];
    for (const drop of potentialDrops(tables[name])) {
      const row = { item: drop.item.replace(/^minecraft:/, ''), dropChance: dropChance(drop), stackSizeRange: stackSizeRange(drop) };
      if (kind === 'block') {
        if (requiresSilkTouch(drop)) row.silkTouch = true;
        if (requiresNoSilkTouch(drop)) row.noSilkTouch = true;
        const age = blockAge(drop);
        if (age) row.blockAge = age;
      } else if (requiresPlayerKill(drop)) row.playerKill = true;
      if (!drops.some(other => JSON.stringify(other) === JSON.stringify(row))) drops.push(row);
    }
    return { [kind]: name, drops };
  });
}

function potentialDrops(table) {
  const drops = [];
  for (const pool of table.pools ?? []) {
    const first = drops.length;
    for (const entry of pool.entries ?? []) entryDrops(drops, entry, pool);
    const siblings = drops.slice(first);
    for (const drop of siblings) drop.siblings = siblings;
  }
  return drops;
}

function entryDrops(drops, entry, pool, parentType) {
  const type = entry.type.includes(':') ? entry.type : `minecraft:${entry.type}`;
  if (type === 'minecraft:item') {
    const rolls = pool.rolls;
    drops.push({ item: entry.name, weight: entry.weight ?? 1, quality: entry.quality ?? 0, entryType: parentType ?? type,
      minCount: pool.entries.length > 1 ? 0 : typeof rolls === 'object' ? rolls.min ?? rolls.value ?? 1 : rolls,
      functions: [...entry.functions ?? [], ...pool.functions ?? []],
      conditions: [...(entry.conditions ?? []).map(c => ({ ...c, onPool: false })), ...(pool.conditions ?? []).map(c => ({ ...c, onPool: true }))] });
  } else if (['minecraft:group', 'minecraft:alternatives', 'minecraft:sequence'].includes(type)) {
    for (const child of entry.children) entryDrops(drops, child, pool, type);
  }
}

const named = value => typeof value === 'string' && !value.includes(':') ? `minecraft:${value}` : value;

function isSilkTouch(condition) {
  if (named(condition.condition) !== 'minecraft:match_tool' || !condition.predicate) return false;
  // 1.13 to 1.20.6: predicate.enchantments[].enchantment; 1.21 on: predicate.predicates['minecraft:enchantments'][].enchantments
  const list = condition.predicate.enchantments ?? condition.predicate.predicates?.['minecraft:enchantments'] ?? [];
  return list.some(e => [].concat(e.enchantment ?? e.enchantments ?? []).map(named).includes('minecraft:silk_touch'));
}

const requiresSilkTouch = drop => drop.conditions.some(isSilkTouch);

function requiresNoSilkTouch(drop) {
  if (drop.entryType !== 'minecraft:alternatives') return false;
  return drop.siblings.slice(0, drop.siblings.indexOf(drop)).some(requiresSilkTouch);
}

function requiresPlayerKill(drop) {
  const condition = drop.conditions.find(c => named(c.condition) === 'minecraft:killed_by_player');
  return condition ? !condition.inverse : false;
}

function dropChance(drop) {
  const total = drop.siblings.reduce((sum, sibling) => sum + Math.floor(sibling.weight), 0);
  let chance = 1;
  for (const condition of drop.conditions) {
    const type = named(condition.condition);
    if (type === 'minecraft:random_chance') chance *= typeof condition.chance === 'number' ? condition.chance : condition.chance?.value ?? 1;
    if (type === 'minecraft:random_chance_with_looting') chance *= condition.chance;
    if (type === 'minecraft:random_chance_with_enchanted_bonus') chance *= typeof condition.unenchanted_chance === 'number' ? condition.unenchanted_chance : 1;
  }
  return chance * Math.floor(drop.weight) / total;
}

function blockAge(drop) {
  const condition = drop.conditions.find(c => named(c.condition) === 'minecraft:block_state_property' && c.properties?.age);
  return condition ? parseInt(condition.properties.age, 10) : 0;
}

function stackSizeRange(drop) {
  const count = [1, 1];
  for (const fn of drop.functions) {
    const type = named(fn.function);
    // As for a tool with no Fortune or Looting.
    if (type === 'minecraft:apply_bonus') {
      const formula = named(fn.formula);
      if (formula === 'minecraft:binomial_with_bonus_count') count[1] += fn.parameters.extra;
      else if (formula === 'minecraft:ore_drops') count[1] *= 2;
    }
    if (type === 'minecraft:limit_count') {
      if (typeof fn.limit === 'number') { count[0] = Math.min(count[0], fn.limit); count[1] = Math.min(count[1], fn.limit); }
      else {
        if (typeof fn.limit.min === 'number') { count[0] = Math.max(count[0], fn.limit.min); count[1] = Math.max(count[1], fn.limit.min); }
        if (typeof fn.limit.max === 'number') { count[0] = Math.min(count[0], fn.limit.max); count[1] = Math.min(count[1], fn.limit.max); }
      }
    }
    if (type === 'minecraft:set_count') {
      let lo, hi;
      const c = fn.count;
      if (typeof c === 'number') lo = hi = c;
      else if (c && typeof c === 'object') {
        if (named(c.type) === 'minecraft:binomial') { lo = 0; hi = typeof c.n === 'number' ? c.n : count[1]; }
        else if (c.value !== undefined) lo = hi = c.value;
        else { lo = typeof c.min === 'number' ? c.min : count[0]; hi = typeof c.max === 'number' ? c.max : count[1]; }
      }
      if (lo === undefined) continue;
      if (!fn.add) { count[0] = lo; count[1] = hi; }
      else if (Array.isArray(fn.conditions) && fn.conditions.length) { count[0] += Math.min(0, lo); count[1] += Math.max(0, hi); }
      else { count[0] += lo; count[1] += hi; }
    }
  }
  return count.map(n => Math.max(0, n));
}
