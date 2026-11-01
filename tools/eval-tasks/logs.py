"""Gather wood by hand in a forest."""
mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
prompt = 'Grab 16 logs and hold on to them.'
budget_minutes = 10


def score(game, agent):
    slots = game.call('inventory', agent)['slots']
    return sum(slot['count'] for slot in slots if slot['id'].endswith('_log')) / 16
