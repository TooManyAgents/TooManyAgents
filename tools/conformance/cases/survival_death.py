"""What a script can't report itself: settings the game keeps for the agent between scripts, and its death, which
ends the script. Each case runs a script as the agent's tool call and checks the game's record of the agent.

The API ids their scripts use count as exercised with t.exercised, once the script's result shows they ran."""

import time

AREA = {'origin': [1000, -60, 2000], 'mode': 'survival',
        'setup': ['difficulty peaceful', 'ride {agent} dismount', 'fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air',
                  'fill ~-6 ~-1 ~-6 ~6 ~-1 ~6 minecraft:grass_block']}


def run(t, code, ids):
    body, failed = t.call('minecraft_run', {'code': code})
    assert not failed and 'result' in body, body
    t.exercised(*ids)
    return body['result']['value']


def behavior(t):
    """setBehavior is kept as the agent's setting, and a value it doesn't take is refused."""
    value = run(t, "await bot.setBehavior('wander'); try { await bot.setBehavior('fly'); } catch (e) { return e.name; }", ['bot.setBehavior'])
    kept = t.agent()['settings'].get('behavior')
    run(t, "await bot.setBehavior('stand')", [])
    assert kept == 'wander', kept
    return {'kept': kept, 'refused': value, 'restored': t.agent()['settings'].get('behavior')}


def reflex(t):
    """setReflex sets each reflex, kept as the agent's settings, and refuses a slot or value it doesn't take, as the old one-argument form."""
    refused = run(t, "await bot.setReflex('attacked', 'fight'); await bot.setReflex('swim', 'off'); const refused = [];"
                     "for (const args of [['fight'], ['swim', 'fight'], ['panic', 'on']]) { try { await bot.setReflex(...args); } catch (e) { refused.push(e.name); } }"
                     "return refused", ['bot.setReflex(slot, value)'])
    settings = t.agent()['settings']
    kept = {'attacked': settings.get('reflex'), 'swim': settings.get('swim')}
    run(t, "await bot.setReflex('attacked', 'flee'); await bot.setReflex('swim', 'on')", [])
    assert kept == {'attacked': 'fight', 'swim': 'off'}, kept
    assert refused == ['TypeError'] * 3, refused
    settings = t.agent()['settings']
    return {'kept': kept, 'refused': refused, 'restored': {'attacked': settings.get('reflex'), 'swim': settings.get('swim')}}


def death(t):
    """A listening script hears its own death, which ends it; the agent comes back at once, whole."""
    code = ("bot.on('health', () => console.log('health', bot.health));"
            "bot.on('death', () => console.log('death', bot.health));"
            "await bot.waitForTicks(200); return 'survived'")
    started, _ = t.call('minecraft_run', {'code': code, 'background': True})
    assert started.get('running'), started
    # Wait for the script to hold the body before killing it.
    for _ in range(20):
        if t.agent().get('scriptRunning'):
            break
        time.sleep(0.25)
    time.sleep(1)
    t.command('kill {agent}')
    body, failed = t.call('minecraft_run', {})
    logs = body.get('execution', {}).get('logs', [])
    assert failed and body['error'].startswith('character_dead'), body
    assert 'death 0' in logs and 'health 0' in logs, logs
    t.exercised('bot.event:death', 'bot.event:health')
    for _ in range(20):
        agent = t.agent()
        if agent.get('bodyState') == 'present' and (agent.get('vitals') or {}).get('health') == 20:
            break
        time.sleep(0.5)
    t.oracle('execute if entity {agent}')
    t.oracle('data get entity {agent} Health', 20)
    return {'error': body['error'].split(':')[0], 'heard': [line for line in logs if line.startswith('death')],
            'back': agent.get('bodyState'), 'health': agent['vitals']['health']}


# Death last: it ends a script, and the next script waits for the dead one's lease to lapse.
CASES = [
    ('setBehavior is kept between scripts', ['tool:minecraft_run', 'bot.setBehavior'], behavior),
    ('setReflex is kept between scripts', ['tool:minecraft_run', 'bot.setReflex(slot, value)'], reflex),
    ('death ends the script and the agent comes back', ['tool:minecraft_run.background', 'bot.event:death', 'bot.event:health'], death),
]
