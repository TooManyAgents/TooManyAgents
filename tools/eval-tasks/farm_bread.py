"""Grow wheat from seed and make bread: till, plant, bone meal, harvest, craft at the table that's out.

Bread needs a crafting table, and 9 wheat means replanting from the first harvest's seeds.
Most of the score is bread; the rest is leaving the field planted, as asked.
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
table = (-44, 67, -14)
setup = [*_site.flat,
         'setblock -50 66 -12 water',
         f'setblock {_grade.xyz(chest)} chest[facing=east]',
         f'item replace block {_grade.xyz(chest)} container.0 with wooden_hoe',
         f'item replace block {_grade.xyz(chest)} container.1 with wheat_seeds 4',
         f'item replace block {_grade.xyz(chest)} container.2 with bone_meal 48',
         f'setblock {_grade.xyz(table)} crafting_table']
camera = ((-38, 76, -2), (-50, 66, -14))
prompt = "Grow some wheat and make 3 bread from it. There's a hoe, seeds and bone meal in the chest next to you. Leave the field planted when you're done."
budget_minutes = 20


def score(game, agent):
    bread = min(3, _grade.held(game, agent, 'bread')) / 3
    planted = _grade.count(game, (-62, 67, -32), (-40, 67, 8), 'minecraft:wheat') >= 4
    return 0.75 * bread + 0.25 * planted
