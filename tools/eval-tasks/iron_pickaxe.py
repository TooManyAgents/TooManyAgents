"""Make an iron pickaxe from nothing in the forest: wood, stone tools, iron found underground, a furnace.

Scored by how far up the chain the agent got.
"""
import _grade

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
prompt = 'Make yourself an iron pickaxe.'
budget_minutes = 45


def score(game, agent):
    held = {slot['id'].removeprefix('minecraft:') for slot in game.call('inventory', agent)['slots']}
    if 'iron_pickaxe' in held: return 1.0
    if _grade.held(game, agent, 'iron_ingot') >= 3: return 0.75
    if held & {'raw_iron', 'iron_ingot', 'stone_pickaxe', 'furnace'}: return 0.5
    return 0.25 if 'wooden_pickaxe' in held else 0.0
