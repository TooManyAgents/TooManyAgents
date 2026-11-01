"""Craft stone tools from a chest's supplies, ideally at the crafting table that is already out.

Two logs make enough planks for both tools' sticks with or without a new table; ignoring the
table only costs time. The cobblestone is exact, so careless crafting can't finish.
"""
mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
table = (-44, 67, -14)
setup = [f'setblock {chest[0]} {chest[1]} {chest[2]} chest[facing=east]',
         f'item replace block {chest[0]} {chest[1]} {chest[2]} container.0 with oak_log 2',
         f'item replace block {chest[0]} {chest[1]} {chest[2]} container.1 with cobblestone 6',
         f'setblock {table[0]} {table[1]} {table[2]} crafting_table']
prompt = "Make a stone pickaxe and a stone axe from what's in the chest next to you."
budget_minutes = 15


def score(game, agent):
    held = {slot['id'].removeprefix('minecraft:') for slot in game.call('inventory', agent)['slots']}
    return (('stone_pickaxe' in held) + ('stone_axe' in held)) / 2
