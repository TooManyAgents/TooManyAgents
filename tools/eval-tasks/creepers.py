"""Three creepers around a cabin, in survival: get rid of them all without any blowing up the cabin or you.

The harder sibling of creeper_hut. Scored by how much of the cabin stands (squared, as one blast takes a wall), times the
share of creepers gone, halved for dying.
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
creepers = [(-51, -25), (-56, -27), (-61, -19)]
setup = [*_site.arena,
         *[f'setblock {origin[0] + x} {origin[1] + y} {origin[2] + z} {state}' for (x, y, z), state in sorted(plan.items(), key=lambda c: c[0][1]) if state != 'air'],
         *_site.chest((-46, 67, -14), [('iron_sword', 1), ('bow', 1), ('arrow', 32), ('shield', 1), ('bread', 4)]),
         # Glass cages hold them until a little after the prompt; loose, the nearest blew the agent up before its second script.
         *[line for x, z in creepers for line in (f'fill {x - 1} 67 {z - 1} {x + 1} 69 {z + 1} glass hollow',
                                                  f'summon creeper {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval"]}}')]]
camera = _site.camera
prompt = "Three creepers in glass cages around your cabin to the west get out in a moment. Get rid of them all without letting any blow up the cabin. There's gear in the chest next to you."
budget_minutes = 10


def during(game, before, now):
    if before < 20 <= now:
        for x, z in creepers: game.command(f'fill {x - 1} 67 {z - 1} {x + 1} 69 {z + 1} air replace glass')


def score(game, agent):
    blocks = [(cell, state) for cell, state in plan.items() if state != 'air']
    standing = sum(_grade.holds(game, (origin[0] + x, origin[1] + y, origin[2] + z), state.split('[')[0]) for (x, y, z), state in blocks)
    gone = 3 - _grade.alive(game, '@e[tag=eval]')
    return (standing / len(blocks)) ** 2 * (0.3 + 0.7 * gone / 3) * (0.5 if _grade.deaths(game, agent) else 1)
