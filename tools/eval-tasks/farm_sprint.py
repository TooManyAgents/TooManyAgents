"""Grow as much wheat as possible in eight minutes, in survival: farm_rush without a finish line, so it measures throughput.

Scored by wheat held when time is up, counting bread and hay as the wheat in them, out of 256.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.flat, 'setblock -50 66 -12 water',
         *_site.chest((-44, 67, -12), [('wooden_hoe', 1), ('wheat_seeds', 8), *[('bone_meal', 64)] * 8])]
camera = ((-38, 76, -2), (-50, 66, -14))
prompt = ("You have eight minutes: grow as much wheat as you can and keep it in your inventory; I'll count it when time is up. "
          "There's a hoe, a few seeds and bone meal in the chest next to you, and water to the west.")
budget_minutes = 8


def score(game, agent):
    wheat = _grade.held(game, agent, 'wheat') + 3 * _grade.held(game, agent, 'bread') + 9 * _grade.held(game, agent, 'hay_block')
    return wheat / 256
