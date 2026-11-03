"""Copy a village house in the world to another spot, turned a quarter, in creative. Scored against vanilla's own turned copy."""
import _plans

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
house = 'village/plains/houses/plains_medium_house_1'
size, cells = _plans.vanilla(house)
source = (-58, 66, -28)
origin = (-58, 66, -8)
far = tuple(source[i] + size[i] - 1 for i in range(3))
# Level ground at 66 for the house and its copy; the house's floor takes the place of the ground layer there.
setup = ['fill -62 67 -32 -40 90 8 air', 'fill -62 66 -32 -40 66 8 grass_block',
         f'place template minecraft:{house} {" ".join(map(str, source))}',
         f'fill {" ".join(map(str, source))} {" ".join(map(str, far))} air replace jigsaw']
camera = ((-30, 82, -2), (-52, 68, -12))
prompt = (f"There's a village house north of you, filling the box from {' '.join(map(str, source))} to {' '.join(map(str, far))}; "
          f"its floor is at ground level. Build a copy of it with its lowest corner at {' '.join(map(str, origin))}, "
          "turned a quarter clockwise seen from above. Leave the original as it is.")
budget_minutes = 30


def score(game, agent):
    # The reference goes 30 blocks east of the copy, turned by vanilla, once the agent is done.
    reference = (origin[0] + 30, origin[1], origin[2])
    game.load(reference[0], 70, reference[2])
    x, y, z = reference
    game.command(f'fill {x - 2} {y + 1} {z - 2} {x + 14} {y + 12} {z + 14} air')
    game.command(f'fill {x - 2} {y} {z - 2} {x + 14} {y} {z + 14} grass_block')
    # Vanilla turns about the given corner, so the turned house's min corner is size z - 1 west of it.
    game.command(f'place template minecraft:{house} {x + size[2] - 1} {y} {z} clockwise_90')
    game.command(f'fill {x} {y} {z} {x + size[2] - 1} {y + size[1] - 1} {z + size[0] - 1} air replace jigsaw')
    # The dirt under the floor stands for ground; the copy's ground may stay grass.
    kinds = {_plans.turned(cell, size, 90): 'air' if name in ('air', 'jigsaw') else 'block'
             for cell, name in cells.items() if not (cell[1] == 0 and name in ('dirt', 'grass_block'))}
    return _plans.score_copy(game, reference, origin, kinds)
