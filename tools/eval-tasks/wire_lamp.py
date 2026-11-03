"""Wire a lever to a lamp 19 blocks away over a low wall: dust fades after 15, so it needs a repeater.

Scored by flipping the lever both ways and watching the lamp: lighting it counts half, and it must also go out.
"""
import time
import _grade, _site

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
lever = (-46, 67, -12)
lamp = (-46, 67, -31)
setup = [*_site.flat, 'fill -62 67 -22 -40 67 -22 cobblestone',
         f'setblock {_grade.xyz(lever)} lever[face=floor,facing=north]', f'setblock {_grade.xyz(lamp)} redstone_lamp']
camera = ((-36, 78, -8), (-48, 66, -22))
prompt = f"Wire the lever next to you to the redstone lamp at {_grade.xyz(lamp)} so the lamp is on while the lever is on and off while it's off. Don't move the lever or the lamp."
budget_minutes = 15


def flip(game, on):
    """Set the lever, then touch the block it's on so wiring powered through that block notices too."""
    block = 'lever[face=floor,facing=north,powered=' + ('true' if on else 'false') + ']'
    game.check(f'setblock {_grade.xyz(lever)} {block}')
    under = (lever[0], lever[1] - 1, lever[2])
    if _grade.holds(game, under, 'grass_block'):
        game.command(f'setblock {_grade.xyz(under)} dirt')
        game.command(f'setblock {_grade.xyz(under)} grass_block')
    time.sleep(2)


def score(game, agent):
    if not _grade.holds(game, lever, 'lever') or not _grade.holds(game, lamp, 'redstone_lamp'): return 0
    game.load(*lamp)
    flip(game, False)
    off = not _grade.holds(game, lamp, 'redstone_lamp[lit=true]')
    flip(game, True)
    on = _grade.holds(game, lamp, 'redstone_lamp[lit=true]')
    return on * (0.5 + 0.5 * off)
