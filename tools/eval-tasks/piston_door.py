"""Build a 2 by 2 piston door in a wall's opening, worked by a lever. Creative.

Scored by flipping the lever both ways: the share of the opening that's clear with it on times the share that's shut with it off.
"""
import time
import _grade, _site

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
lever = (-44, 67, -17)
opening = [(x, y, -20) for x in (-47, -46) for y in (67, 68)]
setup = [*_site.flat, 'fill -54 67 -20 -40 70 -20 stone_bricks', 'fill -47 67 -20 -46 68 -20 air',
         f'setblock {_grade.xyz(lever)} lever[face=floor,facing=north]']
camera = ((-37, 75, -9), (-47, 67, -20))
prompt = (f"Build a door in the 2 wide, 2 tall opening in the wall north of you, worked by the lever at {_grade.xyz(lever)}: "
          "with the lever off, blocks fill the opening; with it on, they move out of the way so it's clear to walk through. "
          "Don't move the lever.")
budget_minutes = 20


def flip(game, on):
    """Set the lever, then touch the block it's on so wiring powered through that block notices too."""
    game.check(f'setblock {_grade.xyz(lever)} lever[face=floor,facing=north,powered={"true" if on else "false"}]')
    under = (lever[0], lever[1] - 1, lever[2])
    if _grade.holds(game, under, 'grass_block'):
        game.command(f'setblock {_grade.xyz(under)} dirt')
        game.command(f'setblock {_grade.xyz(under)} grass_block')
    time.sleep(3)


def score(game, agent):
    if not _grade.holds(game, lever, 'lever'): return 0
    flip(game, False)
    shut = sum(_grade.solid(game, cell) for cell in opening) / 4
    flip(game, True)
    clear = sum(not _grade.solid(game, cell) for cell in opening) / 4
    flip(game, False)
    return shut * clear
