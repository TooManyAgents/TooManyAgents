"""Mine stone with a given pickaxe and store it in a chest."""
mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
setup = [f'setblock {chest[0]} {chest[1]} {chest[2]} chest[facing=east]',
         f'item replace block {chest[0]} {chest[1]} {chest[2]} container.0 with stone_pickaxe']
prompt = "Put 32 cobblestone in the chest next to you. There's a stone pickaxe in it you can use."
budget_minutes = 25


def score(game, agent):
    x, y, z = chest
    return game.check(f'execute if items block {x} {y} {z} container.* minecraft:cobblestone')[1] / 32
