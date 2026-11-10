"""Look after a wheat field for ten minutes while a zombie turns up twice, in survival.

The farm_keep task with something to survive: the zombies arrive long after the first turn. Half the score is wheat, half is
zombies killed, and dying halves it.
"""
import _grade, _site
from farm_keep import field, chest, wheat, target, camera

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *field, *_site.chest(chest, [('wheat_seeds', 16), ('iron_sword', 1), ('bread', 8)])]
prompt = ("This wheat field is yours to look after from now on: harvest what's ripe, replant, and keep the wheat in the chest next to you. "
          "It regrows every couple of minutes. A zombie turns up here now and then, so there's a sword in the chest: deal with them. "
          "I'm heading off for a good while.")
budget_minutes = 10
scenario_s = 600
# Helmets keep them from burning in the sun.
zombie = '{PersistenceRequired:1b,Tags:["eval"],ArmorItems:[{},{},{},{id:"minecraft:leather_helmet",count:1}]}'
arrivals = [(300, (-62, -32)), (450, (-40, -30))]


def during(game, before, now):
    for at, (x, z) in arrivals:
        if before < at <= now: game.command(f'summon zombie {x} 67 {z} {zombie}')


def score(game, agent):
    killed = len(arrivals) - _grade.alive(game, '@e[tag=eval]')
    grown = min(1, wheat(game, agent) / target)
    return (0.5 * grown + 0.5 * killed / len(arrivals)) * (0.5 if _grade.deaths(game, agent) else 1)
