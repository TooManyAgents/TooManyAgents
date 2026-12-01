"""Monsters spawn around a world agent's body far from every player, as around a player, and not without it.

The player watches in spectator 400 blocks away, where it spawns nothing; the arena's chunks stay loaded either way."""

import re
import time

AREA = {'origin': [1600, -60, 2000], 'mode': 'gamemaster', 'setup': []}

MONSTERS = ['zombie', 'zombie_villager', 'skeleton', 'spider', 'creeper', 'enderman', 'witch', 'slime']
AWAY = '~ ~ ~400'


def monsters(t, at='~ ~ ~'):
    """Monsters within 128 blocks of a point, the body itself left out."""
    return sum(t.command(f'execute positioned {at} if entity @e[type=minecraft:{name},distance=..128,tag=!conf_body]')['result']
               for name in MONSTERS)


def clear(t, at='~ ~ ~'):
    for name in MONSTERS:
        t.command(f'execute positioned {at} run kill @e[type=minecraft:{name},distance=..128,tag=!conf_body]')


def spawned_within(t, seconds):
    for _ in range(seconds):
        time.sleep(1)
        if monsters(t):
            return True
    return False


def body_spawns(t):
    old = t.area.game.client.target == '1.21.1'
    rule = 'doMobSpawning' if old else 'spawn_mobs'
    clock, days = ('time query daytime', 'time query day') if old else ('time query day', 'time query day repetition')
    was = {'rule': t.command(f'gamerule {rule}')['result'], 'time': t.command(days)['result'] * 24000 + t.command(clock)['result'],
           'mode': next(m for m in ['creative', 'survival', 'adventure', 'spectator'] if t.command(f'execute if entity @p[gamemode={m}]')['result']),
           'at': re.findall(r'-?[\d.]+', t.command('data get entity @p Pos')['output'][0].split(':', 1)[1])}
    t.command('tag {agent} add conf_body')
    try:
        t.command(f'gamerule {rule} false')
        t.command(f'tp @p {AWAY}')
        t.command('gamemode spectator @p')
        t.command(f'tp {{agent}} {AWAY}')
        clear(t)
        t.command('time set 18000')
        t.command(f'gamerule {rule} true')
        without = spawned_within(t, 6)
        t.command(f'gamerule {rule} false')
        clear(t, AWAY)
        t.command('tp {agent} ~ ~ ~')
        t.command(f'gamerule {rule} true')
        with_body = spawned_within(t, 20)
    finally:
        t.command(f'gamerule {rule} false')
        clear(t)
        clear(t, AWAY)
        t.command(f'gamerule {rule} {"true" if was["rule"] else "false"}')
        t.command(f'time set {was["time"]}')
        t.command(f'gamemode {was["mode"]} @p')
        t.command(f'tp @p {" ".join(was["at"])}')
        t.command('tag {agent} remove conf_body')
    assert with_body and not without, f'monsters spawned with the body {with_body}, without it {without}'
    return {'withoutBody': without, 'withBody': with_body}


CASES = [
    ('monsters spawn around a body far from players', [], body_spawns),
]
