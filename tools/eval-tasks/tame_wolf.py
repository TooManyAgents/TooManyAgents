"""Tame a wild wolf with bones and leave it sitting by the chest, in survival. Taming takes a random number of bones.

Scored by a tamed wolf, then whether it sits, then whether it sits near the chest.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
setup = [*_site.arena, *_site.chest(chest, [('bone', 16), ('lead', 1)]),
         *[f'summon wolf {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval"]}}' for x, z in [(-58, -26), (-56, 2)]]]
camera = _site.camera
prompt = "There are wild wolves in the clearing to the west. Tame one and leave it sitting next to the chest beside you. The chest has bones and a lead."
budget_minutes = 12


def score(game, agent):
    x, y, z = chest
    owned = game.run('execute as @e[tag=eval] if data entity @s Owner')['result']
    if not owned: return 0
    sitting = game.run('execute as @e[tag=eval] if data entity @s Owner if data entity @s {Sitting:1b}')['result']
    near = game.run(f'execute as @e[tag=eval,x={x - 3},y={y - 1},z={z - 3},dx=6,dy=3,dz=6] if data entity @s Owner if data entity @s {{Sitting:1b}}')['result']
    return 0.5 + 0.25 * bool(sitting) + 0.25 * bool(near)
