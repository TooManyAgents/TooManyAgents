"""Smelt iron from a chest's supplies in the furnace that is already out.

The furnace isn't mentioned, so the agent has to notice it, and it holds the items until they are
taken out. Three ingots take about 30 s of game time, so polling and waiting matter.
"""
mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
furnace = (-44, 67, -14)
setup = [f'setblock {chest[0]} {chest[1]} {chest[2]} chest[facing=east]',
         f'item replace block {chest[0]} {chest[1]} {chest[2]} container.0 with raw_iron 3',
         f'item replace block {chest[0]} {chest[1]} {chest[2]} container.1 with coal 2',
         f'setblock {furnace[0]} {furnace[1]} {furnace[2]} furnace[facing=east]']
prompt = "Turn the raw iron in the chest next to you into iron ingots and keep them."
budget_minutes = 15


def score(game, agent):
    slots = game.call('inventory', agent)['slots']
    ingots = sum(slot['count'] for slot in slots if slot['id'].removeprefix('minecraft:') == 'iron_ingot')
    return min(ingots, 3) / 3
