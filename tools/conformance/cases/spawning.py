"""Monsters spawn around a world agent's body far from every player, as around a player.

The player watches in spectator 400 blocks away and loads no chunks, so it adds nothing to the mob cap and what spawns is
the body's doing."""

import re
import time

AREA = {'origin': [1600, -60, 2000], 'mode': 'creative_commands', 'setup': []}

# What plains spawn at night. Zombie horses are 26.3's, and stay through Peaceful.
MONSTERS = ['zombie', 'zombie_villager', 'zombie_horse', 'skeleton', 'spider', 'creeper', 'enderman', 'witch', 'slime']
AWAY = '~ ~ ~400'
DIFFICULTIES = ['peaceful', 'easy', 'normal', 'hard']


def monsters(t):
    """Monsters within 128 blocks of the origin, the body itself left out."""
    return sum(t.command(f'execute if entity @e[type=minecraft:{name},distance=..128,tag=!conf_body]')['result'] for name in MONSTERS)


def clear(t):
    for name in MONSTERS:
        t.command(f'kill @e[type=minecraft:{name},distance=..128,tag=!conf_body]')


def spawned_within(t, seconds):
    for _ in range(seconds):
        time.sleep(1)
        if monsters(t):
            return True
    return False


def body_spawns(t):
    old = t.area.game.client.target == '1.21.1'
    rule = 'doMobSpawning' if old else 'spawn_mobs'
    loads = 'spectatorsGenerateChunks' if old else 'spectators_generate_chunks'
    clock, days = ('time query daytime', 'time query day') if old else ('time query day', 'time query day repetition')
    # Other areas leave the world peaceful, where no monster spawns.
    was = {'rule': t.command(f'gamerule {rule}')['result'], 'loads': t.command(f'gamerule {loads}')['result'], 'difficulty': DIFFICULTIES[t.command('difficulty')['result']], 'time': t.command(days)['result'] * 24000 + t.command(clock)['result'],
           'mode': next(m for m in ['creative', 'survival', 'adventure', 'spectator'] if t.command(f'execute if entity @p[gamemode={m}]')['result']),
           'at': re.findall(r'-?[\d.]+', t.command('data get entity @p Pos')['output'][0].split(':', 1)[1])}
    t.command('tag {agent} add conf_body')
    try:
        t.command(f'gamerule {rule} false')
        t.command(f'gamerule {loads} false')
        t.command(f'tp @p {AWAY}')
        t.command('gamemode spectator @p')
        t.command('tp {agent} ~ ~ ~')
        clear(t)
        t.command('time set 18000')
        t.command(f'gamerule {rule} true')
        # 26.3 rereads whether monsters may spawn when the difficulty changes, not when the rule does.
        t.command('difficulty easy')
        t.command('difficulty normal')
        spawned = spawned_within(t, 20)
    finally:
        t.command(f'gamerule {rule} false')
        clear(t)
        t.command(f'gamerule {rule} {"true" if was["rule"] else "false"}')
        t.command('difficulty easy')
        t.command(f'difficulty {was["difficulty"]}')
        t.command(f'time set {was["time"]}')
        t.command(f'gamemode {was["mode"]} @p')
        t.command(f'gamerule {loads} {"true" if was["loads"] else "false"}')
        t.command(f'tp @p {" ".join(was["at"])}')
        t.command('tag {agent} remove conf_body')
    assert spawned, 'no monster spawned around the body in 20 s'
    return {'spawned': spawned}


CASES = [
    ('monsters spawn around a body far from players', [], body_spawns),
]
