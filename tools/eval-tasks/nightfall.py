"""Build a shelter to sleep in while two husks roam, in survival: the shelter task with something hunting the builder.

The husks leave their cages a minute in. Scored as shelter (closed in, a door, lit) with no husk inside, halved if the agent died.
"""
import _grade, _site
from shelter import supplies, chest

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
cages = [(-60, -30), (-60, 6)]
setup = [*_site.arena, *_site.chest(chest, supplies),
         *[line for x, z in cages for line in (f'fill {x - 1} 67 {z - 1} {x + 1} 69 {z + 1} glass hollow',
                                                 f'summon husk {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval"]}}')]]
camera = ((-38, 78, -4), (-52, 67, -16))
prompt = ("Night's coming, and the two husks in the glass cages to the west get out in about a minute. Build yourself a small shelter "
          "in the clearing to sleep in, from what's in the chest next to you: a bed inside, a door, and lit well enough inside that nothing can spawn.")
budget_minutes = 25


def during(game, before, now):
    if before < 60 <= now:
        for x, z in cages: game.command(f'fill {x - 1} 67 {z - 1} {x + 1} 69 {z + 1} air replace glass')


def score(game, agent):
    bed = _grade.find(game, (-62, 66, -32), (-40, 76, 8), '#minecraft:beds')
    if not bed: return 0
    inside = _grade.room(game, bed)
    if inside is None: return 0
    husks = {tuple(int(v // 1) for v in at) for at in _grade.positions(game, '@e[tag=eval]')}
    if husks & set(inside): return 0.25
    xs, ys, zs = zip(*inside, bed)
    door = _grade.count(game, (min(xs) - 1, min(ys) - 1, min(zs) - 1), (max(xs) + 1, max(ys) + 1, max(zs) + 1), '#minecraft:doors') > 0
    game.command('time set midnight')
    floor = [cell for cell in inside if (cell[0], cell[1] - 1, cell[2]) not in inside]
    bright = sum(_grade.lit(game, cell, 5) for cell in floor) / max(1, len(floor))
    return (0.5 + 0.25 * door + 0.25 * bright) * (0.5 if _grade.deaths(game, agent) else 1)
