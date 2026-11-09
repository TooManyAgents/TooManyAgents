"""Sort what goes into a chest: cobblestone to one chest, everything else to another. Creative; a hopper filter is the usual answer.

Scored by loading the input chest with cobblestone and dirt and counting where it ends up; a misplaced item costs half a sorted one.
"""
import time
import _grade, _site

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
source, stone, rest = (-48, 69, -12), (-48, 67, -18), (-48, 67, -6)
setup = [*_site.flat, *[f'setblock {_grade.xyz(at)} chest[facing=east]' for at in (source, stone, rest)]]
camera = ((-36, 76, -8), (-48, 66, -14))
prompt = (f"Make the chest at {_grade.xyz(source)} sort what's put in it: cobblestone ends up in the chest at {_grade.xyz(stone)}, "
          f"anything else in the chest at {_grade.xyz(rest)}. It should keep working however much is put in. Don't move the chests.")
budget_minutes = 20


def score(game, agent):
    if not all(_grade.holds(game, at, 'chest') for at in (source, stone, rest)): return 0
    before = {(at, item): _grade.items(game, at, item) for at in (stone, rest) for item in ('cobblestone', 'dirt')}
    for slot in range(2): game.check(f'item replace block {_grade.xyz(source)} container.{slot} with cobblestone 16')
    for slot in range(2, 4): game.check(f'item replace block {_grade.xyz(source)} container.{slot} with dirt 16')
    time.sleep(40)
    got = lambda at, item: _grade.items(game, at, item) - before[at, item]
    right, wrong = got(stone, 'cobblestone') + got(rest, 'dirt'), got(stone, 'dirt') + got(rest, 'cobblestone')
    return max(0, right - 0.5 * wrong) / 64
