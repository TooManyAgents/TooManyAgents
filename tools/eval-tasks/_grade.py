"""Grading helpers that read the world through vanilla commands."""
import json
from pathlib import Path
import subprocess
import sys

# BB's CLI against the development BB the eval's client uses.
BB = str(Path(__file__).resolve().parents[1] / 'bb')

# Blocks are counted by cloning the matches this far up, into empty sky, and clearing them again.
# Copies that can't stand there (crops, torches) break, so drops are off meanwhile.
UP = 150


def xyz(cell): return ' '.join(map(str, cell))


def count(game, a, b, block):
    """How many cells in the box from a to b hold block (a name or #tag)."""
    lo = [min(a[i], b[i]) for i in range(3)]
    hi = [max(a[i], b[i]) for i in range(3)]
    up = lambda cell: [cell[0], cell[1] + UP, cell[2]]
    game.command('gamerule doTileDrops false')
    done, n = game.check(f'clone {xyz(lo)} {xyz(hi)} {xyz(up(lo))} filtered {block} force')
    game.check(f'fill {xyz(up(lo))} {xyz(up(hi))} air')
    game.command('gamerule doTileDrops true')
    return n if done else 0


def find(game, a, b, block):
    """One cell in the box holding block, or None, halving the box until it's one cell."""
    lo = [min(a[i], b[i]) for i in range(3)]
    hi = [max(a[i], b[i]) for i in range(3)]
    if not count(game, lo, hi, block): return None
    while lo != hi:
        axis = max(range(3), key=lambda i: hi[i] - lo[i])
        middle = (lo[axis] + hi[axis]) // 2
        half = list(hi); half[axis] = middle
        if count(game, lo, half, block): hi = half
        else: lo[axis] = middle + 1
    return tuple(lo)


def holds(game, cell, block):
    return game.check(f'execute if block {xyz(cell)} {block}')[0]


def items(game, cell, item):
    """How many of an item a container holds."""
    return game.check(f'execute if items block {xyz(cell)} container.* minecraft:{item}')[1]


def held(game, agent, item):
    return sum(slot['count'] for slot in game.call('inventory', agent)['slots'] if slot['id'].removeprefix('minecraft:') == item)


def room(game, start, reach=12, limit=700):
    """The air cells reachable from start without passing a block, or None if they get out (further than reach)."""
    seen, todo, inside = {start}, [start], []
    while todo:
        cell = todo.pop()
        if cell != start: inside.append(cell)
        if len(inside) > limit: return None
        for d in ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)):
            near = (cell[0] + d[0], cell[1] + d[1], cell[2] + d[2])
            if near in seen: continue
            seen.add(near)
            if not holds(game, near, '#minecraft:air'): continue
            if max(abs(near[i] - start[i]) for i in (0, 2)) > reach or abs(near[1] - start[1]) > reach: return None
            todo.append(near)
    return inside


def lit(game, cell, level):
    """At least this bright; at midnight sky light is at most 4, so above that it's block light."""
    return game.check(f'execute positioned {xyz(cell)} if predicate '
                      f'{{condition:"minecraft:location_check",predicate:{{light:{{light:{{min:{level}}}}}}}}}')[0]


AGENT = '@e[type=too_many_agents:clawd,limit=1]'


def positions(game, selector):
    """Where each entity the selector finds stands."""
    output = game.run(f'execute as {selector} run data get entity @s Pos').get('output', [])
    return [tuple(float(v.rstrip('d')) for v in line.split('[')[-1].rstrip(']').split(', ')) for line in output if 'entity data' in line]


def alive(game, selector):
    return game.check(f'execute if entity {selector}')[1]


def health(game, selector=AGENT):
    return game.check(f'data get entity {selector} Health')[1]


def vitals(game, agent):
    """The agent body's health, maxHealth and food, as the game reports them."""
    found = []
    def walk(value):
        if isinstance(value, dict):
            if isinstance(value.get('vitals'), dict): found.append(value['vitals'])
            for inner in value.values(): walk(inner)
        elif isinstance(value, list):
            for inner in value: walk(inner)
    walk(game.call('get', agent))
    if not found: raise RuntimeError(f'No vitals for agent {agent}')
    return found[0]


def deaths(game, agent):
    """Times the agent died during its run, from what the game told it."""
    thread = game.call('get', agent)['threadId']
    log = subprocess.run([sys.executable, BB, 'thread', 'log', thread, '--json', '--all'], capture_output=True, encoding='utf-8', errors='replace').stdout
    return sum('You died: ' in json.dumps(event['data'].get('input')) for event in json.loads(log)
               if event['type'].startswith('client/') and (event.get('data') or {}).get('input'))


def solid(game, cell):
    return not holds(game, cell, '#minecraft:replaceable')


def pen(game, at, reach=10):
    """The cells a walking mob standing at `at` can reach on its level, or None once it gets further than reach.

    A mob jumps one block but not a fence or wall, and needs two clear cells to fit.
    """
    start = tuple(int(v // 1) for v in at)
    seen, todo, inside = {start}, [start], [start]
    while todo:
        x, y, z = todo.pop()
        for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            near = (x + dx, y, z + dz)
            if near in seen: continue
            seen.add(near)
            above = (near[0], y + 1, near[2])
            tall = holds(game, near, '#minecraft:fences') or holds(game, near, '#minecraft:walls') \
                or holds(game, near, '#minecraft:fence_gates[open=false]')
            if tall or solid(game, above) or solid(game, near) and solid(game, (near[0], y + 2, near[2])): continue
            if max(abs(near[0] - start[0]), abs(near[2] - start[2])) > reach: return None
            todo.append(near)
            inside.append(near)
    return inside


def passes(game, command):
    """How many of an execute command's forks passed its test; its result counts only the last fork."""
    return sum(line.startswith('Test passed') for line in game.run(command).get('output', []))
