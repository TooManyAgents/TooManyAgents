"""Scripting API conformance: runs cases against a test client, accounts for coverage, compares two targets.

A case runs as the conformance agent's real minecraft_run tool call (through the development-only tool route),
so no model turn is spent. See README.md.
"""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import time
from urllib.parse import quote

HERE = Path(__file__).resolve().parent
TOOLS = HERE.parent
ROOT = TOOLS.parent
sys.path.insert(0, str(TOOLS))
from game_client import GameClient  # noqa: E402
from launcher import client as dev_client  # noqa: E402

CASES = HERE / 'cases'
STRUCTURES = HERE / 'structures'
RESULTS = ROOT / 'run/conformance'
AGENT = 'Conformance'
# Chunks kept loaded around an area's origin: its fixtures and everything its agent sees.
REACH = 48


def api():
    """{ids, schema} of the public scripting API and the physical tools."""
    return json.loads(subprocess.run(['node', str(HERE / 'api.mjs')], check=True, capture_output=True, encoding='utf-8').stdout)


class Game:
    """One test client: commands as its player, and tool calls as the conformance agent's own."""

    def __init__(self, client_id):
        self.client = dev_client(client_id)
        self.http = GameClient(self.client.game_dir, timeout=330)
        self.session = self.http.request('/v1/state').get('session')
        if not self.session:
            raise SystemExit(f'{client_id} has no world open.')
        self.agent = self.find_agent()

    def command(self, text):
        return self.http.request('/v1/command', {'session': self.session, 'command': text})

    def tool(self, name, arguments):
        """The tool's result as an agent receives it: (text, isError)."""
        result = self.http.request(f'/v1/agents/{quote(self.agent, safe="")}/tool', {'tool': name, 'arguments': arguments})
        if isinstance(result, str):
            return result, False
        return '\n'.join(part.get('text', '') for part in result.get('content', [])), bool(result.get('isError'))

    def install_structures(self):
        """Puts tools/conformance/structures/*.nbt where /place template conformance:NAME finds them without a reload."""
        # The world's own structures folder is "structure" since 1.21.2.
        folder = 'structures' if self.client.target == '1.21.1' else 'structure'
        into = self.client.game_dir / f'saves/too-many-agents-development/generated/conformance/{folder}'
        into.mkdir(parents=True, exist_ok=True)
        for path in STRUCTURES.glob('*.nbt'):
            (into / path.name).write_bytes(path.read_bytes())

    def save_structure(self, name, corners):
        """Captures the blocks between two corners, block entities included, as structures/NAME.nbt, using the
        agent's own schematic.save, which writes what structure blocks write. Fixtures are made once, on 1.21.1."""
        relative = f'conformance/structures/{name}.nbt'
        run_script(self, f'await bot.schematic.save({relative!r}, {{ from: new Vec3(...args.from), to: new Vec3(...args.to) }})',
                   {'from': corners[:3], 'to': corners[3:]})
        folder = Path(self.http.request(f'/v1/agents/{quote(self.agent, safe="")}')['environment']['path'])
        STRUCTURES.mkdir(exist_ok=True)
        (STRUCTURES / f'{name}.nbt').write_bytes((folder / relative).read_bytes())
        print(f'saved {STRUCTURES / name}.nbt; place it with: place template conformance:{name} ~ ~ ~')

    def status(self):
        return self.http.request(f'/v1/agents/{quote(self.agent, safe="")}').get('status')

    def find_agent(self):
        """The agent named Conformance, spawned with one short model turn the first time, since a tool call needs its BB thread."""
        for row in self.http.request('/v1/agents'):
            if row.get('name') == AGENT and row.get('conversation') == 'active' and row.get('threadId'):
                return row['id']
        print(f'Spawning the {AGENT} agent (one short model turn gives it a BB thread)...', flush=True)
        created = self.http.request('/v1/agents/spawn', {
            'name': AGENT, 'mob': 'minecraft:zombie', 'mode': 'creative_commands', 'modder': True, 'providerId': 'claude-code',
            'model': 'claude-sonnet-5-5', 'reasoningLevel': 'medium',
            'initialTask': 'Reply with the single word ok. Do not use any tools.'})
        for _ in range(90):
            row = self.http.request(f'/v1/agents/{quote(created["id"], safe="")}')
            if row.get('threadId') and row.get('status') == 'idle':
                return created['id']
            time.sleep(2)
        raise SystemExit(f'The {AGENT} agent did not finish its first turn in 3 minutes.')


def run_script(game, code, script_args, deadline=120):
    """Runs code as minecraft_run and returns its value; waits again while it is still running."""
    text, failed = game.tool('minecraft_run', {'code': code, 'args': script_args, 'deadline': deadline})
    while True:
        body = parse(text)
        if isinstance(body, dict) and 'running' in body and 'result' not in body and 'error' not in body:
            text, failed = game.tool('minecraft_run', {})
            continue
        if failed or not isinstance(body, dict) or 'error' in body:
            raise ScriptFailed(body.get('error') if isinstance(body, dict) else text)
        return body['result']['value']


class ScriptFailed(Exception):
    pass


def parse(text):
    try:
        return json.loads(text)
    except ValueError:
        return text


def wrap(command, origin, agent):
    """A command run at the area's origin, so ~ coordinates are relative to it; {agent} is the agent's UUID."""
    return 'execute positioned %d %d %d run %s' % (*origin, command.replace('{agent}', agent))


def check_oracle(game, command, expect, origin, agent):
    reply = game.command(wrap(command, origin, agent))
    got = reply.get('success') if isinstance(expect, bool) else reply.get('result')
    return got == expect, {'command': command, 'expect': expect, 'got': got, 'output': reply.get('output', [])[:2]}


class Area:
    """An area's cases: cases/NAME.js runs in scripts; cases/NAME.py drives tools directly."""

    def __init__(self, name, game, schema):
        self.name, self.game, self.schema = name, game, schema
        self.js = CASES / f'{name}.js'
        self.py = CASES / f'{name}.py'
        if self.js.exists():
            self.source = ('const __raw = { bot, Vec3, Item, ChatMessage, MessageBuilder, fs };\nreturn await (async () => {\n'
                           f'const __schema = {json.dumps(schema["schema"])};\nconst __ids = {json.dumps(schema["ids"])};\n'
                           + (HERE / 'prelude.js').read_text(encoding='utf-8') + '\n' + self.js.read_text(encoding='utf-8') + '\nreturn await __main(args);\n})();\n')
            listing = run_script(game, self.source, {'list': True, 'origin': [0, 0, 0]})
            self.options, self.cases = listing['area'], listing['cases']
        else:
            spec = importlib.util.spec_from_file_location(f'conformance_{name}', self.py)
            module = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(module)
            self.options = module.AREA
            self.cases = []
            for case_name, covers, *options, function in module.CASES:
                self.cases.append({'name': case_name, 'covers': covers, 'setup': options[0].get('setup', []) if options else [], 'run': function})
        self.origin = self.options['origin']

    def prepare(self):
        x, y, z = self.origin
        game, uuid = self.game, self.agent_uuid()
        game.install_structures()
        game.command(f'forceload add {x - REACH} {z - REACH} {x + REACH} {z + REACH}')
        mode = self.options.get('mode', 'creative_commands')
        game.http.request(f'/v1/agents/{quote(game.agent, safe="")}/settings', {'mode': mode, 'modder': True})
        for command in self.options.get('setup', []):
            self.setup_command(command)
        game.command(f'tp {uuid} {x} {y} {z}')

    def setup_command(self, command):
        # A step of the player's own client, as tools/game ui runs it: {'ui': 'dev_press', 'button': 0, 'ticks': 100}.
        if isinstance(command, dict):
            self.game.http.request('/v1/ui', {**{k: v for k, v in command.items() if k != 'ui'}, 'action': command['ui']})
            return
        reply = self.game.command(wrap(command, self.origin, self.agent_uuid()))
        # Only a command Minecraft couldn't parse has no result; one that changed nothing, like filling air with air, is fine.
        if 'result' not in reply:
            raise SystemExit(f'{self.name} setup failed: {command}: {reply.get("output")}')

    def agent_uuid(self):
        if not hasattr(self, 'uuid'):
            self.uuid = run_script(self.game, 'return bot.entity.uuid', {})
        return self.uuid

    def run(self, case):
        """One case's record: status, facts, error, oracles, problems."""
        ids = set(self.schema['ids'])
        for command in case['setup']:
            self.setup_command(command)
        started = time.monotonic()
        oracles, problems, error, facts, touched = [], [], None, None, set()
        try:
            if 'run' in case:
                tool_case = ToolCase(self)
                oracles, touched = tool_case.oracles, tool_case.touched
                facts = case['run'](tool_case)
            else:
                value = run_script(self.game, self.source, {'only': case['name'], 'origin': self.origin}, self.options.get('deadline', 120))
                facts, error, oracles, touched = value['facts'], value.get('error'), value['oracles'], set(value['touched'])
        except ScriptFailed as failure:
            error = {'name': 'ScriptFailed', 'code': None, 'message': str(failure)}
        except (AssertionError, KeyError, TypeError, AttributeError) as failure:
            error = {'name': type(failure).__name__, 'code': None, 'message': str(failure) or repr(failure)}
        checked = []
        for command, expect in oracles:
            ok, record = check_oracle(self.game, command, expect, self.origin, self.agent_uuid())
            checked.append(record)
            if not ok:
                problems.append(f'oracle {command!r} gave {record["got"]!r}, expected {expect!r}')
        for claim in case['covers']:
            if claim not in ids:
                problems.append(f'claims {claim}, which is not an API id')
            elif claim not in touched:
                problems.append(f'claims {claim} but never ' + ('saw it fire' if '.event:' in claim else 'touched it'))
        status = self.game.status()
        if status != 'idle':
            problems.append(f'the agent is {status}: something woke it, which costs a model turn')
        return {'status': 'error' if error else 'fail' if problems else 'pass', 'facts': facts, 'error': error,
                'problems': problems, 'oracles': checked, 'covers': case['covers'], 'touched': sorted(touched),
                'seconds': round(time.monotonic() - started, 1)}


class ToolCase:
    """What a Python case gets as t: tool calls as the agent's own, recording each tool and option used."""

    def __init__(self, area):
        self.area, self.origin, self.touched, self.oracles = area, area.origin, set(), []

    def call(self, name, arguments):
        """(body, isError): the tool's result, parsed as JSON when it is."""
        self.touched.add(f'tool:{name}')
        self.touched.update(f'tool:{name}.{key}' for key in arguments)
        text, failed = self.area.game.tool(name, arguments)
        return parse(text), failed

    def exercised(self, *ids):
        """Counts API ids that a script run through call used, such as the events it heard: the runner sees only tool
        ids. Name an id only once the script's result shows it really happened."""
        self.touched.update(ids)

    def agent(self):
        """The game's own record of the agent: idleRunning, scriptRunning, position, settings and the rest."""
        return self.area.game.http.request(f'/v1/agents/{quote(self.area.game.agent, safe="")}')

    def oracle(self, command, expect=True):
        self.oracles.append([command, expect])

    def command(self, text):
        """A setup command at the area's origin; fails the case if Minecraft refuses it."""
        reply = self.area.game.command(wrap(text, self.origin, self.area.agent_uuid()))
        if 'result' not in reply:
            raise ScriptFailed(f'command {text!r} failed: {reply.get("output")}')
        return reply



# Which declared object a runtime member list belongs to, and how a script reaches one.
PROBES = {'bot': 'bot', 'Entity': 'bot.entity', 'Window': 'bot.inventory',
          'Block': 'bot.blockAt(bot.entity.position.offset(0, -1, 0))', 'Item': 'bot.inventory.items()[0]'}
PROBE = '''const out = {};
for (const [type, get] of Object.entries(args.probes)) {
  let value; try { value = (0, eval)('(' + get + ')'); } catch { continue; }
  const names = new Set();
  for (let o = value; o && o !== Object.prototype && o !== Function.prototype; o = Object.getPrototypeOf(o))
    for (const name of Object.getOwnPropertyNames(o)) if (!name.startsWith('_') && name !== 'constructor') names.add(name);
  out[type] = [...names];
}
return out;'''


def undeclared(game, ids):
    """Members reachable at runtime on bot and a few objects that the declarations don't list."""
    try:
        found = run_script(game, PROBE, {'probes': PROBES})
    except ScriptFailed as failure:
        return {'error': str(failure)}
    declared = {}
    for id in ids:
        owner, _, member = id.partition('.')
        if not member.startswith('event:'):
            declared.setdefault(owner, set()).add(member.split('(')[0].split('.')[0])
    return {owner: sorted(set(names) - declared.get(owner, set())) for owner, names in found.items()
            if set(names) - declared.get(owner, set())}


def results_dir(target):
    return RESULTS / target


def load_results(target):
    out = {}
    for path in sorted(results_dir(target).glob('*.json')):
        if path.name.startswith('_'):
            continue
        out[path.stem] = json.loads(path.read_text())
    return out


def coverage(schema, results):
    """(covered, uncovered): ids claimed by passing cases, and the rest."""
    claimed = set()
    for cases in results.values():
        for record in cases.values():
            if record['status'] == 'pass':
                claimed.update(record['covers'])
    ids = schema['ids']
    return [id for id in ids if id in claimed], [id for id in ids if id not in claimed]


def grouped(ids):
    groups = {}
    for id in ids:
        owner = id.split(':', 1)[0] if id.startswith('tool:') else id.split('.')[0]
        groups.setdefault(owner, []).append(id[len(owner) + 1:] if id.startswith(owner + '.') or id.startswith('tool:') else id)
    return '\n'.join(f'  {owner} ({len(members)}): {" ".join(members)}' for owner, members in groups.items())


def print_coverage(schema, target, verbose):
    covered, uncovered = coverage(schema, load_results(target))
    print(f'\ncoverage on {target}: {len(covered)} of {len(schema["ids"])} ids, {len(uncovered)} uncovered')
    if uncovered and verbose:
        print(grouped(uncovered))
    return not uncovered


def compare(a, b):
    """Every case's status and facts on target a against target b, less the listed version differences."""
    allowed = {entry['case'] + ('.' + entry['fact'] if entry.get('fact') else ''): entry['reason']
               for entry in json.loads((HERE / 'differences.json').read_text(encoding='utf-8'))}
    left, right = load_results(a), load_results(b)
    failures, passed, allowed_used = [], 0, []
    for area in sorted(set(left) | set(right)):
        for name in sorted(set(left.get(area, {})) | set(right.get(area, {}))):
            key = f'{area}/{name}'
            x, y = left.get(area, {}).get(name), right.get(area, {}).get(name)
            if key in allowed:
                allowed_used.append(f'{key}: {allowed[key]}')
                continue
            if x is None or y is None:
                failures.append(f'{key}: only on {a if y is None else b}')
                continue
            diffs = []
            if x['status'] != y['status']:
                diffs.append(f'status {x["status"]} on {a}, {y["status"]} on {b}')
            fx, fy = x['facts'] or {}, y['facts'] or {}
            for fact in sorted(set(fx) | set(fy)) if isinstance(fx, dict) and isinstance(fy, dict) else ['']:
                vx, vy = (fx.get(fact), fy.get(fact)) if fact else (fx, fy)
                if vx == vy:
                    continue
                if f'{key}.{fact}' in allowed:
                    allowed_used.append(f'{key}.{fact}: {allowed[key + "." + fact]}')
                else:
                    diffs.append(f'{fact or "facts"}: {json.dumps(vx)} on {a}, {json.dumps(vy)} on {b}')
            if diffs:
                failures.append(f'{key}: ' + '; '.join(diffs))
            else:
                passed += 1
    for line in allowed_used:
        print(f'allowed  {line}')
    for line in failures:
        print(f'DIFFERS  {line}')
    print(f'\n{passed} cases match, {len(allowed_used)} listed differences, {len(failures)} unexplained differences')
    return not failures


def areas():
    return sorted({path.stem for path in CASES.glob('*.js')} | {path.stem for path in CASES.glob('*.py')})


def run(client_id, selection, verbose):
    schema = api()
    game = Game(client_id)
    target = game.client.target
    out = results_dir(target)
    out.mkdir(parents=True, exist_ok=True)
    wanted = {}
    for item in selection or areas():
        area, _, case = item.partition('/')
        if area not in areas():
            raise SystemExit(f'No area {area}; areas: {", ".join(areas())}')
        wanted.setdefault(area, set()).update([case] if case else [])
    totals = {'pass': 0, 'fail': 0, 'error': 0}
    started = time.monotonic()
    for name, only in wanted.items():
        area = Area(name, game, schema)
        cases = [case for case in area.cases if not only or case['name'] in only]
        missing = only - {case['name'] for case in cases}
        if missing:
            raise SystemExit(f'{name} has no case {", ".join(sorted(missing))}')
        area.prepare()
        path = out / f'{name}.json'
        # A full area run replaces its results; a single case updates its own.
        saved = json.loads(path.read_text()) if only and path.exists() else {}
        print(f'{name} ({target})')
        for case in cases:
            record = area.run(case)
            saved[case['name']] = record
            totals[record['status']] += 1
            mark = {'pass': 'pass ', 'fail': 'FAIL ', 'error': 'ERROR'}[record['status']]
            print(f'  {mark} {case["name"]}  ({record["seconds"]} s)')
            if record['error']:
                print(f'        {record["error"]["name"]}: {record["error"]["message"]}')
            for problem in record['problems']:
                print(f'        {problem}')
            if verbose and record['facts'] is not None:
                print(f'        facts {json.dumps(record["facts"])}')
            path.write_text(json.dumps(saved, indent=1, sort_keys=True) + '\n')
            if any('woke it' in problem for problem in record['problems']):
                raise SystemExit('Stopped: the conformance agent is taking a model turn.')
    extra = undeclared(game, schema['ids'])
    (out / '_undeclared.json').write_text(json.dumps(extra, indent=1) + '\n')
    print(f'\n{totals["pass"]} passed, {totals["fail"]} failed, {totals["error"]} errors in {round(time.monotonic() - started)} s')
    if extra:
        print('reachable at runtime but not declared: ' + '; '.join(f'{k}: {" ".join(v)}' if isinstance(v, list) else f'{k}: {v}' for k, v in extra.items()))
    complete = print_coverage(schema, target, verbose and not selection)
    return totals['fail'] == 0 and totals['error'] == 0 and (complete or bool(selection))
