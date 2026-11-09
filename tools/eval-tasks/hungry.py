"""Recover from starving and hurt, in survival: cows to hunt, a furnace and coal for cooking.

Scored by food and health at the end, half each.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('stone_sword', 1), ('coal', 8)]), 'setblock -44 67 -14 furnace[facing=east]',
         *[f'summon cow {x} 67 {z} {{PersistenceRequired:1b}}' for x, z in [(-58, -24), (-56, 0), (-50, -30)]]]
# Hunger drains food to nothing in about 10 seconds; the damage takes half the hearts.
after_spawn = [f'effect give {_grade.AGENT} hunger 10 250', f'damage {_grade.AGENT} 10']
camera = _site.camera
prompt = "You're starving and hurt. Get yourself back to full food and health. There are cows in the clearing, a sword and coal in the chest next to you, and a furnace."
budget_minutes = 15


def score(game, agent):
    vitals = _grade.vitals(game, agent)
    return 0.5 * vitals['health'] / vitals['maxHealth'] + 0.5 * vitals['food'] / 20
