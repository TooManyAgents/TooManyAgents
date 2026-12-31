"""Two players in one world. The host's client opens its world to LAN and a guest client joins it; the guest's own
agents, from the guest's client and BB, act in the host's world through the host, over the mod's link. Oracles are the
host's game: its commands, and what each player's chat shows.

The guest is a second test client on the same target, named by CONFORMANCE_GUEST:

  CONFORMANCE_GUEST=conf2 tools/conformance/run --client conf1 multiplayer

The guest's agents in the host's world are Visitor and its child Helper, in Survival. Each is spawned with one short model
turn the first time and kept in the guest's records for that world after; their bodies leave the world with the guest
and come back with it. The host's agent is the runner's own.

Mentions between two agents are paced, and an agent's mention lets the next one back through as an answer. So the host's
agent mentions only Helper, which takes it: one short model turn of Helper's each run. Only Visitor mentions the host's
agent, which the host's player refuses.

A tool case's claims are only tool ids, so these cases also name the API ids their scripts exercise, once the scripts'
results show they ran (see survival_death.py)."""

import atexit
import os
import threading
import time
import urllib.error
from urllib.parse import quote

from conformance import ScriptFailed, parse
from game_client import GameClient
from launcher import client as dev_client

AREA = {'origin': [200, -60, 3000], 'mode': 'creative_commands',
        'setup': ['ride {agent} dismount', 'kill @e[tag=conf,distance=..30]', 'kill @e[type=minecraft:item,distance=..30]',
                  'fill ~-8 ~ ~-8 ~12 ~4 ~8 minecraft:air', 'fill ~-8 ~-1 ~-8 ~12 ~-1 ~8 minecraft:grass_block']}
PORT = 25599
WORLD = 'too-many-agents-development'
# The guest's agents, as the guest's client spawns them the first time. Their tasks are their BB titles.
VISITOR = {'name': 'Visitor', 'title': 'Conformance visitor'}
HELPER = {'name': 'Helper', 'title': 'Conformance helper', 'parentNotifications': 'off'}
SPAWN = {'mob': 'minecraft:zombie', 'mode': 'survival', 'providerId': 'claude-code', 'model': 'claude-sonnet-5-5',
         'reasoningLevel': 'medium', 'initialTask': 'Reply with the single word ok. Do not use any tools.'}
# Where everyone stands, from the origin: the host's agent at it, the guest's two agents east of it, the players behind.
PLACES = {'Visitor': (4, 0, 0), 'Helper': (4, 0, 4)}
SIDE = {'host': (0, 0, -6), 'guest': (4, 0, -6)}


# Clients and their agents

def until(ready, seconds, what):
    deadline = time.monotonic() + seconds
    while True:
        value = ready()
        if value:
            return value
        if time.monotonic() > deadline:
            raise AssertionError(f'{what} did not happen within {seconds} s')
        time.sleep(0.5)


class Client:
    """A test client by id: its player's inputs and view, and its agents in the world it is in."""

    def __init__(self, client_id):
        self.id = client_id
        self.http = GameClient(dev_client(client_id).game_dir, timeout=330)

    def request(self, path, data=None):
        """The client's answer; a refusal fails the case with what the client said, rather than ending the run."""
        try:
            return self.http.request(path, data)
        except urllib.error.HTTPError as refused:
            raise AssertionError(f'{self.id} {path}: {refused.code} {refused.read().decode(errors="replace")[:300]}') from None

    def ui(self, action, **fields):
        return self.request('/v1/ui', {'action': action, **fields})

    def state(self):
        return self.request('/v1/state')

    def chat(self):
        """The lines its player's chat shows, as plain text."""
        return self.state().get('recentChat', [])

    def agent(self, name):
        for row in self.request('/v1/agents'):
            if row.get('name') == name and row.get('conversation') == 'active' and row.get('threadId'):
                return Agent(self, row)
        return None

    def spawn(self, fields):
        """The agent named in fields, spawned with one short model turn if this player has none by that name here."""
        # Just after joining, the player's records for this world may not have loaded yet.
        try:
            return until(lambda: self.agent(fields['name']), 20, f'{fields["name"]} showing')
        except AssertionError:
            pass
        print(f'        spawning {fields["name"]} for {self.id} (one short model turn)', flush=True)
        created = self.request('/v1/agents/spawn', {**SPAWN, **fields})
        until(lambda: (row := self.request(f'/v1/agents/{quote(created["id"], safe="")}')).get('threadId')
              and row.get('status') == 'idle', 180, f'{fields["name"]}\'s first turn')
        return self.agent(fields['name'])

    def leave(self):
        """Back to the title screen, from a world of its own or one it joined."""
        state = self.state()
        if state.get('state') == 'world':
            self.ui('dev_disconnect' if state.get('guest') else 'dev_leave')
        until(lambda: self.state().get('state') != 'world', 60, f'{self.id} leaving its world')

    def join(self, port, host):
        self.leave()
        self.ui('dev_join', port=port)
        until(lambda: (s := self.state()).get('guest') and s.get('host') == host and s.get('session'), 60, f'{self.id} joining {host}')

    def home(self):
        """Back in its own development world."""
        state = self.state()
        if state.get('state') == 'world' and not state.get('guest'):
            return
        self.leave()
        self.ui('dev_open_world', name=WORLD)
        until(lambda: (s := self.state()).get('state') == 'world' and not s.get('guest') and s.get('session'), 120, f'{self.id} opening its world')

    def access(self, label):
        """Sets what this player's agents take from other players (None, Chat only or Mentions) in its mod settings."""
        self.ui('mod_settings')
        widgets = lambda: self.ui('widgets')['widgets']
        find = lambda match: next((w for w in widgets() if match(w['label'])), None)

        def click(widget):
            self.ui('click', x=widget['x'] + widget['width'] // 2, y=widget['y'] + widget['height'] // 2)

        try:
            click(next(w for w in widgets() if w['type'] == 'EditBox'))
            self.ui('text', text='Other players')
            choice = until(lambda: find(lambda text: text.endswith('▾')), 5, 'the access setting showing')
            if not choice['label'].startswith(label + ' '):
                # The list may still be settling after the search; click until it opens.
                def opened():
                    found = find(lambda text: text == label)
                    if not found:
                        click(find(lambda text: text.endswith('▾')))
                    return found
                click(until(opened, 10, f'the {label} option showing'))
                until(lambda: find(lambda text: text.startswith(label + ' ')), 5, f'access set to {label}')
        finally:
            self.ui('close')
            until(lambda: self.state().get('screen') == 'game', 5, 'the settings closing')


class Agent:
    """One agent of a client: its tool calls go through that client's own plugin and BB, as its model's would."""

    def __init__(self, client, row):
        self.client, self.id, self.name, self.thread = client, row['id'], row['name'], row['threadId']
        self.body = row['body']['entityUuid']

    def record(self):
        return self.client.request(f'/v1/agents/{quote(self.id, safe="")}')

    def call(self, code, args=None, deadline=60):
        """The script's result body as the tool gives it."""
        result = self.client.request(f'/v1/agents/{quote(self.id, safe="")}/tool',
                                     {'tool': 'minecraft_run', 'arguments': {'code': code, 'args': args or {}, 'deadline': deadline}})
        text = '\n'.join(part.get('text', '') for part in result.get('content', [])) if isinstance(result, dict) else result
        return parse(text)

    def run(self, code, args=None, deadline=60):
        body = self.call(code, args, deadline)
        if not isinstance(body, dict) or 'result' not in body:
            raise ScriptFailed(body.get('error') if isinstance(body, dict) else body)
        return body['result']['value']

    def meanwhile(self, code, args=None, deadline=60):
        """Runs a script while the caller does something else; the returned function waits for its result body. A
        foreground call, so its result is the caller's and never wakes the agent."""
        out = {}

        def call():
            try:
                out['body'] = self.call(code, args, deadline)
            except AssertionError as refused:
                out['body'] = {'error': str(refused)}
        thread = threading.Thread(target=call, daemon=True)
        thread.start()

        def result():
            thread.join(deadline + 30)
            return out.get('body')
        return result

    def transcript(self):
        """Its BB thread's rows: role and text of each message."""
        return self.client.request(f'/v1/agents/{quote(self.id, safe="")}/transcript', {}).get('rows', [])

    def asked(self, text):
        """Its thread's latest message saying text, by its place in the thread, or -1."""
        return max((row.get('sourceSeqStart', -1) for row in self.transcript() if row.get('role') == 'user' and row.get('text') == text), default=-1)

    def answered(self, text, after):
        """Whether its thread got a message saying text after that place, answered it and is idle again."""
        rows = self.transcript()
        asked = [i for i, row in enumerate(rows) if row.get('role') == 'user' and row.get('text') == text and row.get('sourceSeqStart', -1) > after]
        return bool(asked) and any(row.get('role') == 'assistant' for row in rows[asked[-1]:]) and self.record().get('status') == 'idle'

    def connected(self):
        """Whether its client's plugin has the world again, as it needs a moment to after joining."""
        try:
            self.transcript()
            return True
        except AssertionError:
            return False

    def ready(self):
        """Waits until it can run scripts after its player joins: its client's plugin has the world, its record says
        it has Minecraft access, and it isn't in a turn of its own."""
        until(self.connected, 30, f'{self.client.id}\'s plugin reaching the world')
        until(lambda: self.record().get('minecraftAccess'), 30, f'{self.name} getting Minecraft access')
        # Back in a world, an agent is woken to check on a script its last leave cut off, then to keep playing. Its
        # own scripts would take the body from the cases' ones, so wait until it has been quiet for five seconds.
        quiet = [0]

        def settled():
            row = self.record()
            busy = row.get('status') != 'idle' or row.get('queuedWork') != 'none' or row.get('scriptRunning')
            quiet[0] = 0 if busy else quiet[0] + 1
            return quiet[0] >= 10
        until(settled, 180, f'{self.name} ending turns of its own')


def value(body):
    assert isinstance(body, dict) and 'result' in body, body
    return body['result']['value']


# The two players

class Party:
    """The host (the runner's client) and the guest, once."""

    def __init__(self, t):
        guest = os.environ.get('CONFORMANCE_GUEST')
        assert guest, 'Set CONFORMANCE_GUEST to a second test client on the same target, e.g. CONFORMANCE_GUEST=conf2'
        assert dev_client(guest).target == t.area.game.client.target, f'{guest} plays another Minecraft version than {t.area.game.client.id}'
        self.host = Client(t.area.game.client.id)
        self.guest = Client(guest)
        self.origin = t.origin
        self.conformance = Agent(self.host, t.area.game.http.request(f'/v1/agents/{quote(t.area.game.agent, safe="")}'))
        self.visitor = self.helper = None

    def at(self, dx, dy, dz):
        x, y, z = self.origin
        return f'{x + dx} {y + dy} {z + dz}'

    def who(self, name):
        """A player's role, so facts don't depend on which clients play them."""
        return {self.host.id: 'host', self.guest.id: 'guest'}.get(name, name)

    def joined(self):
        state = self.guest.state()
        return state.get('guest') and state.get('host') == self.host.id

    def agents(self):
        """The guest's agents in the host's world, spawned the first time. They stand still, so they stay where the
        cases put them."""
        self.visitor = self.guest.spawn(VISITOR)
        self.helper = self.guest.spawn({**HELPER, 'parentThreadId': self.visitor.thread})
        for agent in (self.visitor, self.helper):
            self.guest.request(f'/v1/agents/{quote(agent.id, safe="")}/settings', {'behavior': 'stand'})
        self.visitor.ready()


party = None


def the_party(t, joined=True):
    """The two players, with the guest joined unless asked not to be, so any case can run alone. The guest goes home
    when the run ends, however it ends."""
    global party
    if party is None:
        party = Party(t)
        atexit.register(lambda: party.guest.home() if party.joined() else None)
    if joined and not (party.joined() and party.visitor):
        party.host.ui('dev_open_lan', port=PORT)
        if not party.joined():
            party.guest.join(PORT, party.host.id)
        party.agents()
        until(lambda: body_in_world(t, party.visitor) and body_in_world(t, party.helper), 30, 'the guest\'s agents coming back')
        place(t, party)
    return party


def body_in_world(t, agent):
    return t.area.game.command(f'execute if entity {agent.body}').get('success')


def place(t, p):
    """The guest's agents and both players where the cases expect them."""
    for agent in (p.visitor, p.helper):
        t.command(f'tp {agent.body} {p.at(*PLACES[agent.name])} -90 0')
    t.command(f'tp {p.host.id} {p.at(*SIDE["host"])}')
    t.command(f'tp {p.guest.id} {p.at(*SIDE["guest"])}')


# Cases

JOINED = """const seen = [];
bot.on('playerJoined', player => seen.push({ username: player.username, uuid: player.uuid }));
for (let tick = 0; tick < 600 && !seen.some(p => p.username === args.guest); tick += 5) await bot.waitForTicks(5);
return seen;"""


def joins(t):
    """The guest joins the host's world over LAN, and the host's agent sees its player arrive."""
    p = the_party(t, joined=False)
    if p.joined():
        p.guest.leave()
    p.host.ui('dev_open_lan', port=PORT)
    listening = p.conformance.meanwhile(JOINED, {'guest': p.guest.id})
    time.sleep(1)
    p.guest.join(PORT, p.host.id)
    seen = value(listening())
    arrived = next(player for player in seen if player['username'] == p.guest.id)
    t.touched.add('bot.event:playerJoined')
    t.oracle(f'execute as {arrived["uuid"]} if entity @s[type=minecraft:player,name={p.guest.id}]')
    p.agents()
    # Bodies come back into the world with their player.
    until(lambda: body_in_world(t, p.visitor) and body_in_world(t, p.helper), 30, 'the guest\'s agents coming back')
    place(t, p)
    state = p.guest.state()
    return {'guest': state.get('guest'), 'host': state['host'] == p.host.id, 'joined': arrived['username'] == p.guest.id}


# Just after a teleport, a body may take a moment to come into view.
VIEW = """const named = async () => (await bot.agents()).filter(row => args.names.includes(row.name)).sort((a, b) => a.name < b.name ? -1 : 1);
let rows = await named();
for (let tick = 0; tick < 40 && !(rows.length === args.names.length && rows.every(row => row.entity)); tick += 2) { await bot.waitForTicks(2); rows = await named(); }
return rows.map(row => ({ id: row.id, name: row.name, owner: row.owner, status: row.status, dimension: row.dimension,
  position: row.position && [row.position.x, row.position.y, row.position.z], threadId: row.threadId ?? null, task: row.task ?? null,
  parent: row.parent ?? null, entity: row.entity && { uuid: row.entity.uuid, agent: row.entity.agent } }));"""


STATUS = {'working': 'working', 'wants_you': 'waiting'}


def seen_from(p, row, origin):
    """A row of another agent's, with its position relative to the origin."""
    return {'name': row['name'], 'owner': p.who(row['owner']), 'dimension': row['dimension']} | {
        'at': [int(row['position'][i] // 1) - origin[i] for i in range(3)], 'mine': row['threadId'] is not None}


def check_seen(t, p, row, agent, owner, activity):
    """A row against the agent's own client's record and the host's world."""
    assert row['id'] == agent.id and row['owner'] == owner, row
    # Its status is what its own player's client says it is doing, as it said just before or after.
    doing = {STATUS.get(activity, 'idle'), STATUS.get(agent.record().get('activity'), 'idle')}
    assert row['status'] in doing, (agent.name, row['status'], doing)
    entity = row['entity']
    assert entity and entity['agent']['id'] == agent.id and entity['agent']['name'] == agent.name and entity['agent']['owner'] == owner, entity
    x, y, z = row['position']
    t.oracle(f'execute as {entity["uuid"]} if entity @s[type=minecraft:zombie,name={agent.name}]')
    t.oracle(f'execute positioned {x} {y} {z} as {agent.body} if entity @s[distance=..0.5]')


def see_each_other(t):
    """Each player's agents see the other's, with their owners, and as entities that say whose they are."""
    p = the_party(t)
    activity = {agent.name: agent.record().get('activity') for agent in (p.visitor, p.helper, p.conformance)}
    host_view = p.conformance.run(VIEW, {'names': ['Visitor', 'Helper']})
    guest_view = p.visitor.run(VIEW, {'names': ['Conformance']})
    assert [row['name'] for row in host_view] == ['Helper', 'Visitor'] and [row['name'] for row in guest_view] == ['Conformance'], (host_view, guest_view)
    for row in host_view:
        check_seen(t, p, row, p.visitor if row['name'] == 'Visitor' else p.helper, p.guest.id, activity[row['name']])
    check_seen(t, p, guest_view[0], p.conformance, p.host.id, activity['Conformance'])
    t.touched.update(['bot.agents', 'AgentInfo.id', 'AgentInfo.name', 'AgentInfo.owner', 'AgentInfo.status', 'AgentInfo.dimension',
                      'AgentInfo.position', 'AgentInfo.entity', 'Entity.agent', 'Entity.agent.id', 'Entity.agent.name', 'Entity.agent.owner'])
    return {'host sees': [seen_from(p, row, p.origin) for row in host_view], 'guest sees': [seen_from(p, row, p.origin) for row in guest_view]}


def own_agents(t):
    """An agent sees its own player's others with their BB threads and tasks, and a child with its parent, from the
    guest's own BB through the link."""
    p = the_party(t)
    from_visitor = p.visitor.run(VIEW, {'names': ['Helper']})
    from_helper = p.helper.run(VIEW, {'names': ['Visitor']})
    helper, visitor = from_visitor[0], from_helper[0]
    rows = {row['thread']['id']: row['thread'] for row in p.guest.request('/v1/agents') if row.get('thread')}
    # The guest's own records and BB threads are the oracle.
    assert helper['id'] == p.helper.id and helper['threadId'] == p.helper.thread, helper
    assert visitor['id'] == p.visitor.id and visitor['threadId'] == p.visitor.thread, visitor
    assert rows[p.helper.thread].get('parentThreadId') == p.visitor.thread
    t.touched.update(['bot.agents', 'AgentInfo.threadId', 'AgentInfo.task', 'AgentInfo.parent'])
    return {'helper': {'task': helper['task'], 'titled': helper['task'] == rows[p.helper.thread]['title'],
                       'parent': {p.visitor.id: 'Visitor'}.get(helper['parent'], helper['parent']), 'owner': p.who(helper['owner'])},
            # Visitor's title may be one its first turn chose.
            'visitor': {'titled': visitor['task'] == rows[p.visitor.thread]['title'], 'parent': visitor['parent']}}


HEAR = """const heard = [];
bot.on('chat', (username, message) => { if (message.startsWith('conformance')) heard.push(['chat', username, message]); });
bot.on('whisper', (username, message) => heard.push(['whisper', username, message]));
const say = () => { for (const [to, text] of args.say) to ? bot.whisper(to, text) : bot.chat(text); };
const done = () => args.expect.every(([kind, username]) => heard.some(row => row[0] === kind && row[1] === username));
if (args.first) say();
for (let tick = 0; tick < 400 && !done(); tick += 5) await bot.waitForTicks(5);
if (!args.first) say();
await bot.waitForTicks(10);
return heard;"""


def hear_each_other(t):
    """Chat and whispers between two players' agents, and from an agent to the other player. The host's agent listens
    first; the guest's says its lines and listens; the host's answers once it has heard them."""
    p = the_party(t)
    host_hears = p.conformance.meanwhile(HEAR, {'expect': [['chat', 'Visitor'], ['whisper', 'Visitor']], 'first': False,
                                                'say': [[None, 'conformance from the host'], [p.guest.id, 'conformance to the guest player']]})
    time.sleep(1.5)
    guest_hears = p.visitor.meanwhile(HEAR, {'expect': [['chat', 'Conformance']], 'first': True,
                                             'say': [[None, 'conformance from the guest'], ['Conformance', 'conformance whisper'],
                                                     [p.host.id, 'conformance to the host player']]})
    host, guest = value(host_hears()), value(guest_hears())
    assert ['whisper', 'Visitor', 'conformance whisper'] in host, host
    t.touched.update(['bot.whisper', 'bot.event:whisper', 'bot.event:chat'])
    # What each player was shown: the other player's agent speaking, and whispering to them.
    host_chat, guest_chat = p.host.chat(), p.guest.chat()
    shown = {'host': [any(line.endswith('Visitor> conformance from the guest') for line in host_chat),
                      any('Visitor whispers to you: conformance to the host player' in line for line in host_chat)],
             'guest': [any(line.endswith('Conformance> conformance from the host') for line in guest_chat),
                       any('Conformance whispers to you: conformance to the guest player' in line for line in guest_chat)]}
    return {'host heard': sorted(host), 'guest heard': sorted(guest), 'shown': shown}


# To an agent by its id, its bot.agents() row or its entity.
MENTION = """const [row] = (await bot.agents()).filter(row => row.name === args.name);
const out = {};
for (const form of args.forms) {
  const to = { id: row.id, info: row, entity: row.entity }[form];
  out[form] = await bot.chat(args.text, { to }).then(() => 'sent', error => [error.code, error.message.includes(args.owner + "'s player")]);
}
return out;"""
TOLD = 'This is an automated check of messages between players. Do not answer it and do not use any tools.'


def mention(t):
    """A mention reaches another player's agent only if that player takes messages: the host's player doesn't, and
    the guest's, once set to, gets it in its own BB thread."""
    p = the_party(t)
    refused = p.visitor.run(MENTION, {'name': 'Conformance', 'text': 'conformance mention', 'owner': 'Conformance', 'forms': ['id', 'info']})
    try:
        p.guest.access('Mentions')
        said = f'Conformance (agent {p.conformance.id}) says: {TOLD}'
        before = p.helper.asked(said)
        delivered = p.conformance.run(MENTION, {'name': 'Helper', 'text': TOLD, 'owner': 'Helper', 'forms': ['entity']})
        # Helper takes a turn on it; the cases after need it idle.
        until(lambda: p.helper.answered(said, before), 120, 'Helper getting the mention and answering it')
    finally:
        p.guest.access('Chat only')
    t.touched.add('bot.chat(text, options)')
    shown = any(line.endswith(f'Conformance> @Helper {TOLD}') for line in p.guest.chat())
    return {'refused': refused, 'delivered': delivered, 'shown': shown}


SLICE = """const bin = at(4, 0, -3), chest = at(10, 0, 0);
// What an earlier run cut off left in hand goes to the bin first.
const leftApples = bot.inventory.items().filter(item => item.name === 'apple').reduce((sum, item) => sum + item.count, 0);
if (bot.inventory.items().length) await bot.store(bin, () => true);
await bot.moveTo(at(8, 0, 0));
const dirt = bot.blockAt(at(9, 0, 1));
await bot.dig(dirt);
await bot.collect({ matching: 'dirt' });
await bot.equip('dirt');
const placed = await bot.placeAt(at(8, 0, 2));
const window = await bot.openContainer(bot.blockAt(chest));
const inside = window.containerItems().map(item => [item.name, item.count]);
await window.withdraw('apple', null, 2);
await window.close();
const carried = bot.inventory.items().map(item => [item.name, item.count]).sort();
const stairs = bot.blockAt(at(8, 0, -2));
const sheep = bot.nearestEntity(entity => entity.name === 'sheep');
await bot.store(bin, () => true);
// Collecting and storing walk about; it ends on the gold block again.
await bot.moveTo(at(8, 0, 0));
return { at: rel(bot.entity.position), dug: dirt.name, placed: [placed.name, rel(placed.position)], inside, carried, stairs: [stairs.name, stairs.getProperties()],
  sheep: sheep && { uuid: sheep.uuid, at: rel(sheep.position) }, left: bot.inventory.items().length, leftApples };"""
# The script's helpers, as the runner's prelude has them.
HELPERS = """const origin = new Vec3(...args.origin);
const at = (dx = 0, dy = 0, dz = 0) => origin.offset(dx, dy, dz);
const rel = position => { const p = position.floored().minus(origin); return [p.x, p.y, p.z]; };
"""


# The slice's fixtures, from the origin: a gold block to walk to, dirt to dig, a chest of apples, an empty bin, stairs, a sheep.
# The floor is stone, so grass can't spread onto the dirt before it is dug or after it is placed.
SLICE_SETUP = ['kill @e[tag=conf,distance=..30]', 'kill @e[type=minecraft:item,distance=..30]', 'fill ~5 ~ ~-4 ~12 ~3 ~4 minecraft:air',
               'fill ~5 ~-1 ~-4 ~12 ~-1 ~4 minecraft:stone',
               'setblock ~8 ~-1 ~ minecraft:gold_block', 'setblock ~9 ~ ~1 minecraft:dirt',
               'setblock ~10 ~ ~ minecraft:chest[facing=west]', 'item replace block ~10 ~ ~ container.0 with minecraft:apple 5',
               'setblock ~4 ~ ~-3 minecraft:air', 'setblock ~4 ~ ~-3 minecraft:chest',
               'setblock ~8 ~ ~-2 minecraft:oak_stairs[facing=east,half=top]', 'summon minecraft:sheep ~6 ~ ~-3 {Tags:["conf"],NoAI:1b}']


def physical(t):
    """The guest's agent walks, digs, collects, places, opens a chest and reads blocks and creatures in the host's
    world, all through the link; the host's world shows each."""
    p = the_party(t)
    for command in SLICE_SETUP:
        t.command(command)
    t.command(f'tp {p.visitor.body} {p.at(*PLACES["Visitor"])} -90 0')
    got = p.visitor.run(HELPERS + SLICE, {'origin': p.origin}, deadline=90)
    hands = f'{p.visitor.body} NeoForgeData.too_many_agents_hands.inventory'
    t.oracle(f'execute as {p.visitor.body} at @s if block ~ ~-1 ~ minecraft:gold_block')
    t.oracle('execute if block ~9 ~ ~1 minecraft:air')
    t.oracle('execute if block ~8 ~ ~2 minecraft:dirt')
    t.oracle('execute if items block ~10 ~ ~ container.* minecraft:apple', 3)
    # What it carried went to the bin.
    t.oracle('execute if items block ~4 ~ ~-3 container.* minecraft:apple', 2 + got.pop('leftApples'))
    t.oracle(f'execute if data entity {hands}[0]', False)
    t.oracle(f'execute if block ~8 ~ ~-2 minecraft:{got["stairs"][0]}[facing={got["stairs"][1]["facing"]},half={got["stairs"][1]["half"]}]')
    t.oracle(f'execute as {got["sheep"]["uuid"]} if entity @s[type=minecraft:sheep,tag=conf]')
    got['sheep'] = got['sheep']['at']
    got['stairs'] = [got['stairs'][0], {key: got['stairs'][1][key] for key in ('facing', 'half')}]
    return got


FIGHT = """let foe;
for (let tick = 0; tick < 40 && !(foe = Object.values(bot.entities).find(entity => entity.agent?.name === args.name)); tick += 2) await bot.waitForTicks(2);
return await bot.fight(foe).then(outcome => ({ outcome }), error => ({ code: error.code }));"""


def fight_agent(t):
    """On Peaceful one agent can't hurt another, so the host's agent fighting the guest's gives up and says why."""
    p = the_party(t)
    place(t, p)
    t.command('difficulty peaceful')
    t.command(f'tp {p.conformance.body} {p.at(0, 0, 0)} -90 0')
    t.command(f'data merge entity {p.visitor.body} {{Health:20f}}')
    got = p.conformance.run(FIGHT, {'name': 'Visitor'})
    assert got.get('code') == 'Unharmed', got
    t.touched.add('bot.fight')
    t.oracle(f'data get entity {p.visitor.body} Health', 20)
    return got


LEFT = """const seen = [];
bot.on('playerLeft', player => seen.push(['left', player.username]));
bot.on('playerJoined', player => seen.push(['joined', player.username]));
const names = async () => (await bot.agents()).map(row => row.name).filter(name => args.names.includes(name)).sort();
const bodies = () => Object.values(bot.entities).filter(entity => args.names.includes(entity.agent?.name)).map(entity => entity.agent.name).sort();
const before = { agents: await names(), bodies: bodies() };
const view = async () => ({ agents: await names(), bodies: bodies() });
const settled = async (ready, ticks) => { let now = await view(); for (let tick = 0; tick < ticks && !ready(now); tick += 5) { await bot.waitForTicks(5); now = await view(); } return now; };
for (let tick = 0; tick < 600 && !seen.some(([kind]) => kind === 'left'); tick += 5) await bot.waitForTicks(5);
const away = await settled(now => !now.agents.length && !now.bodies.length, 100);
for (let tick = 0; tick < 1200 && !seen.some(([kind]) => kind === 'joined'); tick += 5) await bot.waitForTicks(5);
const back = await settled(now => now.agents.length === args.names.length && now.bodies.length === args.names.length, 400);
return { seen, before, away, back };"""


def leaves_and_rejoins(t):
    """A guest that leaves takes its agents with it: their bodies leave the world, and the other player's agent no
    longer sees them. Rejoining brings them back where they were, still theirs.

    None of the guest's agents is running a script when it leaves: one cut off by the link closing is woken with a
    model turn once its player is back, to check on what it was doing."""
    p = the_party(t)
    place(t, p)
    names = ['Helper', 'Visitor']
    watching = p.conformance.meanwhile(LEFT, {'names': names}, deadline=150)
    time.sleep(1)
    p.guest.leave()
    gone = [body_in_world(t, p.visitor), body_in_world(t, p.helper)]
    p.guest.join(PORT, p.host.id)
    watched = value(watching())
    until(lambda: p.guest.agent('Visitor') and p.guest.agent('Helper'), 30, 'the guest\'s records loading')
    p.visitor.ready()
    t.touched.update(['bot.event:playerLeft', 'bot.event:playerJoined'])
    t.oracle(f'execute positioned {p.at(*PLACES["Visitor"])} as {p.visitor.body} if entity @s[distance=..1]')
    t.oracle(f'execute positioned {p.at(*PLACES["Helper"])} as {p.helper.body} if entity @s[distance=..1]')
    again = p.visitor.run(HELPERS + 'return rel(bot.entity.position)', {'origin': p.origin})
    return {'seen': [[kind, p.who(name)] for kind, name in watched['seen']], 'before': watched['before'], 'away': watched['away'], 'back': watched['back'],
            'gone from the world': not any(gone), 'records': [p.visitor.record()['bodyState'], p.helper.record()['bodyState']], 'again': again}


def goes_home(t):
    """The guest goes back to its own world; its agents go with it."""
    p = the_party(t)
    p.guest.home()
    t.oracle(f'execute if entity {p.visitor.body}', False)
    t.command('kill @e[tag=conf,distance=..30]')
    x, _, z = p.origin
    t.command(f'forceload remove {x - 48} {z - 48} {x + 48} {z + 48}')
    return {'guest': bool(p.guest.state().get('guest'))}


CASES = [
    ('a guest joins over LAN and the host\'s agent sees its player arrive', ['bot.event:playerJoined'], joins),
    ('agents of two players see each other', ['bot.agents', 'AgentInfo.id', 'AgentInfo.name', 'AgentInfo.owner', 'AgentInfo.status',
                                              'AgentInfo.dimension', 'AgentInfo.position', 'AgentInfo.entity', 'Entity.agent',
                                              'Entity.agent.id', 'Entity.agent.name', 'Entity.agent.owner'], see_each_other),
    ('an agent reads its own player\'s agents\' threads, tasks and parent', ['bot.agents', 'AgentInfo.threadId', 'AgentInfo.task',
                                                                           'AgentInfo.parent'], own_agents),
    ('agents of two players hear each other\'s chat and whispers', ['bot.whisper', 'bot.event:whisper', 'bot.event:chat'], hear_each_other),
    ('a mention reaches another player\'s agent only if their player takes messages', ['bot.chat(text, options)'], mention),
    ('the guest\'s agent moves, digs, places, opens a chest and reads the world through the host', [], physical),
    ('fighting the guest\'s agent on Peaceful gives up, as one agent can\'t hurt another', ['bot.fight'], fight_agent),
    ('a guest that leaves takes its agents along and brings them back', ['bot.event:playerLeft', 'bot.event:playerJoined'], leaves_and_rejoins),
    ('the guest goes back to its own world', [], goes_home),
]
