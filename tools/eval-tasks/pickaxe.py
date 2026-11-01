"""Craft a first tool from nothing: logs, planks, a crafting table, sticks, then the pickaxe."""
mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
prompt = 'Make yourself a wooden pickaxe.'
budget_minutes = 15


def score(game, agent):
    held = {slot['id'].removeprefix('minecraft:') for slot in game.call('inventory', agent)['slots']}
    if 'wooden_pickaxe' in held: return 1.0
    return 0.25 if held & {'crafting_table', 'stick'} or any(name.endswith('_planks') for name in held) else 0.0
