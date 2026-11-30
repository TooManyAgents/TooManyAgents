"""Titles, the action bar and the tab list as the agent sees them. No command reaches the agent with these (it isn't
in the player list), so the development world's presentation fixture sends them straight to its connection, as a
server would to a player: a title, a subtitle, title times, an action bar line, a clear, and a tab list header and
footer. A listening script started first reports what it saw.

A tool case's claims are only tool ids, so this case also names the events its script heard (see survival_death.py)."""

import time

AREA = {'origin': [1200, -60, 2000], 'mode': 'gamemaster', 'setup': ['ride {agent} dismount', 'fill ~-4 ~ ~-4 ~4 ~3 ~4 minecraft:air']}

LISTEN = """const seen = [];
bot.on('title', (text, type) => seen.push(['title', type, text]));
bot.on('title_times', (fadeIn, stay, fadeOut) => seen.push(['times', fadeIn, stay, fadeOut]));
bot.on('title_clear', () => seen.push(['clear']));
bot.on('message', (message, position) => { if (position === 'game_info') seen.push(['actionBar', message.toString()]); });
// The fixture waits for this look to be the script's latest action.
await bot.look(0, 0);
for (let tick = 0; tick < 200 && !seen.some(([kind]) => kind === 'clear'); tick += 5) await bot.waitForTicks(5);
await bot.waitForTicks(2);
return { seen, header: bot.tablist.header.toString(), footer: bot.tablist.footer.toString() };"""


def presentation(t):
    started, _ = t.call('minecraft_run', {'code': LISTEN, 'background': True})
    assert started.get('running'), started
    for _ in range(40):
        action = t.agent().get('action') or {}
        if action.get('type') == 'look' and action.get('status') == 'completed':
            break
        time.sleep(0.25)
    sent = t.area.game.http.request('/v1/dev', {'action': 'presentation', 'bodyUuid': t.area.agent_uuid(), 'readyAction': action['id']})
    body, failed = t.call('minecraft_run', {})
    assert not failed, body
    value = body['result']['value']
    t.touched.update(f'bot.event:{name}' for name, kind in [('title', 'title'), ('title_times', 'times'), ('title_clear', 'clear')]
                     if any(row[0] == kind for row in value['seen']))
    t.oracle('execute if entity {agent}')
    return {'sent': sent.get('nativePackets'), 'seen': value['seen'], 'header': value['header'], 'footer': value['footer']}


CASES = [
    ('titles, the action bar and the tab list arrive', ['tool:minecraft_run.background', 'bot.event:title', 'bot.event:title_times',
                                                         'bot.event:title_clear'], presentation),
]
