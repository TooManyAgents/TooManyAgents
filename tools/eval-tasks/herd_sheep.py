"""Pen five sheep that wander a meadow, in survival. Sheep follow wheat only for players, so the agent finds its own way.

Scored by the sheep that can't walk out of where they are; one tied to a post with a lead counts half.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
sheep = [(-60, -30), (-58, 4), (-48, -26), (-52, -6), (-44, 2)]
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('oak_fence', 64), ('oak_fence', 32), ('oak_fence_gate', 2), ('wheat', 16), ('lead', 4)]),
         *[f'summon sheep {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval","sheep{i}"]}}' for i, (x, z) in enumerate(sheep)]]
camera = _site.camera
prompt = "There are five sheep loose in the clearing to the west. Get them all into a pen so they can't wander off. The chest next to you has fences, wheat and leads."
budget_minutes = 20


def score(game, agent):
    """A penned sheep counts whole; one tied up with a lead counts half."""
    total = 0
    for i in range(len(sheep)):
        at = _grade.positions(game, f'@e[tag=sheep{i}]')
        if not at: continue
        if _grade.pen(game, at[0], reach=10) is not None: total += 1
        elif game.check(f'execute if data entity @e[tag=sheep{i},limit=1] leash')[0]: total += 0.5
    return total / len(sheep)
