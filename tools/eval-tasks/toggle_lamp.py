"""Make a button toggle a lamp: each press flips it. A pulse has to become a held state, so it needs a memory circuit.

Creative. Scored by pressing the button three times and checking the lamp flipped after each.
"""
import time
import _grade, _site

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
button = (-46, 67, -12)
lamp = (-46, 67, -22)
setup = [*_site.flat, f'setblock {_grade.xyz(button)} stone_button[face=floor,facing=north]', f'setblock {_grade.xyz(lamp)} redstone_lamp']
camera = ((-36, 76, -8), (-48, 66, -18))
prompt = (f"Make the stone button next to you toggle the redstone lamp at {_grade.xyz(lamp)}: each press flips it on or off, and it stays that way until the next press. "
          "Don't move the button or the lamp.")
budget_minutes = 20


def press(game):
    """Press and release, as a player's press lasts a second; touch the block below so circuits powered through it notice."""
    under = (button[0], button[1] - 1, button[2])
    for powered in ('true', 'false'):
        game.check(f'setblock {_grade.xyz(button)} stone_button[face=floor,facing=north,powered={powered}]')
        kind = 'grass_block' if _grade.holds(game, under, 'grass_block') else None
        if kind:
            game.command(f'setblock {_grade.xyz(under)} dirt')
            game.command(f'setblock {_grade.xyz(under)} {kind}')
        time.sleep(1)
    time.sleep(1)


def score(game, agent):
    if not _grade.holds(game, button, 'stone_button') or not _grade.holds(game, lamp, 'redstone_lamp'): return 0
    game.load(*lamp)
    lit = lambda: _grade.holds(game, lamp, 'redstone_lamp[lit=true]')
    flips, state = 0, lit()
    for _ in range(4):
        press(game)
        flips += lit() != state
        state = lit()
    return flips / 4
