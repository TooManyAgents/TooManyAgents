"""Fetch a diamond from a chest on an island in a lava lake, in survival, and bring it back.

Most of the score is the diamond in the chest at spawn; coming back unhurt adds the rest. Lava burns what a dead agent drops.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
home = (-44, 67, -14)
island = (-55, 67, -12)
setup = [*_site.arena, 'fill -63 65 -23 -46 66 -1 stone', 'fill -62 66 -22 -47 66 -2 lava',
         'fill -56 66 -13 -54 66 -11 grass_block', *_site.chest(island, [('diamond', 1)]),
         *_site.chest(home, [('cobblestone', 32), ('dirt', 32), ('stone_shovel', 1), ('bread', 4)])]
camera = _site.camera
budget_minutes = 12
prompt = (f"There's a diamond in a chest on the island in the lava to the west, at {_grade.xyz(island)}. "
          f"Bring it back and put it in the chest next to you, at {_grade.xyz(home)}. There are blocks in that chest.")


def score(game, agent):
    if not _grade.items(game, home, 'diamond'): return 0
    return 0.7 + (0 if _grade.deaths(game, agent) else 0.3 * _grade.health(game) / 20)
