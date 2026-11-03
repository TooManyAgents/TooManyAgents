"""Sort a messy chest into three chests by the signs on them; what fits no sign stays.

The labels are only on the signs, so the agent has to read them. Scored by items in the right place.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
mess = (-44, 67, -12)
# Not in label order, so guessing from position doesn't work.
chests = {'Food': (-48, 67, -16), 'Wood': (-50, 67, -16), 'Stone': (-52, 67, -16)}
stacks = [('Wood', 'oak_log', 16), ('Wood', 'birch_log', 8), ('Wood', 'spruce_planks', 32), ('Wood', 'oak_planks', 20), ('Wood', 'dark_oak_log', 6),
          ('Stone', 'cobblestone', 64), ('Stone', 'cobblestone', 40), ('Stone', 'stone', 20), ('Stone', 'granite', 9), ('Stone', 'andesite', 14),
          ('Stone', 'diorite', 5), ('Stone', 'cobbled_deepslate', 10), ('Stone', 'stone_bricks', 12),
          ('Food', 'bread', 5), ('Food', 'apple', 3), ('Food', 'cooked_beef', 4), ('Food', 'carrot', 7), ('Food', 'potato', 6),
          ('Food', 'baked_potato', 2), ('Food', 'cookie', 8), ('Food', 'cooked_cod', 3),
          (None, 'string', 4), (None, 'feather', 6), (None, 'bone', 3), (None, 'flint', 2), (None, 'iron_ingot', 3), (None, 'redstone', 11)]
setup = [*_site.flat, f'setblock {_grade.xyz(mess)} chest[facing=east]',
         *[f'item replace block {_grade.xyz(mess)} container.{i} with {item} {n}' for i, (_, item, n) in enumerate(stacks)]]
for label, cell in chests.items():
    setup += [f'setblock {_grade.xyz(cell)} chest[facing=south]',
              f'setblock {cell[0]} {cell[1] + 1} {cell[2]} oak_sign[rotation=0]{{front_text:{{messages:[\'"{label}"\',\'""\',\'""\',\'""\']}}}}']
prompt = "The chest next to you is a mess. Sort what's in it into the three chests to the north by their signs, and leave whatever belongs to none of them where it is."
budget_minutes = 15


def score(game, agent):
    want = {}
    for label, item, n in stacks: want[(label, item)] = want.get((label, item), 0) + n
    right = sum(min(n, _grade.items(game, chests[label] if label else mess, item)) for (label, item), n in want.items())
    return right / sum(want.values())
