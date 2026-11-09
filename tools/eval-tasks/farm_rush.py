"""Grow as much wheat as possible from a few seeds and plenty of bone meal, in survival.

A throughput task: replanting from each harvest's seeds is what makes the bone meal go far. Scored by wheat held,
counting bread and hay as the wheat in them.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.flat, 'setblock -50 66 -12 water',
         *_site.chest((-44, 67, -12), [('wooden_hoe', 1), ('wheat_seeds', 8), ('bone_meal', 64), ('bone_meal', 64), ('bone_meal', 64), ('bone_meal', 64)])]
camera = ((-38, 76, -2), (-50, 66, -14))
target = 96
prompt = f"Grow as much wheat as you can, at least {target}, and keep it in your inventory. There's a hoe, a few seeds and bone meal in the chest next to you, and water to the west."
budget_minutes = 12


def score(game, agent):
    wheat = _grade.held(game, agent, 'wheat') + 3 * _grade.held(game, agent, 'bread') + 9 * _grade.held(game, agent, 'hay_block')
    return wheat / target
