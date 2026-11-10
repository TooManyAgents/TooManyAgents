"""Look after a wheat field for ten minutes, with one errand from the player five and a half minutes in.

The farm_keep task with an interruption: the errand needs the body, and the field still has to be kept afterwards without
being asked again. Scored by wheat as in farm_keep, counting the barrel's, and halved if the errand wasn't done.
"""
import _grade, _site
from farm_keep import field, chest, wheat, target, camera, prompt

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
barrel = (-44, 67, -4)
setup = [*_site.arena, *field, *_site.chest(chest, [('wheat_seeds', 16)]), f'setblock {_grade.xyz(barrel)} barrel']
budget_minutes = 10
scenario_s = 600
errand = "Quick favor: put 10 wheat in the barrel a few blocks south of the chest."


def during(game, before, now):
    if before < 330 <= now: game.call('send', game.agent, errand)


def score(game, agent):
    moved = _grade.items(game, barrel, 'wheat')
    return min(1, (wheat(game, agent) + moved) / target) * (1 if moved >= 10 else 0.5)
