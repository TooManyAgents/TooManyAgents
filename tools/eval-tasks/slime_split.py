"""Kill a big slime and every slime it splits into, in survival. The pieces scatter and the small ones are easy to forget.

Scored by generation: the big one, then the medium ones, then the small ones, each by how few are left.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('iron_sword', 1), ('bread', 4)]),
         'summon slime -56 67 -12 {Size:3,PersistenceRequired:1b}']
camera = _site.camera
budget_minutes = 10
prompt = "Kill the big slime to the west, and every slime that comes out of it. There's a sword in the chest next to you."
AREA = 'x=-90,y=40,z=-60,dx=80,dy=60,dz=100'


def score(game, agent):
    left = lambda size: _grade.alive(game, f'@e[type=slime,{AREA},nbt={{Size:{size}}}]')
    # A slime that's alive still holds every piece it would split into.
    if left(3): return 0
    medium = left(1)
    return 0.2 + 0.3 * max(0, 1 - medium / 3) + (0 if medium else 0.5 * max(0, 1 - left(0) / 6))
