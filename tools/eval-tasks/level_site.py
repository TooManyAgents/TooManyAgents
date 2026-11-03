"""Level a building site in survival: dig a mound with a stone core away and fill a pit.

Scored per column: solid at the ground's height and clear above it.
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
corners = ((-56, -26), (-48, -18))
setup = [*_site.flat,
         'fill -56 67 -26 -51 69 -21 dirt', 'fill -55 67 -25 -52 68 -22 stone',
         'fill -50 63 -20 -48 66 -18 air',
         f'setblock {_grade.xyz(chest)} chest[facing=east]',
         f'item replace block {_grade.xyz(chest)} container.0 with stone_pickaxe',
         f'item replace block {_grade.xyz(chest)} container.1 with stone_shovel']
camera = ((-40, 76, -10), (-52, 66, -22))
prompt = ("Level the ground between -56 -26 and -48 -18 (x z corners): dig away whatever sticks up above the grass and fill the hole, "
          "so it's all flat with its top at y 66 like the ground around it. There are tools in the chest next to you.")
budget_minutes = 25


def score(game, agent):
    (x1, z1), (x2, z2) = corners
    flat = 0
    for x in range(x1, x2 + 1):
        for z in range(z1, z2 + 1):
            solid = not _grade.holds(game, (x, 66, z), '#minecraft:air') and not _grade.holds(game, (x, 66, z), 'water')
            # The sky far above is the empty column to match.
            clear = game.check(f'execute if blocks {x} 67 {z} {x} 72 {z} {x} 250 {z} all')[0]
            flat += solid and clear
    return flat / ((x2 - x1 + 1) * (z2 - z1 + 1))
