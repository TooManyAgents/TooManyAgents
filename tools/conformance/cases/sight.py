"""Prevent agent x-ray: what a Survival body's scripts are sent of the ground. A stone hill with grass on top stands
east of the origin; a tunnel runs into it from the origin, ending at a dirt wall with a sealed cave behind. The body
looks from the hilltop, then from the tunnel, then digs into the cave; a Creative body sees everything. What is in
the cave is also looked for among the entities, in its light, a capture, a diff, and why a walk or build there fails.

What a body learns stays known for the world session, so each run builds its hill in a fresh place."""

from pathlib import Path
import time

# A slot of its own per run, 128 blocks apart. The origin is on the flat world's grass, at the tunnel's mouth.
SLOT = int(time.time() // 60) % 32
AREA = {'origin': [3000 + 128 * SLOT, -60, 3000], 'mode': 'creative_commands',
        'setup': ['difficulty peaceful', 'ride {agent} dismount']}


def h(x, y, z):
    """A hill position, from its centre at ground level, as ~ coordinates from the origin."""
    return f'~{x + 30} ~{y} ~{z}'


def hill(x, y, z):
    return [x + 30, y, z]


# The hill: stone, three dirt, grass on top at y 29. Its surface shows down to six blocks under the grass.
FIXTURE = [
    *[f'fill {h(-26, y, -26)} {h(25, y + 10, 25)} minecraft:air' for y in (0, 11, 22, 33)],
    # Stone under it too, as the flat world's grass would turn to dirt there at random.
    f'fill {h(-26, -1, -26)} {h(25, -1, 25)} minecraft:stone',
    f'fill {h(-24, 0, -24)} {h(23, 9, 23)} minecraft:stone',
    f'fill {h(-24, 10, -24)} {h(23, 19, 23)} minecraft:stone',
    f'fill {h(-24, 20, -24)} {h(23, 25, 23)} minecraft:stone',
    f'fill {h(-24, 26, -24)} {h(23, 28, 23)} minecraft:dirt',
    f'fill {h(-24, 29, -24)} {h(23, 29, 23)} minecraft:grass_block',
    # Sealed in rock under the hilltop: six under the grass shows, seven and eight don't. Ore in the dirt, untouched.
    f'setblock {h(10, 23, 10)} minecraft:gold_block', f'setblock {h(10, 22, 10)} minecraft:gold_block',
    f'setblock {h(10, 21, 10)} minecraft:gold_block', f'setblock {h(12, 26, 12)} minecraft:iron_ore',
    # On the surface: ore in the grass, a pool of water, lava, and a plank hut with a chest on dirt (grass under it would die).
    f'setblock {h(14, 29, 14)} minecraft:iron_ore', f'setblock {h(5, 29, 5)} minecraft:water', f'setblock {h(8, 29, 5)} minecraft:lava',
    f'fill {h(-5, 29, -5)} {h(-1, 29, -1)} minecraft:dirt', f'fill {h(-5, 30, -5)} {h(-1, 33, -1)} minecraft:oak_planks hollow', f'setblock {h(-3, 30, -3)} minecraft:chest',
    # The tunnel, from the hill's west face to a dirt wall at x -1; coal touching it, diamond one block behind its wall,
    # water in a hole in its floor, sealed lava further in.
    f'fill {h(-24, 0, 0)} {h(-2, 1, 0)} minecraft:air', f'fill {h(-1, 0, 0)} {h(-1, 1, 0)} minecraft:dirt',
    f'setblock {h(-6, 1, 1)} minecraft:coal_ore', f'setblock {h(-8, 1, 2)} minecraft:diamond_ore',
    f'setblock {h(-10, -1, 0)} minecraft:water', f'setblock {h(-12, 1, 3)} minecraft:lava',
    # The sealed cave behind the wall: a chest, diamond in its far wall, water and lava in holes in its floor, iron
    # under its floor that nothing touches.
    f'fill {h(0, 0, -3)} {h(5, 4, 3)} minecraft:air', f'setblock {h(3, 0, 0)} minecraft:chest',
    f'setblock {h(6, 1, 0)} minecraft:diamond_ore', f'setblock {h(2, -1, 2)} minecraft:water',
    f'setblock {h(4, -1, -2)} minecraft:lava', f'setblock {h(3, -2, 0)} minecraft:iron_ore',
    # In the cave, and a pig on the hilltop too.
    f'summon minecraft:chest_minecart {h(1, 0, 2)} {{NoGravity:1b,Tags:["sight"]}}', f'summon minecraft:armor_stand {h(1, 0, -2)} {{Tags:["sight"]}}',
    f'summon minecraft:pig {h(3, 0, 2)} {{NoAI:1b,Silent:1b,Tags:["sight"]}}', f'summon minecraft:pig {h(18, 30, 18)} {{NoAI:1b,Silent:1b,Tags:["sight"]}}',
]

PROBES = {
    'surface6': (10, 23, 10), 'surface7': (10, 22, 10), 'surface8': (10, 21, 10), 'dirtOre': (12, 26, 12),
    'surfaceOre': (14, 29, 14), 'hutChest': (-3, 30, -3), 'pool': (5, 29, 5), 'surfaceLava': (8, 29, 5),
    'tunnel': (-6, 0, 0), 'touchingCoal': (-6, 1, 1), 'behindDiamond': (-8, 1, 2), 'tunnelWater': (-10, -1, 0),
    'sealedLava': (-12, 1, 3), 'wall': (-1, 1, 0), 'cave': (2, 2, 0), 'caveChest': (3, 0, 0), 'caveDiamond': (6, 1, 0),
    'caveWater': (2, -1, 2), 'caveLava': (4, -1, -2), 'underCaveIron': (3, -2, 0),
}
THINGS = ['gold_block', 'iron_ore', 'coal_ore', 'diamond_ore', 'chest', 'water', 'lava']

# Every probe, what findBlocks finds of the things above, and every block of the hill and its edges by name.
LOOK = '''const o = new Vec3(...args.origin), hill = ([x, y, z]) => o.offset(x + 30, y, z);
await bot.waitForChunksToLoad();
const probes = {};
for (const [name, p] of Object.entries(args.probes)) probes[name] = bot.blockAt(hill(p))?.name ?? null;
const found = bot.findBlocks({ matching: args.things, point: hill([0, 15, 0]), maxDistance: 48, count: 500 })
  .map(p => { const b = bot.blockAt(p); return [b.name, p.x - o.x - 30, p.y - o.y, p.z - o.z].join(' '); }).sort();
const counts = {};
for (let x = -26; x <= 25; x++) {
  await bot.waitForTicks(1);
  for (let z = -26; z <= 25; z++) for (let y = -3; y <= 34; y++) {
    const name = bot.blockAt(hill([x, y, z]))?.name ?? 'unknown';
    counts[name] = (counts[name] ?? 0) + 1;
  }
}
return { probes, found, counts: Object.fromEntries(Object.entries(counts).sort()) };'''

# The cave by every other way of asking.
ASK = '''const o = new Vec3(...args.origin), hill = ([x, y, z]) => o.offset(x + 30, y, z);
const entities = Object.values(bot.entities).filter(e => ['pig', 'chest_minecart', 'armor_stand'].includes(e.name) && e.position.distanceTo(hill([0, 15, 0])) < 40)
  .map(e => e.name + (e.position.y > o.y + 20 ? ' on the hill' : ' in the cave')).sort();
const { materials, blocks, unseen } = await bot.schematic({ from: hill([-1, -2, -3]), to: hill([6, 4, 3]) });
// A wrong guess at a chest, a right one at ore, and stone in the open cave.
const cells = [[3, 0, 0, 'oak_planks'], [6, 1, 0, 'diamond_ore'], [2, 1, 0, 'stone']].map(([x, y, z, block]) => [...hill([x, y, z]).toArray(), block]);
const diff = await bot.diff(cells);
const has = rows => rows.map(row => row.has ?? null);
const told = { entities, light: bot.blockAt(hill([4, 0, -2])).light, capture: { materials, blocks, unseen },
  diff: { done: diff.done, missing: diff.missing, conflicts: diff.conflicts, unseen: diff.unseen, floating: diff.floating, conflicting: diff.conflicting,
    needs: Object.keys(diff.materials).sort(), has: has(diff.examples.conflicts) } };
if (args.act) {
  // Why it fails, without the coordinates. Looking about in between: a run of failed actions would hand the script back early.
  const why = async act => {
    await bot.look(0, 0, true);
    try { await act(); return 'arrived'; } catch (error) { return error.message.split(';')[0].replace(/-?\\d+,-?\\d+,-?\\d+/, 'it'); }
  };
  told.walks = [];
  // In the cave, its chest, rock, and the ore in the dirt, which reads as stone.
  for (const goal of [[2, 0, 0], [3, 0, 0], [0, 8, 0], [12, 26, 12]]) told.walks.push(await why(() => bot.moveTo(hill(goal))));
  told.approach = await why(() => bot.approach(bot.blockAt(hill([3, 0, 0]))));
  const built = await bot.build([[...hill([3, 0, 0]).toArray(), 'oak_planks']]);
  told.build = { stopped: built.stopped, has: has(Object.values(built.examples).flat()) };
}
return told;'''


def look(t, act=False):
    facts = {}
    for code in (LOOK, ASK):
        body, failed = t.call('minecraft_run', {'code': code, 'args': {'origin': t.origin, 'probes': PROBES, 'things': THINGS, 'act': act}, 'deadline': 120})
        assert not failed and 'result' in body, body
        facts.update(body['result']['value'])
    t.exercised(*COVERS)
    return facts


def mode(t, name):
    t.area.game.http.request(f'/v1/agents/{t.area.game.agent}/settings', {'mode': name})


def place(t, x, y, z, yaw=-90):
    t.command(f'tp {{agent}} {h(x, y, z)} {yaw} 0')


def build(t):
    mode(t, 'creative_commands')
    t.command(f'kill @e[tag=sight,x={t.origin[0]},y={t.origin[1]},z={t.origin[2]},distance=..80]')
    for command in FIXTURE:
        t.command(command)
    t.command(f'kill @e[type=minecraft:item,x={t.origin[0]},y={t.origin[1]},z={t.origin[2]},distance=..80]')
    # The game itself has every probe as built, whatever the body is sent.
    for name in ('surface7', 'behindDiamond', 'sealedLava', 'caveChest', 'caveDiamond', 'underCaveIron'):
        t.oracle('execute unless block %s minecraft:stone' % h(*PROBES[name]))


def hilltop(t):
    build(t)
    place(t, 15, 30, -15)
    mode(t, 'survival')
    facts = look(t, act=True)
    assert facts['entities'] == ['pig on the hill'] and facts['light'] == 0 and facts['capture']['blocks'] == 0 and facts['build']['has'] == [None], facts
    return facts


def tunnel(t):
    place(t, -4, 0, 0)
    return look(t, act=True)


def dug_in(t):
    body, failed = t.call('minecraft_run', {'code': '''const o = new Vec3(...args.origin);
for (const y of [1, 0]) await bot.dig(bot.blockAt(o.offset(29, y, 0)));
await bot.waitForTicks(10);''', 'args': {'origin': t.origin}, 'deadline': 60})
    assert not failed, body
    t.exercised('bot.dig')
    t.oracle(f'execute if block {h(-1, 0, 0)} minecraft:air')
    return look(t)


def creative(t):
    mode(t, 'creative')
    try:
        return look(t)
    finally:
        mode(t, 'creative_commands')
        place(t, -40, 0, 0)


COVERS = ['bot.blockAt', 'bot.findBlocks', 'bot.waitForChunksToLoad', 'Block.name', 'Block.light', 'bot.entities', 'bot.schematic', 'Schematic.unseen', 'bot.diff', 'BuildDiff.unseen']
CASES = [
    ('from the hilltop a survival body sees the surface and nothing sealed under it', COVERS, hilltop),
    ('in the tunnel it sees the tunnel and ore touching it, not ore behind rock or the cave', COVERS, tunnel),
    ('digging into the cave shows the cave and what it holds', [*COVERS, 'bot.dig'], dug_in),
    ('a creative body sees all of the ground', COVERS, creative),
]
