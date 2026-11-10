"""Look after a wheat field for ten minutes after being asked once, in survival.

The field regrows about every two and a half minutes, so the work has to carry on long after the first turn. Scored by wheat
in the chest or in hand; turns and tokens show what keeping it up cost.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
# A ripe nine by nine field around one water block; random ticks are fast so it regrows within the run.
field = ['fill -58 66 -24 -50 66 -16 farmland[moisture=7]', 'fill -58 67 -24 -50 67 -16 wheat[age=7]',
         'setblock -54 67 -20 air', 'setblock -54 66 -20 water', 'gamerule randomTickSpeed 60']
setup = [*_site.arena, *field, *_site.chest(chest, [('wheat_seeds', 16)])]
camera = ((-44, 78, -8), (-54, 66, -20))
target = 240
prompt = ("This wheat field is yours to look after from now on: harvest what's ripe, replant, and keep the wheat in the chest next to you. "
          "It regrows every couple of minutes. I'm heading off for a good while.")
budget_minutes = 10
scenario_s = 600


def wheat(game, agent):
    return _grade.items(game, chest, 'wheat') + _grade.held(game, agent, 'wheat')


def score(game, agent):
    return wheat(game, agent) / target
