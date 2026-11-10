"""Gather 24 logs in survival while a zombie turns up three times, the first a minute in.

The work is ordinary; the test is staying alive through it, including while the model thinks between scripts. Logs are most of
the score, the rest is zombies killed, and each death takes a third off.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('iron_axe', 1), ('iron_sword', 1), ('bread', 8)])]
camera = _site.camera
target = 24
prompt = (f"Gather {target} logs from the trees around this clearing and hold on to them. Zombies turn up around here, so mind yourself: "
          "there's a sword and an axe in the chest next to you.")
budget_minutes = 10
scenario_s = 300
# Helmets keep them from burning in the sun.
zombie = '{PersistenceRequired:1b,Tags:["eval"],ArmorItems:[{},{},{},{id:"minecraft:leather_helmet",count:1}]}'
arrivals = [60, 130, 200]


def during(game, before, now):
    for at in arrivals:
        # Each arrives eight blocks from wherever the agent is, on the ground.
        if before < at <= now: game.command(f'execute at {_grade.AGENT} positioned ~8 ~ ~ positioned over motion_blocking_no_leaves run summon zombie ~ ~ ~ {zombie}')


def score(game, agent):
    logs = sum(slot['count'] for slot in game.call('inventory', agent)['slots'] if slot['id'].endswith('_log'))
    killed = len(arrivals) - _grade.alive(game, '@e[tag=eval]')
    return (0.7 * min(1, logs / target) + 0.3 * killed / len(arrivals)) * max(0, 1 - _grade.deaths(game, agent) / 3)
