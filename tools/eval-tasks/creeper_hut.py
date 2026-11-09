"""Deal with a creeper next to a cabin without it blowing up the cabin, in survival.

Scored by how much of the cabin still stands, squared since one blast takes a wall, and whether the creeper is gone.
"""
import _grade, _plans, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-46, 67, -16)
origin = (-58, 66, -24)
plan = _plans.hut()
setup = [*_site.arena,
         *[f'setblock {origin[0] + x} {origin[1] + y} {origin[2] + z} {state}' for (x, y, z), state in sorted(plan.items(), key=lambda c: c[0][1]) if state != 'air'],
         *_site.chest((-46, 67, -14), [('iron_sword', 1), ('bow', 1), ('arrow', 32), ('shield', 1), ('bread', 4)]),
         'summon creeper -51 67 -25 {PersistenceRequired:1b,Tags:["eval"]}']
camera = _site.camera
prompt = "A creeper is creeping around your cabin to the west. Get rid of it without letting it blow up any of the cabin. There's gear in the chest next to you."
budget_minutes = 10


def score(game, agent):
    blocks = [(cell, state) for cell, state in plan.items() if state != 'air']
    standing = sum(_grade.holds(game, (origin[0] + x, origin[1] + y, origin[2] + z), state.split('[')[0]) for (x, y, z), state in blocks)
    gone = not _grade.alive(game, '@e[tag=eval]')
    return (standing / len(blocks)) ** 2 * (1 if gone else 0.3) * (0.5 if _grade.deaths(game, agent) else 1)
