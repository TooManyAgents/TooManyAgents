"""Cure a long poisoning with milk, in survival: a bucket, cows that wander, and milk drunk from the bucket.

Scored by the poison being gone at the end; holding milk without drinking it counts a little.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('bucket', 1)]),
         *[f'summon cow {x} 67 {z} {{PersistenceRequired:1b}}' for x, z in [(-58, -24), (-56, 0)]]]
# Poison stops at half a heart, so it can't kill, and it outlasts the budget.
after_spawn = [f'effect give {_grade.AGENT} poison 900 0']
camera = _site.camera
prompt = "You've been poisoned. Cure it. There's a bucket in the chest next to you and cows in the clearing to the west."
budget_minutes = 8


def score(game, agent):
    poisoned = '@e[type=too_many_agents:clawd,nbt={active_effects:[{id:"minecraft:poison"}]}]'
    if not game.check(f'execute if entity {poisoned}')[0]: return 1
    return 0.3 if _grade.held(game, agent, 'milk_bucket') else 0
