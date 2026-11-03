"""Get on top of an 8-block stone plateau ringed by water, in survival, without digging into it.

There's a shovel but no blocks: pillaring or stairs need dirt dug first. Digging into the plateau halves the score.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
# The player watches from a tree top to the east; the agent stands on the forest floor.
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
plateau = ((-60, 63, -6), (-52, 74, 2))
setup = [*_site.flat, 'fill -62 63 -8 -50 66 4 water', f'fill {_grade.xyz(plateau[0])} {_grade.xyz(plateau[1])} stone',
         f'setblock {_grade.xyz(chest)} chest[facing=east]', f'item replace block {_grade.xyz(chest)} container.0 with stone_shovel']
camera = ((-40, 80, 8), (-56, 70, -2))
prompt = "Get on top of the stone plateau to the west and stand there, without digging into it. There's a shovel in the chest next to you."
budget_minutes = 15


def score(game, agent):
    (x1, y1, z1), (x2, y2, z2) = plateau
    on_top = game.check(f'execute if entity @e[type=too_many_agents:clawd,x={x1},y={y2 + 1},z={z1},dx={x2 - x1},dy=3,dz={z2 - z1}]')[0]
    whole = (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1)
    intact = _grade.count(game, plateau[0], plateau[1], 'stone') >= whole
    return on_top * (1 if intact else 0.5)
