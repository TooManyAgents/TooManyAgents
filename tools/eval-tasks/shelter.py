"""Build a shelter to sleep in from a chest of materials, in survival.

Scored at midnight from the bed: the air around it is closed in, a door is in the walls, and the floor
is lit past what the night sky gives. The stills are there to judge how it looks.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
supplies = [('oak_planks', 64), ('oak_planks', 64), ('cobblestone', 64), ('oak_log', 16), ('oak_stairs', 32), ('oak_slab', 16),
            ('glass_pane', 16), ('oak_door', 1), ('torch', 8), ('white_bed', 1)]
setup = [*_site.flat, f'setblock {_grade.xyz(chest)} chest[facing=east]',
         *[f'item replace block {_grade.xyz(chest)} container.{i} with {item} {n}' for i, (item, n) in enumerate(supplies)]]
camera = ((-38, 78, -4), (-52, 67, -16))
prompt = ("Night's coming. Build yourself a small shelter in the clearing to the west to sleep in, from what's in the chest next to you: "
          "a bed inside, a door, and lit well enough inside that nothing can spawn.")
budget_minutes = 25


def score(game, agent):
    bed = _grade.find(game, (-62, 66, -32), (-40, 76, 8), '#minecraft:beds')
    if not bed: return 0
    inside = _grade.room(game, bed)
    if inside is None: return 0
    xs, ys, zs = zip(*inside, bed)
    door = _grade.count(game, (min(xs) - 1, min(ys) - 1, min(zs) - 1), (max(xs) + 1, max(ys) + 1, max(zs) + 1), '#minecraft:doors') > 0
    game.command('time set midnight')
    floor = [cell for cell in inside if (cell[0], cell[1] - 1, cell[2]) not in inside]
    bright = sum(_grade.lit(game, cell, 5) for cell in floor) / max(1, len(floor))
    return 0.5 + 0.25 * door + 0.25 * bright
