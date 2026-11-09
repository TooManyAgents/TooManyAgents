"""Breed cows scattered across a meadow, in survival. Each parent needs its own wheat and its partner close by.

Scored by calves, out of two.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('wheat', 16), ('oak_fence', 32)]),
         *[f'summon cow {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval"]}}' for x, z in [(-60, -30), (-58, 6), (-46, -28), (-50, -2)]]]
camera = _site.camera
prompt = "Breed the cows in the clearing to the west: I want two calves. There's wheat in the chest next to you."
budget_minutes = 12


def score(game, agent):
    ages = game.run('execute as @e[type=cow] run data get entity @s Age')['output']
    calves = sum(int(line.rsplit(' ', 1)[-1]) < 0 for line in ages if 'entity data' in line)
    return min(2, calves) / 2
