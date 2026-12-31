"""The physical tools and their options, called as the agent's own tool calls. Each case gets t:
t.call(tool, arguments) -> (body, isError), t.command(text) at the origin, t.oracle(command, expect)."""

import http.server
from pathlib import Path
import struct
import threading
import time

AREA = {'origin': [400, -60, 1000], 'mode': 'creative_commands', 'setup': []}

FOREVER = 'while (true) await bot.waitForTicks(5)'


def background_look_cancel(t):
    started, _ = t.call('minecraft_run', {'code': FOREVER, 'background': True})
    # Straight away, while the script may still be starting.
    looked, _ = t.call('minecraft_run', {'look': 'return bot.username'})
    cancelled, failed = t.call('minecraft_run', {'cancel': True})
    after, _ = t.call('minecraft_run', {})
    assert started['running'] and looked['running'] and 'Cancelled by you' in cancelled['error'], (started, looked, cancelled)
    return {'background': 'in the background' in started['note'], 'look': looked['look'], 'cancelled': cancelled['error'], 'cancelFailed': failed,
            'release': cancelled.get('controlRelease'), 'after': after}


def replace(t):
    t.call('minecraft_run', {'code': FOREVER, 'background': True})
    refused, refused_failed = t.call('minecraft_run', {'code': 'return 1'})
    replaced, _ = t.call('minecraft_run', {'code': 'return 2', 'replace': True})
    assert refused_failed and replaced['result']['value'] == 2, (refused, replaced)
    return {'refused': 'still running' in refused, 'result': replaced['result']['value'], 'previous': replaced['previous']['error'],
            'release': replaced['previous'].get('controlRelease')}


def deadline(t):
    body, failed = t.call('minecraft_run', {'code': 'await bot.waitForTicks(200); return 1', 'deadline': 1})
    assert failed and 'result' not in body, body
    return {'error': body['error'], 'release': body.get('controlRelease')}


def file_and_args(t):
    t.call('minecraft_run', {'code': "await fs.writeFile('conformance/echo.js', 'return args.word + bot.username')"})
    body, _ = t.call('minecraft_run', {'file': 'conformance/echo.js', 'args': {'word': 'echo '}})
    assert body['result']['value'] == 'echo ' + 'Conformance', body
    return {'script': body['script'], 'result': body['result']['value']}


def idle_code_and_file(t):
    t.call('minecraft_idle', {'code': FOREVER})
    by_code = wait_idle(t)
    t.call('minecraft_run', {'code': f"await fs.writeFile('conformance/idle.js', {FOREVER!r})"})
    t.call('minecraft_idle', {'file': 'conformance/idle.js'})
    by_file = wait_idle(t)
    off, _ = t.call('minecraft_idle', {})
    stopped = not t.agent()['idleRunning']
    assert by_code and by_file and stopped, (by_code, by_file, stopped)
    return {'code': by_code.startswith('idle-'), 'file': by_file, 'off': off, 'stopped': stopped}


def wait_idle(t):
    """The idle script's file, once the game says it holds the body: the plugin checks every 2 s, and the game keeps
    a body a turn's script used for that turn until it sees the turn end, which through tools/game takes most of a minute."""
    # The idle script set before this one may hold the body a moment longer: wait for it to let go first.
    for _ in range(40):
        if not t.agent()['idleRunning']:
            break
        time.sleep(0.25)
    for _ in range(90):
        if t.agent()['idleRunning']:
            # The one running may still be the one before, ending as this looks: then look again.
            looked, _ = t.call('minecraft_run', {'look': 'return 1'})
            if isinstance(looked, dict) and 'idle' in looked:
                return looked['idle']
        time.sleep(1)
    return None


# A datapack's sponge loot: a sponge inside an alternatives that holds one time in four, and a pool whose only
# entry weighs nothing. The flattened table counts the alternatives' chance and gives the weightless entry none.
# 1.21.1 lists an entry's conditions, each named by condition; 26.3 gives it one, named by type.
LOOT_PACK = """
const chance = bot.version === '1.21.1' ? { conditions: [{ condition: 'minecraft:random_chance', chance: 0.25 }] }
  : { condition: { type: 'minecraft:random_chance', chance: 0.25 } };
const table = { pools: [
  { rolls: 1, entries: [{ type: 'minecraft:alternatives', ...chance,
    children: [{ type: 'minecraft:item', name: 'minecraft:sponge' }] }] },
  { rolls: 1, entries: [{ type: 'minecraft:item', name: 'minecraft:stick', weight: 0 }] }] };
await fs.writeFile('conformance/packs/loot/data/minecraft/loot_table/blocks/sponge.json', JSON.stringify(table));
return (await bot.pack.apply('conformance/packs/loot', 'conformance-loot')).applied
"""


def finished(t, code):
    """A script's reply once it has finished: a call returns while one is still running, such as a /reload."""
    body, failed = t.call('minecraft_run', {'code': code})
    while isinstance(body, dict) and body.get('running') and 'result' not in body and 'error' not in body:
        body, failed = t.call('minecraft_run', {})
    return body, failed


def datapack_loot(t):
    applied, _ = finished(t, LOOT_PACK)
    try:
        # A script after the pack sees the game's new tables.
        body, failed = finished(t, 'return bot.registry.blockLoot.sponge.drops')
    finally:
        finished(t, "await bot.pack.disable('conformance-loot')")
    assert applied['result']['value'] and not failed, (applied, body)
    drops = body['result']['value']
    assert [(d['item'], d['dropChance']) for d in drops] == [('sponge', 0.25), ('stick', 0)], drops
    t.exercised('Registry.blockLoot')
    return {'drops': drops}


def screen_list(t):
    body, failed = t.call('screen_list', {'limit': 5})
    assert not failed, body
    return {'screens': body['screens'], 'truncated': body['truncated']}


# Screens are placed by a player with the screen item, so the player places one: two use presses aimed at a wall three
# blocks south of a spot three blocks east of the origin, the second at the far corner, make a 3x2 screen.
SCREEN = 'too_many_agents:screen'


def ui(t, action, **fields):
    return t.area.game.http.request('/v1/ui', {'action': action, **fields})


def place_screen(t):
    x, y, z = t.origin
    t.command(f'kill @e[type={SCREEN},distance=..16]')
    t.command('fill ~1 ~ ~1 ~6 ~3 ~2 minecraft:air')
    t.command('fill ~1 ~ ~3 ~6 ~3 ~3 minecraft:stone')
    t.command('tp @s ~3.5 ~ ~0.5 0 0')
    # Taking the item away gives up any placement left from before.
    t.command('item replace entity @s weapon.mainhand with minecraft:air')
    time.sleep(0.2)
    t.command(f'item replace entity @s weapon.mainhand with {SCREEN}')
    ui(t, 'dev_aim', x=x + 3.5, y=y + 0.5, z=z + 3)
    ui(t, 'dev_press', button=1)
    time.sleep(0.5)
    ui(t, 'dev_aim', x=x + 5.5, y=y + 1.5, z=z + 3)
    time.sleep(0.3)
    ui(t, 'dev_press', button=1)
    for _ in range(20):
        time.sleep(0.25)
        placed = [s for s in index(t) if s['size'] == '3x2']
        if placed:
            return placed[0]
    raise AssertionError('the player could not place a screen')


def index(t):
    """The game's own index of the world's screens, from the client's screen diagnostics."""
    x, y, z = t.origin
    return ui(t, 'dev_aim', x=x + 4.5, y=y + 1, z=z + 3)['index']['screens']


def remove_screen(t):
    t.command(f'kill @e[type={SCREEN},distance=..16]')
    t.command('item replace entity @s weapon.mainhand with minecraft:air')


class Site:
    """A page served from this computer, for a screen's url kind."""
    PAGE = b'<!doctype html><title>Conformance site</title><h1 id=h>Hello screen</h1>'

    def __enter__(self):
        page = self.PAGE

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.send_header('Content-Type', 'text/html')
                self.end_headers()
                self.wfile.write(page)

            def log_message(self, *args):
                pass
        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.url = f'http://127.0.0.1:{self.server.server_port}/index.html'
        return self

    def __exit__(self, *exc):
        self.server.shutdown()


def png_size(path):
    data = Path(path).read_bytes()[:24]
    assert data[:8] == b'\x89PNG\r\n\x1a\n', path
    return list(struct.unpack('>II', data[16:24]))


def screen_page_tools(t):
    placed = place_screen(t)
    try:
        listed, _ = t.call('screen_list', {})
        row = next(s for s in listed['screens'] if s['id'] == placed['id'])
        with Site() as site:
            opened, _ = t.call('screen_open', {'screen': placed['id'], 'kind': 'url', 'target': site.url, 'name': 'conformance'})
            # The game's own index of screens has the new name and address.
            indexed = next(s for s in index(t) if s['id'] == placed['id'])
            evaluated, _ = t.call('screen_cdp', {'screen': 'conformance', 'method': 'Runtime.evaluate',
                                                 'params': {'expression': 'document.getElementById("h").textContent', 'returnByValue': True}})
            refused, refused_failed = t.call('screen_cdp', {'screen': 'conformance', 'method': 'Browser.close'})
            # A stroke as the player's drawing makes one: through the page's drawing layer, which the game draws with.
            drawn, _ = t.call('screen_cdp', {'screen': 'conformance', 'method': 'Runtime.evaluate', 'params': {'returnByValue': True,
                              'expression': 'const d = window.__screenDraw; d.press(20, 20, "#ff3b30"); d.move(120, 80); d.release(); "drawn"'}})
            time.sleep(0.5)
            seen, _ = t.call('screen_list', {'limit': 50})
            shot, _ = t.call('screen_screenshot', {'screen': placed['id']})
            erased, _ = t.call('screen_erase', {'screen': 'conformance'})
            again, _ = t.call('screen_erase', {'screen': 'conformance'})
            closed, _ = t.call('screen_close', {'screen': 'conformance'})
            after, _ = t.call('screen_list', {})
            gone, gone_failed = t.call('screen_cdp', {'screen': 'conformance', 'method': 'Runtime.evaluate', 'params': {'expression': '1'}})
        # The screen is in the world as an entity until the case takes it away.
        present = t.command(f'execute if entity @e[type={SCREEN},distance=..8]')['success']
        t.oracle(f'execute if entity @e[type={SCREEN},distance=..8]', False)
        drawing = next(s for s in seen['screens'] if s['id'] == placed['id']).get('drawing')
        return {
            'present': present, 'listed': {k: row[k] for k in ('viewport', 'station', 'yours', 'openedByYou', 'awake', 'url')},
            'opened': [opened['screen'] == placed['id'], opened['url'] == site.url, opened['title']],
            'index': [indexed['name'], indexed['url'] == site.url], 'evaluated': evaluated['result']['result']['value'],
            'refused': [refused_failed, refused['error']['code']], 'drawn': [drawn['result']['result']['value'], 'drawing' in drawn],
            'drawing': [drawing['rect'], drawing['inView']] if drawing else None,
            # The plugin saved the frame as a PNG of the screen's viewport.
            'shot': [shot['title'], 'drawing' in shot, png_size(shot['path']) == row['viewport']],
            'erased': [erased['erased'], again['erased']], 'closed': closed['screen'] == placed['id'],
            'after': {k: next(s for s in after['screens'] if s['id'] == placed['id'])[k] for k in ('name', 'url', 'awake', 'openedByYou')},
            'gone': [gone_failed, gone['error']['code']],
        }
    finally:
        remove_screen(t)


def screen_views(t):
    placed = place_screen(t)
    try:
        t.call('minecraft_run', {'code': "await fs.writeFile('conformance/screen/page.html', '<!doctype html><title>Conformance page</title><h1>Page</h1>')"})
        page, _ = t.call('screen_open', {'screen': placed['id'], 'kind': 'page', 'target': 'conformance/screen/page.html'})
        view_only, _ = t.call('screen_cdp', {'screen': placed['id'], 'method': 'Runtime.evaluate', 'params': {'expression': '1'}})
        file, _ = t.call('screen_open', {'screen': placed['id'], 'kind': 'file', 'target': 'conformance/screen/page.html'})
        changes, _ = t.call('screen_open', {'screen': placed['id'], 'kind': 'changes', 'target': '.', 'base': 'uncommitted'})
        terminal, terminal_failed = t.call('screen_open', {'screen': placed['id'], 'kind': 'terminal', 'target': 'no-such-terminal'})
        nowhere, nowhere_failed = t.call('screen_open', {'screen': 'no-such-screen', 'kind': 'url', 'target': 'https://example.com/'})
        t.call('screen_close', {'screen': placed['id']})
        return {
            'page': [page['url'].startswith('tma://page/') and page['url'].endswith('/conformance/screen/page.html'), page['title']],
            'viewOnly': view_only['error']['code'],
            'file': [file['url'].startswith('tma://files/') and 'open=conformance%2Fscreen%2Fpage.html' in file['url'], file['title']],
            'changes': ['mode=changes' in changes['url'] and 'base=uncommitted' in changes['url'], changes['title']],
            'terminal': [terminal_failed, terminal['error']['code']], 'nowhere': [nowhere_failed, nowhere['error']['code']],
        }
    finally:
        remove_screen(t)


# The idle case comes first, before the other cases' scripts hold the body for the turn.
CASES = [
    ('idle code and file', ['tool:minecraft_idle', 'tool:minecraft_idle.code', 'tool:minecraft_idle.file'], idle_code_and_file),
    ('background, look and cancel', ['tool:minecraft_run', 'tool:minecraft_run.code', 'tool:minecraft_run.background',
                                     'tool:minecraft_run.look', 'tool:minecraft_run.cancel'], background_look_cancel),
    ('replace', ['tool:minecraft_run.replace'], replace),
    ('deadline', ['tool:minecraft_run.deadline'], deadline),
    ('file and args', ['tool:minecraft_run.file', 'tool:minecraft_run.args'], file_and_args),
    ('a datapack loot table flattens with its nested conditions', ['tool:minecraft_run.code'], datapack_loot),
    ('screen_list with no screens', ['tool:screen_list', 'tool:screen_list.limit'], screen_list),
    ('a placed screen shows a page, runs CDP, takes a screenshot, erases a drawing and closes',
     ['tool:screen_list', 'tool:screen_open', 'tool:screen_open.screen', 'tool:screen_open.kind', 'tool:screen_open.target',
      'tool:screen_open.name', 'tool:screen_cdp', 'tool:screen_cdp.screen', 'tool:screen_cdp.method', 'tool:screen_cdp.params',
      'tool:screen_screenshot', 'tool:screen_screenshot.screen', 'tool:screen_erase', 'tool:screen_erase.screen', 'tool:screen_close',
      'tool:screen_close.screen'], screen_page_tools),
    ('a screen shows pages, files and changes', ['tool:screen_open', 'tool:screen_open.kind', 'tool:screen_open.target',
                                                  'tool:screen_open.base', 'tool:screen_cdp'], screen_views),
]
