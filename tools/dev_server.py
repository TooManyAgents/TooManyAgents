"""The development dedicated server: a packaged build of this checkout in run/servers/<target>.

tools/dev server start|stop|reload|status [--target 26.3] [--json]
tools/dev server command "MINECRAFT COMMAND"

Each Minecraft version has its own game directory, so its world is only ever opened by that version. One server runs
at a time, the last started one's target being the default.

It listens on 127.0.0.1:25598 only, in offline mode, so test clients join with
`tools/game --client ID ui dev_join --json '{"port":25598}'`. Commands go over RCON on
127.0.0.1:25597 with a password kept in the game directory's server.properties; it is never printed.
"""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import struct
import subprocess
import sys
import time

import artifacts
from launcher import DETACHED, FORCE, ROOT, CHECKOUT, process_info, same_process, take_lock, write_json

SERVERS = ROOT / 'run/servers'
STATE_DIR = ROOT / 'run/dev/server'
STATE = STATE_DIR / 'server.json'
LOG = STATE_DIR / 'server.log'
PORT = 25598
RCON_PORT = 25597
READY_TIMEOUT = 300
EXIT_TIMEOUT = 90
MARKER = '-Dtoo_many_agents.devServer=' + artifacts.sha256(str(CHECKOUT).encode())[:8]
READY = re.compile(r'\]: Done \([0-9.]+s\)!')

PROPERTIES = {
    'online-mode': 'false',  # test clients are offline --username accounts
    'white-list': 'false',  # 26.3 turns the whitelist on by default; any test client may join
    'enforce-secure-profile': 'false',
    'server-ip': '127.0.0.1',
    'server-port': str(PORT),
    # Named as the development world, so joined test clients get development controls here too.
    'level-name': 'too-many-agents-development',
    'level-type': 'minecraft\\:flat',
    'generator-settings': json.dumps({'layers': [{'block': 'minecraft:bedrock', 'height': 1},
                                                 {'block': 'minecraft:dirt', 'height': 2},
                                                 {'block': 'minecraft:grass_block', 'height': 1}],
                                      'biome': 'minecraft:plains'}, separators=(',', ':')),
    'generate-structures': 'false',
    'spawn-protection': '0',
    # A flat world fills with slimes, which push bodies about and break tests; summon what a test needs.
    'spawn-monsters': 'false',
    'enable-command-block': 'true',
    'enable-rcon': 'true',
    'rcon.port': str(RCON_PORT),
    'broadcast-rcon-to-ops': 'false',
    'motd': 'Too Many Agents development server',
}


# State

def read_state():
    try:
        return json.loads(STATE.read_text())
    except (OSError, ValueError):
        return {}


def game_dir(target):
    return SERVERS / target


def current_target():
    """The target of the server running or last started, else the primary target."""
    return artifacts.target(read_state().get('target'))


def running():
    """The server's recorded identity while that exact process lives, else None."""
    state = read_state()
    game = state.get('game')
    return state if game and same_process(game, MARKER) else None


def properties(directory):
    values = {}
    try:
        lines = (directory / 'server.properties').read_text().splitlines()
    except OSError:
        return values
    for line in lines:
        if '=' in line and not line.lstrip().startswith('#'):
            key, value = line.split('=', 1)
            values[key.strip()] = value.strip()
    return values


def prepare(directory):
    """First start writes the test settings and RCON password; later starts keep any edits."""
    directory.mkdir(parents=True, exist_ok=True)
    # Accepted by the product owner for this local test server only.
    (directory / 'eula.txt').write_text('# Local development server of Too Many Agents\neula=true\n')
    target = directory / 'server.properties'
    if not target.exists():
        values = {**PROPERTIES, 'rcon.password': secrets.token_urlsafe(24)}
        target.write_text(''.join(f'{key}={value}\n' for key, value in values.items()))
        target.chmod(0o600)
    # NeoForge otherwise announces the server to the local network. 26.3 reads this from its synced config.
    for name in ('neoforge-server.toml', 'neoforge-synced.toml'):
        neoforge = directory / 'config' / name
        if not neoforge.exists():
            neoforge.parent.mkdir(exist_ok=True)
            neoforge.write_text('advertiseDedicatedServerToLan = false\n')


def listening(port):
    with socket.socket() as probe:
        probe.settimeout(1)
        return probe.connect_ex(('127.0.0.1', port)) == 0


class Closed(OSError):
    pass


# RCON (https://minecraft.wiki/w/RCON): little-endian length, id, type, then a NUL-terminated body.

def rcon(command, timeout=30):
    directory = game_dir(current_target())
    values = properties(directory)
    password = values.get('rcon.password')
    if values.get('enable-rcon') != 'true' or not password:
        raise RuntimeError(f'RCON is not enabled in {directory / "server.properties"}.')
    with socket.create_connection(('127.0.0.1', int(values.get('rcon.port', RCON_PORT))), timeout=timeout) as connection:
        def send(request_id, kind, body):
            payload = struct.pack('<ii', request_id, kind) + body.encode() + b'\0\0'
            connection.sendall(struct.pack('<i', len(payload)) + payload)

        buffer = b''

        def receive():
            nonlocal buffer
            while len(buffer) < 4 or len(buffer) < 4 + struct.unpack('<i', buffer[:4])[0]:
                chunk = connection.recv(4096)
                if not chunk:
                    raise Closed('The server closed the RCON connection.')
                buffer += chunk
            size = struct.unpack('<i', buffer[:4])[0]
            packet, buffer = buffer[4:4 + size], buffer[4 + size:]
            return struct.unpack('<i', packet[:4])[0], packet[8:-2].decode(errors='replace')

        send(1, 3, password)
        if receive()[0] == -1:
            raise RuntimeError('The server refused the RCON password.')
        send(2, 2, command)
        reply = receive()[1]
        # Long replies arrive as several packets; collect what follows promptly.
        connection.settimeout(0.3)
        try:
            while True:
                reply += receive()[1]
        except (TimeoutError, socket.timeout):
            return reply


# Lifecycle

def log_tail(lines=5):
    try:
        return '\n'.join(LOG.read_text(errors='replace').splitlines()[-lines:])
    except OSError:
        return ''


def build(target):
    builds = STATE_DIR / 'builds'
    builds.mkdir(parents=True, exist_ok=True)
    log = builds / f'{time.strftime("%Y%m%d-%H%M%S")}.log'
    say(f'Building this checkout for Minecraft {target}...')
    artifact = artifacts.build(target, log, on_wait=lambda: say('Waiting for another build in this checkout...'))
    for old in sorted(builds.glob('*.log'))[:-10]:
        old.unlink(missing_ok=True)
    return artifact


def launch(artifact):
    for port in (PORT, RCON_PORT):
        if listening(port):
            raise RuntimeError(f'Something already listens on 127.0.0.1:{port}; another checkout\'s server?')
    target = artifact.get('target', artifacts.LEGACY_TARGET)
    directory = game_dir(target)
    prepare(directory)
    mods = directory / 'mods'
    mods.mkdir(exist_ok=True)
    # Only ever replace our own JAR; other mods in the folder stay.
    for old in mods.glob('too-many-agents*.jar'):
        old.unlink()
    shutil.copyfile(Path(artifact['dir']) / artifact['jar'], mods / artifact['jar'])
    server = artifact['server']
    command = [server['java'], '@' + server['vmArgsFile'], '-Dfile.encoding=UTF-8', MARKER,
               '-cp', os.pathsep.join(server['classpath']), server['mainClass'], '@' + server['programArgsFile'],
               '--nogui']
    env = {key: value for key, value in os.environ.items() if not key.startswith('BB_')}
    if LOG.exists():
        LOG.replace(STATE_DIR / 'server.previous.log')
    started = time.time()
    with LOG.open('w') as output:
        child = subprocess.Popen(command, cwd=directory, env=env, stdin=subprocess.DEVNULL,
                                 stdout=output, stderr=subprocess.STDOUT, **DETACHED)
    info = process_info(child.pid)
    game = {'pid': child.pid, 'startedAt': info[0] if info else started, 'artifact': artifact['id']}
    write_json(STATE, {'game': game, 'artifact': artifact['id'], 'target': target, 'phase': 'starting', 'port': PORT})
    say(f'Started the server (pid {child.pid}) from artifact {artifact["id"]}; waiting for it to be ready...')
    deadline = time.monotonic() + READY_TIMEOUT
    while time.monotonic() < deadline:
        code = child.poll()
        if code is not None:
            write_json(STATE, {**read_state(), 'phase': 'crashed', 'exitCode': code})
            reports = [path for path in (directory / 'crash-reports').glob('*.txt') if path.stat().st_mtime >= started]
            detail = f' Crash report: {max(reports, key=lambda path: path.stat().st_mtime)}.' if reports else ''
            raise RuntimeError(f'The server exited while starting (code {code}).{detail} Log: {LOG}\n{log_tail()}')
        # RCON opens just after "Done"; commands need it.
        if READY.search(LOG.read_text(errors='replace')) and listening(RCON_PORT):
            # Since 26.3 monsters follow the game rule, which spawn-monsters no longer sets.
            if target != artifacts.LEGACY_TARGET:
                rcon('gamerule spawn_monsters false')
            write_json(STATE, {**read_state(), 'phase': 'running'})
            say(f'The server is ready on 127.0.0.1:{PORT}.')
            return
        time.sleep(1)
    raise RuntimeError(f'The server is running (pid {child.pid}) but not ready after {READY_TIMEOUT}s. Log: {LOG}')


def stop():
    state = running()
    if not state:
        write_json(STATE, {**read_state(), 'phase': 'stopped'})
        return
    pid = state['game']['pid']
    try:
        rcon('stop', timeout=10)
    except Closed:
        pass  # the server may close RCON before it replies to stop
    except (OSError, RuntimeError) as failure:
        # A dedicated server saves on SIGTERM too, but on Windows the process just ends.
        say(f'RCON stop failed ({failure}); {FORCE.format(pid=pid)}.')
        if same_process(state['game'], MARKER):
            os.kill(pid, signal.SIGTERM)
    say(f'Waiting for the server (pid {pid}) to save and exit...')
    deadline = time.monotonic() + EXIT_TIMEOUT
    while same_process(state['game'], MARKER):
        if time.monotonic() > deadline:
            raise RuntimeError(f'The server (pid {pid}) is still running after {EXIT_TIMEOUT}s. Check it before stopping it yourself.')
        time.sleep(0.5)
    write_json(STATE, {**read_state(), 'phase': 'stopped'})


def say(message):
    print('[dev] ' + time.strftime('%H:%M:%S ') + message, file=sys.stderr, flush=True)


def status():
    state = read_state()
    alive = running() is not None
    phase = state.get('phase', 'never started')
    if not alive and phase in ('starting', 'running'):
        phase = 'exited'
    target = state.get('target')
    return {'phase': phase, 'target': target, 'pid': state['game']['pid'] if alive else None,
            'artifact': state.get('artifact'), 'address': f'127.0.0.1:{PORT}',
            'gameDirectory': str(game_dir(target)) if target else None, 'log': str(LOG)}


def main(argv):
    parser = argparse.ArgumentParser(prog='tools/dev server', description='Run the development dedicated server.')
    commands = parser.add_subparsers(dest='command', required=True)
    for name, about in [('start', 'build and start the server'), ('stop', 'save and stop the server'),
                        ('reload', 'build, then restart the server if the build changed'),
                        ('status', 'show the server')]:
        sub = commands.add_parser(name, help=about)
        sub.add_argument('--json', action='store_true')
        if name in ('start', 'reload'):
            sub.add_argument('--target', help="Minecraft version, such as 26.3 (default: the last started server's, "
                                              "else the primary target)")
    commands.add_parser('command', help='run a Minecraft command over RCON and print the reply').add_argument('text')
    args = parser.parse_args(argv)
    if args.command == 'command':
        print(rcon(args.text))
        return 0
    if args.command in ('start', 'reload'):
        target = artifacts.target(args.target) if args.target else current_target()
    if args.command != 'status':
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        lock = take_lock(STATE_DIR / 'server.lock', 'Another tools/dev server command is running.')
        try:
            current = running()
            if args.command == 'start':
                if current:
                    raise RuntimeError(f'The server is already running (pid {current["game"]["pid"]}). Use tools/dev server reload.')
                launch(build(target))
            elif args.command == 'stop':
                stop()
            else:
                artifact = build(target)
                if current and current.get('artifact') == artifact['id']:
                    say(f'Already running artifact {artifact["id"]}; nothing to reload.')
                else:
                    stop()
                    launch(artifact)
        finally:
            lock.close()
    row = status()
    if args.json:
        print(json.dumps(row, indent=2))
    else:
        print(f'server           {row["target"] or "-":<8} {row["phase"]:<20} {"pid " + str(row["pid"]) if row["pid"] else "-":<12} '
              f'{row["artifact"] or "-":<12} {row["address"]}')
    return 0 if args.command in ('status', 'stop') or row['phase'] == 'running' else 1
