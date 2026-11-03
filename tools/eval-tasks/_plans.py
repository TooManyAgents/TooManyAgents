"""Build plans for the build tasks: a plan is {(x, y, z): 'block[state]'} relative to its min corner.

Tasks hand the agent a plan as a vanilla structure file and score the build cell by cell from the world.
"""
import gzip
from pathlib import Path
import struct
import zipfile

DATA_VERSION = 3955  # 1.21.1


def hut():
    """A 5x5 cabin: log corners, a door, two windows, a wall torch, a stair-rimmed roof and a lantern."""
    cells = {}
    for x in range(5):
        for z in range(5):
            edge = x in (0, 4) or z in (0, 4)
            cells[(x, 0, z)] = 'cobblestone' if edge else 'oak_planks'
            for y in (1, 2):
                corner = x in (0, 4) and z in (0, 4)
                cells[(x, y, z)] = 'oak_log[axis=y]' if corner else 'oak_planks' if edge else 'air'
            if x in (0, 4) or z in (0, 4):
                facing = 'south' if z == 0 else 'north' if z == 4 else 'east' if x == 0 else 'west'
                cells[(x, 3, z)] = f'oak_stairs[facing={facing},half=bottom]'
            else:
                cells[(x, 3, z)] = 'oak_planks'
            cells[(x, 4, z)] = 'air'
    cells[(2, 1, 0)] = 'oak_door[facing=south,half=lower,hinge=left]'
    cells[(2, 2, 0)] = 'oak_door[facing=south,half=upper,hinge=left]'
    cells[(0, 2, 2)] = 'glass_pane'
    cells[(4, 2, 2)] = 'glass_pane'
    cells[(2, 2, 3)] = 'wall_torch[facing=north]'
    cells[(2, 4, 2)] = 'lantern[hanging=false]'
    return cells


def materials(plan):
    """Items to place the whole plan, by item name."""
    counts = {}
    for state in plan.values():
        name = state.split('[')[0]
        if name == 'air' or 'half=upper' in state: continue
        name = {'wall_torch': 'torch'}.get(name, name)
        counts[name] = counts.get(name, 0) + 1
    return counts


def score(game, origin, plan):
    """The fraction of blocks placed with the planned properties, scaled by the fraction of planned air left clear."""
    ox, oy, oz = origin
    right = {cell: game.check(f'execute if block {ox + cell[0]} {oy + cell[1]} {oz + cell[2]} {state}')[0] for cell, state in plan.items()}
    blocks = [cell for cell, state in plan.items() if state != 'air']
    air = [cell for cell, state in plan.items() if state == 'air']
    return sum(right[cell] for cell in blocks) / len(blocks) * (sum(right[cell] for cell in air) / len(air) if air else 1)


def vanilla(name):
    """A structure from the game's own data, e.g. village/plains/houses/plains_medium_house_1, as (size, {cell: block name})."""
    jar = next((Path(__file__).parents[2] / 'build/moddev/artifacts').glob('*client-extra*.jar'))
    data = gzip.decompress(zipfile.ZipFile(jar).read(f'data/minecraft/structure/{name}.nbt'))
    root, _ = _read(data, 3 + struct.unpack_from('>H', data, 1)[0], 10)
    palette = [entry['Name'].removeprefix('minecraft:') for entry in root['palette']]
    return tuple(root['size']), {tuple(block['pos']): palette[block['state']] for block in root['blocks']}


def turned(cell, size, rotation):
    """Where a cell lands from the min corner after turning the plan clockwise seen from above, as vanilla turns structures."""
    x, y, z = cell
    sx, _, sz = size
    return {0: (x, y, z), 90: (sz - 1 - z, y, x), 180: (sx - 1 - x, y, sz - 1 - z), 270: (z, y, sx - 1 - x)}[rotation]


def score_copy(game, reference, copy, kinds):
    """Like score, against a reference built in the world: kinds maps offsets from both min corners to 'air' or 'block'.

    Rows that match whole are checked with one command, the rest cell by cell.
    """
    right = {}
    rows = {}
    for offset in kinds: rows.setdefault(offset[1:], []).append(offset[0])
    at = lambda corner, x, y, z: f'{corner[0] + x} {corner[1] + y} {corner[2] + z}'
    for (y, z), xs in rows.items():
        lo, hi = min(xs), max(xs)
        if game.check(f'execute if blocks {at(reference, lo, y, z)} {at(reference, hi, y, z)} {at(copy, lo, y, z)} all')[0]:
            for x in xs: right[(x, y, z)] = True
        else:
            for x in xs: right[(x, y, z)] = game.check(f'execute if blocks {at(reference, x, y, z)} {at(reference, x, y, z)} {at(copy, x, y, z)} all')[0]
    blocks = [cell for cell, kind in kinds.items() if kind == 'block']
    air = [cell for cell, kind in kinds.items() if kind == 'air']
    return sum(right[cell] for cell in blocks) / len(blocks) * (sum(right[cell] for cell in air) / len(air) if air else 1)


def structure(plan):
    """The plan as a gzipped vanilla structure (.nbt), as a structure block would save it."""
    size = [max(cell[i] for cell in plan) + 1 for i in range(3)]
    palette = sorted(set(plan.values()))
    blocks = [{'pos': ('ints', list(cell)), 'state': ('int', palette.index(state))} for cell, state in sorted(plan.items())]
    root = {'DataVersion': ('int', DATA_VERSION), 'size': ('ints', size), 'entities': ('compounds', []),
            'palette': ('compounds', [_state(state) for state in palette]), 'blocks': ('compounds', blocks)}
    return gzip.compress(b'\x0a' + _string('') + _compound(root))


def _state(text):
    name, _, properties = text.partition('[')
    tag = {'Name': ('string', 'minecraft:' + name)}
    if properties:
        pairs = (pair.split('=') for pair in properties.rstrip(']').split(','))
        tag['Properties'] = ('compound', {key: ('string', value) for key, value in pairs})
    return tag


def _read(data, i, kind):
    """One NBT payload of this kind at i, as Python values, and where it ends."""
    fixed = {1: '>b', 2: '>h', 3: '>i', 4: '>q', 5: '>f', 6: '>d'}
    if kind in fixed: return struct.unpack_from(fixed[kind], data, i)[0], i + struct.calcsize(fixed[kind])
    if kind == 8:
        n = struct.unpack_from('>H', data, i)[0]
        return data[i + 2:i + 2 + n].decode(), i + 2 + n
    if kind == 9:
        inner, n = data[i], struct.unpack_from('>i', data, i + 1)[0]
        values, i = [], i + 5
        for _ in range(n):
            value, i = _read(data, i, inner)
            values.append(value)
        return values, i
    if kind == 10:
        values = {}
        while data[i]:
            inner, n = data[i], struct.unpack_from('>H', data, i + 1)[0]
            key, i = data[i + 3:i + 3 + n].decode(), i + 3 + n
            values[key], i = _read(data, i, inner)
        return values, i + 1
    width = {7: 1, 11: 4, 12: 8}[kind]
    n = struct.unpack_from('>i', data, i)[0]
    return data[i + 4:i + 4 + n * width], i + 4 + n * width


# Just the NBT this file writes: ints, strings, compounds and lists of ints or compounds.
def _string(text):
    data = text.encode()
    return struct.pack('>H', len(data)) + data


def _compound(entries):
    out = b''
    for key, (kind, value) in entries.items():
        tag, payload = _tag(kind, value)
        out += bytes([tag]) + _string(key) + payload
    return out + b'\x00'


def _tag(kind, value):
    if kind == 'int': return 3, struct.pack('>i', value)
    if kind == 'string': return 8, _string(value)
    if kind == 'compound': return 10, _compound(value)
    if kind == 'ints': return 9, b'\x03' + struct.pack('>i', len(value)) + b''.join(struct.pack('>i', v) for v in value)
    if kind == 'compounds': return 9, (b'\x0a' if value else b'\x00') + struct.pack('>i', len(value)) + b''.join(_compound(v) for v in value)
    raise ValueError(kind)
