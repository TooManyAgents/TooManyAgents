"""What the agent sees the player do to creatures. Only a player's hits crit (an agent's body hits as its mob does), so
the test client's own player, holding a Sharpness sword, falls onto a sheep and hits it while a script listens.

A tool case's claims are only tool ids, so this case also names the events its script heard (see survival_death.py)."""

import threading
import time

AREA = {'origin': [1400, -60, 2000], 'mode': 'gamemaster',
        'setup': ['ride {agent} dismount', 'kill @e[tag=conf]', 'fill ~-4 ~ ~-4 ~6 ~4 ~4 minecraft:air', 'tp @p ~1.5 ~ ~ -90 30']}

# Item components became SNBT in 1.21.5.
SWORD = {'1.21.1': 'iron_sword[enchantments={levels:{"minecraft:sharpness":5}}]'}
NEWER_SWORD = 'iron_sword[enchantments={"minecraft:sharpness":5}]'

LISTEN = """const seen = [];
bot.on('entityCriticalEffect', e => seen.push(['critical', e.name]));
bot.on('entityMagicCriticalEffect', e => seen.push(['magicCritical', e.name]));
bot.on('entityHurt', (victim, attacker) => seen.push(['hurt', victim.name, attacker?.type]));
for (let tick = 0; tick < 400 && new Set(seen.map(([kind]) => kind)).size < 3; tick += 5) await bot.waitForTicks(5);
return seen;"""


def crits(t):
    sword = SWORD.get(t.area.game.client.target, NEWER_SWORD)
    for command in ['summon minecraft:sheep ~3 ~ ~ {Tags:["conf"],NoAI:1b}', 'data merge entity @e[type=minecraft:sheep,tag=conf,limit=1] {Health:8f}',
                    'effect give @e[type=minecraft:sheep,tag=conf] minecraft:resistance infinite 4 true',   # unhurt by any hit
                    f'item replace entity @p weapon.mainhand with minecraft:{sword}']:
        t.command(command)
    # After a long teleport the client takes a while to show the sheep it must aim at; until then the hits miss.
    t.command('tp @p ~1.5 ~ ~ -90 30')
    time.sleep(2)
    heard = {}
    listener = threading.Thread(target=lambda: heard.update(result=t.call('minecraft_run', {'code': LISTEN, 'deadline': 30})))
    listener.start()
    time.sleep(1.5)
    try:
        # Each time: above the sheep's side, facing it, falling as the attack lands.
        for _ in range(15):
            if not listener.is_alive():
                break
            t.command('tp @p ~1.5 ~1.6 ~ -90 30')
            time.sleep(0.2)
            t.area.game.http.request('/v1/ui', {'action': 'dev_press', 'button': 0})
            time.sleep(1)
    finally:
        listener.join()
        t.command('item replace entity @p weapon.mainhand with minecraft:air')
    body, failed = heard['result']
    assert not failed, body
    seen = body['result']['value']
    kinds = {row[0] for row in seen}
    t.touched.update(f'bot.event:{name}' for name, kind in [('entityCriticalEffect', 'critical'),
                                                            ('entityMagicCriticalEffect', 'magicCritical')] if kind in kinds)
    t.oracle('execute if entity @e[type=minecraft:sheep,tag=conf,distance=..5]')
    return {'seen': sorted({tuple(row) for row in seen})}


CASES = [
    ('a player\'s critical hits are seen', ['tool:minecraft_run', 'bot.event:entityCriticalEffect', 'bot.event:entityMagicCriticalEffect'], crits),
]
