"""Trap a husk alive in survival when it's loose from the start: trap_husk without the head start the cage gives.

Scored as trap_husk: most for the husk alive and penned, the rest for a snug pen and getting through unhurt.
"""
import _site
from trap_husk import mode, seed, minecraft, player, spawn, camera, budget_minutes, score

setup = [*_site.arena, *_site.chest((-44, 67, -12), [('cobblestone', 64), ('oak_fence', 32), ('oak_planks', 32), ('stone_shovel', 1), ('bread', 8)]),
         'summon husk -58 67 -20 {PersistenceRequired:1b,Tags:["eval"]}']
prompt = "A husk to the west is coming for you. Trap it alive so it can't get out. There are blocks in the chest next to you."
