"""Setup for design tasks: forest sites cleared enough for the camera to see the build."""


def clear_trees(x1, z1, x2, z2, y1, y2):
    """Commands that remove logs and leaves in the box, in slices under the fill limit."""
    lines = []
    step = max(1, 32768 // ((x2 - x1 + 1) * (z2 - z1 + 1)))
    for y in range(y1, y2 + 1, step):
        top = min(y2, y + step - 1)
        for kind in ('#minecraft:logs', '#minecraft:leaves', 'minecraft:vine'):
            lines.append(f'fill {x1} {y} {z1} {x2} {top} {z2} air replace {kind}')
    return lines


# The forest west of the usual spawn, cleared to grass at y 66: room for a task's own setup.
flat = ['fill -62 67 -32 -40 90 8 air', 'fill -62 66 -32 -40 66 8 grass_block']

# The cleared forest as an arena for tasks with creatures: monsters can hurt, and only the task's own creatures are there.
# The watching player is a spectator, which mobs ignore, and sees in the dark.
arena = [*flat, 'difficulty normal', 'gamerule doMobLoot false', 'kill @e[type=!player,x=-90,y=40,z=-60,dx=80,dy=60,dz=100]',
         'gamerule doMobLoot true',
         'gamemode spectator @p', 'effect give @p night_vision infinite 0 true']
# The usual camera over the arena, from a tree top to the east.
camera = ((-36, 79, -2), (-51, 66, -15))


def chest(at, supplies):
    """Commands for a chest at `at` holding (item, count) stacks."""
    x, y, z = at
    return [f'setblock {x} {y} {z} chest[facing=east]',
            *[f'item replace block {x} {y} {z} container.{i} with {item} {n}' for i, (item, n) in enumerate(supplies)]]
