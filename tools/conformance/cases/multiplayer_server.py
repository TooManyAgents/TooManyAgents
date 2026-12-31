"""Players on a dedicated server: the development server in run/servers/<target>, which has no agents or BB of its own and serves
every player as a guest over the mod's link. The guest client (CONFORMANCE_GUEST, as in multiplayer.py) joins it and
its agent does what multiplayer.py's does through a LAN host; then the runner's client joins too, and the two players'
agents, both guests, see and hear each other. Oracles are the server's own commands, over RCON.

  CONFORMANCE_GUEST=conf2 tools/conformance/run --client conf1 multiplayer_server

The server starts if it isn't running, building this checkout for the runner client's target, and stops again at the
end if it was started here. Each player's agent there (Visitor for the guest, Neighbor for the runner's client) is
spawned with one short model turn the first time and kept in that player's records for the server's world. The
runner's client is back in its own world after every case, as the runner needs it."""

import atexit
import os
from pathlib import Path
import subprocess
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent))
from multiplayer import HELPERS, SLICE, SLICE_SETUP, Client, until, value  # noqa: E402
from conformance import AGENT, TOOLS  # noqa: E402
import dev_server  # noqa: E402
from launcher import client as dev_client  # noqa: E402

# The runner's agent waits in its own world; the arena is the server's, at the same place.
AREA = {'origin': [400, -60, 3000], 'mode': 'creative_commands', 'setup': []}
ORIGIN = tuple(AREA['origin'])
PORT = dev_server.PORT
# Where each player's agent stands, from the origin.
PLACES = {'Visitor': (4, 0, 0), 'Neighbor': (0, 0, 0)}
VISITOR = {'name': 'Visitor', 'title': 'Conformance visitor'}
NEIGHBOR = {'name': 'Neighbor', 'title': 'Conformance neighbor'}


def at(dx, dy, dz):
    return f'{ORIGIN[0] + dx} {ORIGIN[1] + dy} {ORIGIN[2] + dz}'


def server(command):
    """A command on the server, run at the arena's origin: its reply."""
    return dev_server.rcon(f'execute positioned {at(0, 0, 0)} run {command}').strip()


def check(command, expect=True):
    """The server's answer to an execute if/unless test: True or False expects it to pass or fail, a number is its count."""
    reply = server(command)
    # An execute whose as or at selects nothing says nothing. 1.21.1 says "Test passed, count: 3", 26.3 "Test passed. Count: 3".
    assert reply, f'{command!r} selected nothing'
    got = reply.startswith('Test passed') if isinstance(expect, bool) else int(reply.rsplit(' ', 1)[-1]) if 'count' in reply.lower() else 0
    assert got == expect, f'{command!r}: {reply!r}, expected {expect!r}'
    return got


class Visit:
    """The server, the guest on it, and the runner's client when it visits."""

    def __init__(self, t):
        guest = os.environ.get('CONFORMANCE_GUEST')
        assert guest, 'Set CONFORMANCE_GUEST to a second test client on the same target, e.g. CONFORMANCE_GUEST=conf2'
        self.target = t.area.game.client.target
        assert dev_client(guest).target == self.target, f'{guest} plays another Minecraft version than {t.area.game.client.id}'
        self.guest, self.runner = Client(guest), Client(t.area.game.client.id)
        self.started = False
        self.refused = None
        self.visitor = None

    def on_server(self, client):
        state = client.state()
        return state.get('guest') and state.get('address') == f'127.0.0.1:{PORT}'

    def start(self):
        """Builds this checkout and starts the server, unless it runs; tried once a run."""
        assert not self.refused, self.refused
        if dev_server.running():
            return
        for _ in range(3):
            started = subprocess.run([sys.executable, str(TOOLS / 'dev'), 'server', 'start', '--target', self.target], capture_output=True, encoding='utf-8', errors='replace')
            # Others' edits landing mid-build make the build start over.
            if 'Sources changed during the build' not in started.stderr:
                break
        if started.returncode:
            self.refused = 'tools/dev server start failed:\n' + '\n'.join((started.stdout + started.stderr).splitlines()[-12:])
            raise AssertionError(self.refused)
        self.started = True

    def join(self, client, fields):
        """The client on the server, with its agent there, spawned the first time."""
        if not self.on_server(client):
            client.leave()
            client.ui('dev_join', port=PORT)
            until(lambda: self.on_server(client) and client.state().get('session'), 60, f'{client.id} joining the server')
        agent = client.spawn(fields)
        agent.ready()
        until(lambda: server(f'execute if entity {agent.body}').startswith('Test passed'), 30, f'{agent.name} coming into the world')
        server(f'tp {agent.body} {at(*PLACES[agent.name])} -90 0')
        server(f'tp {client.id} {at(*PLACES[agent.name])}')
        return agent


visit = None


def who(name):
    """A player's role, so facts don't depend on which clients play them."""
    return {visit.guest.id: 'guest', visit.runner.id: 'runner'}.get(name, name)


def the_visit(t, joined=True):
    """The server running and the guest on it, unless asked not to be, so any case can run alone. When the run ends,
    however it ends, the guest goes home and a server started here stops."""
    global visit
    if visit is None:
        visit = Visit(t)
        atexit.register(lambda: (visit.guest.home() if visit.on_server(visit.guest) else None,
                                 dev_server.stop() if visit.started else None))
    if joined and not (visit.visitor and visit.on_server(visit.guest)):
        visit.start()
        visit.visitor = visit.join(visit.guest, VISITOR)
    return visit


def joins(t):
    """The guest joins the dedicated server, and its agent comes into the server's world."""
    v = the_visit(t, joined=False)
    v.start()
    x, _, z = ORIGIN
    # A server whose world predates spawn-monsters=false fills its flat world with slimes, which set off the agent's reflex.
    server('difficulty peaceful')
    server(f'forceload add {x - 48} {z - 48} {x + 48} {z + 48}')
    server('fill ~-8 ~ ~-8 ~12 ~4 ~8 minecraft:air')
    server('fill ~-8 ~-1 ~-8 ~12 ~-1 ~8 minecraft:grass_block')
    v.visitor = v.join(v.guest, VISITOR)
    state = v.guest.state()
    check(f'execute as {v.visitor.body} if entity @s[type=minecraft:zombie,name=Visitor]')
    # A dedicated server has no host player.
    return {'guest': state.get('guest'), 'host': state.get('host') or None}


def physical(t):
    """The guest's agent walks, digs, collects, places, opens a chest and reads blocks and creatures on the server,
    all through the link; the server's world shows each."""
    v = the_visit(t)
    for command in SLICE_SETUP:
        server(command)
    server(f'tp {v.visitor.body} {at(*PLACES["Visitor"])} -90 0')
    got = v.visitor.run(HELPERS + SLICE, {'origin': list(ORIGIN)}, deadline=90)
    hands = f'{v.visitor.body} NeoForgeData.too_many_agents_hands.inventory'
    checked = [check(f'execute as {v.visitor.body} at @s if block ~ ~-1 ~ minecraft:gold_block'),
               check('execute if block ~9 ~ ~1 minecraft:air'),
               check('execute if block ~8 ~ ~2 minecraft:dirt'),
               check('execute if items block ~10 ~ ~ container.* minecraft:apple', 3),
               check('execute if items block ~4 ~ ~-3 container.* minecraft:apple', 2 + got.pop('leftApples')),
               check(f'execute if data entity {hands}[0]', False),
               check(f'execute if block ~8 ~ ~-2 minecraft:{got["stairs"][0]}[facing={got["stairs"][1]["facing"]},half={got["stairs"][1]["half"]}]'),
               check(f'execute as {got["sheep"]["uuid"]} if entity @s[type=minecraft:sheep,tag=conf]')]
    got['sheep'] = got['sheep']['at']
    got['stairs'] = [got['stairs'][0], {key: got['stairs'][1][key] for key in ('facing', 'half')}]
    return got | {'checked': len(checked)}


ARRIVE = """const seen = [];
bot.on('playerJoined', player => seen.push(['joined', player.username]));
bot.on('playerLeft', player => seen.push(['left', player.username]));
for (let tick = 0; tick < 1200 && !seen.some(([kind, name]) => kind === args.until && name === args.player); tick += 5) await bot.waitForTicks(5);
return seen;"""
VIEW = """await bot.waitForTicks(2);
const [row] = (await bot.agents()).filter(row => row.name === args.name);
if (!row) return null;
const refused = await bot.chat('conformance mention', { to: row }).then(() => 'sent', error => [error.code, error.message.includes(args.name + "'s player")]);
return { id: row.id, name: row.name, owner: row.owner, threadId: row.threadId ?? null, at: rel(row.position),
  entity: row.entity && { uuid: row.entity.uuid, agent: row.entity.agent }, refused };"""
HEAR = """const heard = [];
bot.on('chat', (username, message) => { if (message.startsWith('conformance')) heard.push(['chat', username, message]); });
bot.on('whisper', (username, message) => heard.push(['whisper', username, message]));
const say = () => { for (const [to, text] of args.say) to ? bot.whisper(to, text) : bot.chat(text); };
const done = () => args.expect.every(([kind, username]) => heard.some(row => row[0] === kind && row[1] === username));
if (args.first) say();
for (let tick = 0; tick < 400 && !done(); tick += 5) await bot.waitForTicks(5);
if (!args.first) say();
await bot.waitForTicks(10);
return heard.sort();"""


def two_guests(t):
    """The runner's client joins too. Its agent and the guest's, both guests of the server, see each other, hear each
    other's chat and whispers, and can't mention each other while their players take only chat. The guest's agent
    sees the other player come and go."""
    v = the_visit(t)
    runner = v.runner
    server(f'tp {v.visitor.body} {at(*PLACES["Visitor"])} -90 0')
    facts = {}
    try:
        arriving = v.visitor.meanwhile(ARRIVE, {'until': 'joined', 'player': runner.id}, deadline=120)
        time.sleep(1)
        neighbor = v.join(runner, NEIGHBOR)
        facts['arrived'] = [[kind, who(name)] for kind, name in value(arriving())]
        for agent, other, owner in ((v.visitor, neighbor, runner.id), (neighbor, v.visitor, v.guest.id)):
            row = agent.run(HELPERS + VIEW, {'name': other.name, 'origin': list(ORIGIN)})
            # The other player's own client and the server's world are the oracles.
            assert row and row['id'] == other.id and row['owner'] == owner and row['threadId'] is None, row
            said = row['entity'] and row['entity']['agent']
            assert said and (said['id'], said['name'], said['owner']) == (other.id, other.name, owner), row
            check(f'execute as {row["entity"]["uuid"]} if entity @s[type=minecraft:zombie,name={other.name}]')
            check(f'execute positioned {at(*row["at"])} as {other.body} if entity @s[dx=0,dy=0,dz=0]')
            facts[f'{agent.name} sees'] = {'name': row['name'], 'owner': who(row['owner']), 'at': row['at'], 'refused': row['refused']}
        neighbor_hears = neighbor.meanwhile(HEAR, {'expect': [['chat', 'Visitor'], ['whisper', 'Visitor']], 'first': False,
                                                   'say': [[None, 'conformance from the neighbor'], [v.guest.id, 'conformance to the guest player']]})
        time.sleep(1.5)
        visitor_hears = v.visitor.meanwhile(HEAR, {'expect': [['chat', 'Neighbor']], 'first': True,
                                                   'say': [[None, 'conformance from the visitor'], ['Neighbor', 'conformance whisper']]})
        facts['Neighbor heard'], facts['Visitor heard'] = value(neighbor_hears()), value(visitor_hears())
        assert ['whisper', 'Visitor', 'conformance whisper'] in facts['Neighbor heard'], facts
        facts['guest shown'] = [any(line.endswith('Neighbor> conformance from the neighbor') for line in v.guest.chat()),
                                any('Neighbor whispers to you: conformance to the guest player' in line for line in v.guest.chat())]
        leaving = v.visitor.meanwhile(ARRIVE, {'until': 'left', 'player': runner.id}, deadline=120)
        time.sleep(1)
        runner.leave()
        facts['left'] = [[kind, who(name)] for kind, name in value(leaving())]
        # Its agent left the world with it.
        check(f'execute if entity {neighbor.body}', False)
    finally:
        runner.home()
        t.area.game.session = runner.state()['session']
        # The runner's own agent is back once its records and BB are.
        until(lambda: runner.agent(AGENT) and runner.agent(AGENT).record().get('status') == 'idle', 60,
              'the runner\'s agent coming back')
    t.touched.update(['bot.event:playerJoined', 'bot.event:playerLeft', 'bot.agents', 'AgentInfo.id', 'AgentInfo.name', 'AgentInfo.owner',
                      'AgentInfo.position', 'AgentInfo.entity', 'Entity.agent', 'Entity.agent.id', 'Entity.agent.name', 'Entity.agent.owner',
                      'bot.chat(text, options)', 'bot.whisper', 'bot.event:whisper', 'bot.event:chat'])
    return facts


def goes_home(t):
    """The guest goes back to its own world, and a server started here stops."""
    v = the_visit(t)
    server('kill @e[tag=conf,distance=..30]')
    x, _, z = ORIGIN
    server(f'forceload remove {x - 48} {z - 48} {x + 48} {z + 48}')
    v.guest.home()
    check(f'execute if entity {v.visitor.body}', False)
    # The runner kept the arena it gave this area in the runner's own world loaded.
    t.command(f'forceload remove {x - 48} {z - 48} {x + 48} {z + 48}')
    if v.started:
        dev_server.stop()
        v.started = False
    return {'guest': bool(v.guest.state().get('guest'))}


CASES = [
    ('a guest joins the dedicated server', [], joins),
    ('the guest\'s agent moves, digs, places, opens a chest and reads the world through the server', [], physical),
    ('two guests\' agents see and hear each other, and see players come and go', [
        'bot.event:playerJoined', 'bot.event:playerLeft', 'bot.agents', 'AgentInfo.id', 'AgentInfo.name', 'AgentInfo.owner',
        'AgentInfo.position', 'AgentInfo.entity', 'Entity.agent', 'Entity.agent.id', 'Entity.agent.name', 'Entity.agent.owner',
        'bot.chat(text, options)', 'bot.whisper', 'bot.event:whisper', 'bot.event:chat'], two_guests),
    ('the guest goes back to its own world and the server stops', [], goes_home),
]
