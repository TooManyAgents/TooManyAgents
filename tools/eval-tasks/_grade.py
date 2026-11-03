"""Grading helpers that read the world through vanilla commands."""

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
