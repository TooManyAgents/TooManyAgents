"""Named development clients: each a frozen packaged build of this checkout for one target, its own plugin
instance in the mod's BB, and one small supervisor process that builds before touching the running game.

Layout (all under this checkout):
  run/play             personal client 'play' (your worlds)
  run                  guarded test client 'test'
  run/clients/<id>     other test clients
  run/dev/clients/<id> supervisor lock, logs, build logs and staged plugin packages
  run/dev/artifacts    frozen builds shared by this checkout's clients
  run/dev/bb           the BB and downloads test clients share, whatever their target; 'play' uses your own in
                       ~/.too-many-agents, and a client started with --home its own

A client's first game fixes its target in <gameDir>/too-many-agents/development-target: its worlds
belong to that Minecraft version, and another version would upgrade them for good. A test client's
home for BB and downloads, when not run/dev/bb, is kept in <gameDir>/too-many-agents/development-home.

The game installs the agent runtime its JAR pins once the player agrees (BbRuntime.java). tools/dev
agrees for run/dev/bb only, so its clients install it as they start; 'play' and --home clients ask,
as a player's game does. Their plugin installs once the runtime is there.

<gameDir>/too-many-agents/development.json is the supervisor's status; the game reads it and
requests reloads through <gameDir>/too-many-agents/reload.request.
"""
import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
import threading
import urllib.error
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parent))
import artifacts  # noqa: E402
import bbcli  # noqa: E402
from console import utf8_output  # noqa: E402
import filelock  # noqa: E402
from game_client import GameClient  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
CHECKOUT = ROOT.resolve()
CLIENTS = ROOT / 'run/dev/clients'
ID = re.compile(r'[a-z0-9]+(-[a-z0-9]+)*')
HEARTBEAT = 5
READY_TIMEOUT = 600
EXIT_TIMEOUT = 90
# Short view distances too: a test world is looked at up close, and the chunks around it are most of what it costs to run.
QUIET_OPTIONS = ['onboardAccessibility:false', 'narrator:0', 'soundCategory_master:0.0',
                 'tutorialStep:none', 'pauseOnLostFocus:false', 'renderDistance:6', 'simulationDistance:5']
TARGET_RECORD = 'too-many-agents/development-target'
HOME_RECORD = 'too-many-agents/development-home'


@dataclass(frozen=True)
class Client:
    id: str
    target: str
    game_dir: Path
    state_dir: Path
    plugin_id: str
    test: bool

    @property
    def status_file(self):
        return self.game_dir / 'too-many-agents/development.json'

    @property
    def bb_home(self):
        """Where this client's BB and downloads live. Test clients never share the personal game's."""
        if not self.test:
            return Path.home() / '.too-many-agents'
        try:
            return Path((self.game_dir / HOME_RECORD).read_text().strip())
        except OSError:
            return bbcli.DEV_HOME


def claim_home(c, home):
    """Gives a test client its own home for BB and downloads before its first game, or checks the one it has."""
    home = Path(home).expanduser().resolve()
    if not c.test:
        raise ValueError('Only test clients take --home; play uses your own ~/.too-many-agents.')
    if home == Path.home() or any(home.is_relative_to((Path.home() / folder).resolve()) for folder in ('.too-many-agents', '.bb')):
        raise ValueError(f'{home} is a home of your own; give a test client a separate folder.')
    if (c.game_dir / HOME_RECORD).is_file() or (c.game_dir / TARGET_RECORD).is_file():
        if c.bb_home.resolve() != home:
            raise ValueError(f'Client {c.id} uses {c.bb_home}; use another client id for another home.')
        return
    write_text(c.game_dir / HOME_RECORD, str(home) + '\n')


def recorded_target(game_dir):
    """The Minecraft version whose worlds a game directory holds, or None before its first game."""
    try:
        return (game_dir / TARGET_RECORD).read_text().strip()
    except OSError:
        # Game directories from before targets existed hold 1.21.1 worlds.
        used = (game_dir / 'saves').exists() or (game_dir / 'server.properties').exists()
        return artifacts.LEGACY_TARGET if used else None


def check_target(game_dir, target, owner):
    """Refuses a target other than the one a game directory's worlds belong to."""
    recorded = recorded_target(game_dir)
    if recorded and recorded != target:
        raise ValueError(f'{owner} plays Minecraft {recorded}, so Minecraft {target} must not open its worlds.')


def claim_target(game_dir, target, owner):
    """Fixes a game directory's target before its first game."""
    check_target(game_dir, target, owner)
    if not (game_dir / TARGET_RECORD).is_file():
        write_text(game_dir / TARGET_RECORD, target + '\n')


def client(client_id, target=None):
    """Paths and identity for a client id. Pure; creates nothing.

    The target is the one the client's worlds belong to; asking for another is refused.
    """
    if not ID.fullmatch(client_id or '') or len(client_id) > 16:
        raise ValueError(f'Client ids are 1-16 lowercase letters, digits and single hyphens, not {client_id!r}.')
    game_dir = {'play': ROOT / 'run/play', 'test': ROOT / 'run'}.get(client_id, ROOT / 'run/clients' / client_id)
    if target:
        check_target(game_dir, artifacts.target(target), f'Client {client_id}')
    suffix = hashlib.sha256(f'{CHECKOUT}\n{client_id}'.encode()).hexdigest()[:8]
    return Client(client_id, artifacts.target(recorded_target(game_dir) or target), game_dir, CLIENTS / client_id,
                  f'tma-dev-{client_id}-{suffix}', client_id != 'play')


def clients():
    return sorted(path.name for path in CLIENTS.iterdir() if path.is_dir() and ID.fullmatch(path.name)) if CLIENTS.is_dir() else []


def read_status(c):
    try:
        return json.loads(c.status_file.read_text())
    except (OSError, ValueError):
        return {}


def write_json(path, data):
    write_text(path, json.dumps(data, indent=2) + '\n')


def write_text(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f'.{path.name}.{os.getpid()}.tmp')
    temporary.write_text(text)
    # Windows refuses to replace a file while anything has it open, as a reader of the status does for a moment.
    deadline = time.monotonic() + 5
    while True:
        try:
            temporary.replace(path)
            return
        except PermissionError:
            if sys.platform != 'win32' or time.monotonic() > deadline:
                raise
            time.sleep(0.02)


def locked(path, *, record=False):
    """Whether another process holds this lock file. Never blocks."""
    if not path.exists():
        return False
    with path.open('a') as handle:
        try:
            filelock.lock(handle, record=record)
        except BlockingIOError:
            return True
        filelock.unlock(handle, record=record)
        return False


def take_lock(path, message, *, record=False):
    path.parent.mkdir(parents=True, exist_ok=True)
    handle = path.open('a')
    try:
        # dev.lock also coordinates with Java's own lock on it, a record lock.
        filelock.lock(handle, record=record)
    except BlockingIOError:
        handle.close()
        raise RuntimeError(message) from None
    return handle


# Processes. A PID alone is never trusted: identity is the PID, its start time and our marker argument.

# Keeps a launched process running after the command that launched it returns, without a console window of its own on Windows.
DETACHED = ({'creationflags': subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW}
            if sys.platform == 'win32' else {'start_new_session': True})
# What stopping a process by force does. Windows has no signal a detached JVM can catch: os.kill ends it at once.
FORCE = 'ending pid {pid} without saving' if sys.platform == 'win32' else 'sending SIGTERM to pid {pid}'


def process_info(pid):
    if sys.platform == 'win32':
        return windows_process_info(pid)
    try:
        out = subprocess.run(['ps', '-ww', '-o', 'lstart=', '-o', 'command=', '-p', str(int(pid))],
                             capture_output=True, text=True, env={**os.environ, 'LC_ALL': 'C'}).stdout.strip()
    except (TypeError, ValueError):
        return None
    if not out:
        return None
    started = time.mktime(time.strptime(' '.join(out.split()[:5]), '%a %b %d %H:%M:%S %Y'))
    return started, ' '.join(out.split()[5:])


def windows_process_info(pid):
    """The same as ps gives, read from the process itself: asking PowerShell took seconds a call."""
    import ctypes
    from ctypes import wintypes
    kernel32, ntdll = ctypes.WinDLL('kernel32', use_last_error=True), ctypes.WinDLL('ntdll')
    kernel32.OpenProcess.argtypes, kernel32.OpenProcess.restype = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD], wintypes.HANDLE
    kernel32.GetExitCodeProcess.argtypes, kernel32.GetExitCodeProcess.restype = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)], wintypes.BOOL
    kernel32.GetProcessTimes.argtypes = [wintypes.HANDLE, *[ctypes.POINTER(wintypes.FILETIME)] * 4]
    kernel32.GetProcessTimes.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes, kernel32.CloseHandle.restype = [wintypes.HANDLE], wintypes.BOOL
    ntdll.NtQueryInformationProcess.argtypes = [wintypes.HANDLE, wintypes.ULONG, ctypes.c_void_p, wintypes.ULONG, ctypes.POINTER(wintypes.ULONG)]
    ntdll.NtQueryInformationProcess.restype = wintypes.LONG
    try:
        handle = kernel32.OpenProcess(0x1000, False, int(pid))  # PROCESS_QUERY_LIMITED_INFORMATION
    except (TypeError, ValueError, OverflowError):
        return None
    if not handle:
        return None
    try:
        # A process that has exited stays open while anything, such as our own Popen, holds a handle to it.
        code = wintypes.DWORD()
        if not kernel32.GetExitCodeProcess(handle, ctypes.byref(code)) or code.value != 259:  # STILL_ACTIVE
            return None
        created, unused = wintypes.FILETIME(), [wintypes.FILETIME() for _ in range(3)]
        if not kernel32.GetProcessTimes(handle, ctypes.byref(created), *map(ctypes.byref, unused)):
            return None
        # 100 ns intervals since 1601.
        started = ((created.dwHighDateTime << 32) | created.dwLowDateTime) / 1e7 - 11644473600
        # ProcessCommandLineInformation: a UNICODE_STRING followed by its text. Unreadable, it matches no marker.
        size = wintypes.ULONG(0)
        ntdll.NtQueryInformationProcess(handle, 60, None, 0, ctypes.byref(size))
        buffer = ctypes.create_string_buffer(size.value or 1)
        if not size.value or ntdll.NtQueryInformationProcess(handle, 60, buffer, size, ctypes.byref(size)) < 0:
            return started, ''
        length = ctypes.c_ushort.from_buffer(buffer).value
        address = ctypes.c_void_p.from_buffer(buffer, ctypes.sizeof(ctypes.c_void_p)).value
        return started, ctypes.wstring_at(address, length // 2)
    finally:
        kernel32.CloseHandle(handle)


def same_process(identity, marker):
    info = identity and process_info(identity.get('pid'))
    return bool(info and abs(info[0] - identity['startedAt']) < 2 and marker in info[1])


# Focus. A test client is driven through its dev tools, so its window must not take the desktop from whoever is using it.

def front_app():
    """The frontmost app as (pid, bundle id), or None where the system can't say."""
    if sys.platform != 'darwin':
        return None
    try:
        front = subprocess.run(['lsappinfo', 'front'], capture_output=True, text=True, timeout=5).stdout.strip()
        info = subprocess.run(['lsappinfo', 'info', '-only', 'pid', '-only', 'bundleid', front],
                              capture_output=True, text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return None
    pid, bundle = re.search(r'"pid"=(\d+)', info), re.search(r'"CFBundleIdentifier"="([^"]+)"', info)
    return (int(pid.group(1)), bundle.group(1) if bundle else None) if pid else None


def keep_focus_from(pid, started):
    """Until the game has started, hands the desktop back to the app it was taken from."""
    previous = front_app()
    while not started.wait(0.2):
        front = front_app()
        if not front:
            return
        if front[0] != pid:
            previous = front
        elif previous and previous[1]:
            subprocess.run(['open', '-b', previous[1]], capture_output=True)


class Game:
    """The JVM a supervisor launched, or one it adopted after the supervisor itself restarted."""

    def __init__(self, c, pid, started_at, artifact, child=None):
        self.c, self.pid, self.started_at, self.artifact, self.child = c, pid, started_at, artifact, child

    @property
    def marker(self):
        return f'-Dtoo_many_agents.devPluginId={self.c.plugin_id}'

    def identity(self):
        return {'pid': self.pid, 'startedAt': self.started_at, 'artifact': self.artifact}

    def exit_code(self):
        """None while running; the exit code, or 'unknown' for an adopted process."""
        if self.child:
            return self.child.poll()
        return None if same_process(self.identity(), self.marker) else 'unknown'

    def bridge(self, action, timeout=60, **fields):
        """POSTs a UI action to this exact game's authenticated local bridge."""
        bridge = GameClient(self.c.game_dir, timeout)
        if bridge.info.get('pid') != self.pid:
            raise ConnectionError('The game has not opened its local bridge yet.')
        try:
            return bridge.request('/v1/ui', {'action': action, **fields})
        except urllib.error.HTTPError as failure:
            try:
                detail = json.loads(failure.read()).get('error', '')
            except ValueError:
                detail = ''
            raise RuntimeError(f'The game refused {action}: {detail or failure.code}') from None

    def terminate(self):
        """SIGTERM, or on Windows an end without saving, for an explicit --force only, after re-checking identity."""
        if not same_process(self.identity(), self.marker):
            raise RuntimeError(f'Process {self.pid} is no longer this client\'s game; not signalling it.')
        os.kill(self.pid, signal.SIGTERM)


class Supervisor:
    def __init__(self, c):
        self.c = c
        self.status = {}
        self.game = None
        self.bb = None
        self.last_beat = 0
        self.stopping = False
        # Builds and installs block the main thread; a heartbeat thread keeps the status fresh meanwhile.
        self.lock = threading.RLock()
        self.beating = False
        # The artifact whose plugin waits for the game to install its BB, and when to look again.
        self.waiting_plugin = None
        self.plugin_check = 0

    # Status

    def publish(self, **changes):
        with self.lock:
            self._publish(changes)

    def _publish(self, changes):
        self.status.update(changes)
        self.status.update(protocol=1, client=self.c.id, target=self.c.target, pluginId=self.c.plugin_id, checkout=str(CHECKOUT),
                           gameDirectory=str(self.c.game_dir), supervisorPid=os.getpid(),
                           gamePid=self.game.pid if self.game else None,
                           game=self.game.identity() if self.game else None,
                           updatedAt=int(time.time() * 1000))
        write_json(self.c.status_file, self.status)
        self.last_beat = time.monotonic()

    def say(self, message, **changes):
        print(time.strftime('%H:%M:%S ') + message, flush=True)
        self.publish(message=message, **changes)

    def request_update(self, **changes):
        with self.lock:
            self._request_update(changes)

    def _request_update(self, changes):
        self.status['request'] = {**self.status['request'], **changes}
        self.publish()
        if self.status['request']['state'] in ('done', 'failed'):
            # Later requests replace status.request; waiters read their own result here.
            results = self.c.state_dir / 'results'
            write_json(results / f'{self.status["request"]["id"]}.json', self.status['request'])
            for old in sorted(results.glob('*.json'), key=lambda path: path.stat().st_mtime)[:-50]:
                old.unlink(missing_ok=True)

    # Building and installing

    def build_log(self):
        builds = self.c.state_dir / 'builds'
        builds.mkdir(parents=True, exist_ok=True)
        return builds / f'{time.strftime("%Y%m%d-%H%M%S")}-{uuid.uuid4().hex[:6]}.log'

    def build(self):
        log = self.build_log()
        if self.status.get('request'):
            self.request_update(state='building', log=str(log))
        self.say(f'Building this checkout for Minecraft {self.c.target}...', phase='building')
        artifact = artifacts.build(self.c.target, log,
                                   on_wait=lambda: self.say('Waiting for another build in this checkout...'),
                                   on_ready=lambda built: self.request_update(artifact=built['id']))
        for old in sorted(log.parent.glob('*.log'))[:-20]:
            old.unlink(missing_ok=True)
        return artifact

    def build_plugin(self):
        """The running game's artifact with the checkout's plugin, for reload --plugin."""
        if not self.game:
            raise RuntimeError('reload --plugin needs the game running; reload without it to start it.')
        log = self.build_log()
        if self.status.get('request'):
            self.request_update(state='building', log=str(log))
        self.say('Building the plugin only, keeping the game as it is...', phase='building')
        return artifacts.with_checkout_plugin(artifacts.load(self.status['running']['artifact']), log,
                                              on_wait=lambda: self.say('Waiting for another build in this checkout...'))

    def ensure_plugin(self, artifact):
        """Starts the artifact's BB and makes it run this client's plugin. Skips installing when it already does.
        Returns None, and leaves it to install_waiting_plugin, while the game hasn't installed that BB yet."""
        runtime = bbcli.runtime_folder(self.c.bb_home, Path(artifact['dir']) / artifact['jar'], artifact['launch']['java'])
        if not bbcli.installed(runtime):
            self.waiting_plugin = artifact
            return None
        self.waiting_plugin = None
        if not self.bb or self.bb.runtime != runtime:
            with self.lock:
                self.bb = bbcli.Bb(self.c.bb_home, runtime)
        if not self.bb.url:
            self.say('Starting BB...', phase='installing')
        self.bb.ensure()
        current = self.status.get('plugin') or {}
        if current.get('component') == artifact['components']['plugin']:
            row = self.bb.installed(self.c.plugin_id)
            if row and row['status'] == 'running' and Path(row['rootDir']).resolve() == Path(current['root']).resolve():
                return False
        self.say(f'Installing plugin {self.c.plugin_id}...', phase='installing')
        directory, sidecar = artifacts.stage_plugin(artifact, self.c.state_dir / 'plugins', self.c.plugin_id, self.c.id)
        try:
            self.bb.install(self.c.plugin_id, directory)
        except bbcli.UnknownOutcome:
            # BB may now run either directory; Java verifies the fingerprint before connecting.
            self.publish(plugin={**current, 'state': 'unknown'})
            raise
        setup = self.bb.setup_status(self.c.plugin_id) or {}
        self.publish(fingerprint=sidecar['fingerprint'],
                     plugin={'id': self.c.plugin_id, 'root': str(directory), 'fingerprint': sidecar['fingerprint'],
                             'component': artifact['components']['plugin'], 'artifact': artifact['id'],
                             'generation': setup.get('generation'), 'state': 'running'})
        # Keep the previous package too; BB may still be finishing with it.
        keep = {directory.name, Path(current.get('root', '')).name}
        for old in (self.c.state_dir / 'plugins').iterdir():
            if old.name not in keep and not old.name.startswith('.'):
                shutil.rmtree(old, ignore_errors=True)
        return True

    def install_waiting_plugin(self):
        """Installs the plugin the game's BB waited for, once the game has installed that BB."""
        artifact = self.waiting_plugin
        if artifact and bbcli.installed(bbcli.runtime_folder(self.c.bb_home, Path(artifact['dir']) / artifact['jar'],
                                                             artifact['launch']['java'])):
            # Restore the phase before ensure_plugin reports "installing". During startup only wait_ready
            # can tell tools/dev start that Minecraft has connected to the new plugin.
            phase = self.status['phase']
            self.ensure_plugin(artifact)
            self.say('Installed the development plugin.', phase=phase)

    def refresh_generation(self):
        setup = self.bb.setup_status(self.c.plugin_id)
        if setup and self.status.get('plugin'):
            self.publish(plugin={**self.status['plugin'], 'generation': setup.get('generation')})

    # The game

    def launch(self, artifact):
        foreign = self.foreign_game()
        if foreign:
            raise RuntimeError(f'Another Minecraft (pid {foreign}) is using {self.c.game_dir}. Close it first.')
        mods = self.c.game_dir / 'mods'
        mods.mkdir(parents=True, exist_ok=True)
        # Only ever replace our own JAR; other mods in the folder stay.
        for old in mods.glob('too-many-agents*.jar'):
            old.unlink()
        shutil.copyfile(Path(artifact['dir']) / artifact['jar'], mods / artifact['jar'])
        options = self.c.game_dir / 'options.txt'
        if self.c.test and not options.exists():
            version = artifacts.properties(self.c.target)['game']['data_version']
            options.write_text('\n'.join([f'version:{version}', *QUIET_OPTIONS]) + '\n')
        launch = artifact['launch']
        # The classpath goes in an argument file: AMD's Windows OpenGL driver crashes the game on a command line this long.
        classpath = self.c.state_dir / 'classpath.args'
        write_text(classpath, '-cp "' + os.pathsep.join(launch['classpath']).replace('\\', '\\\\') + '"\n')
        command = [launch['java'], '@' + launch['vmArgsFile'], '-Dfile.encoding=UTF-8', '@' + str(classpath),
                   f'-Dtoo_many_agents.devClient={self.c.id}', f'-Dtoo_many_agents.devPluginId={self.c.plugin_id}',
                   f'-Dtoo_many_agents.devWorld={str(self.c.test).lower()}', f'-Dtoo_many_agents.bbHome={self.c.bb_home}',
                   launch['mainClass'], '@' + launch['programArgsFile']]
        # Test clients are distinct players, so one can join another's world.
        if self.c.test:
            command += ['--username', self.c.id]
        env = {key: value for key, value in os.environ.items() if not key.startswith('BB_') and key != 'ELECTRON_RUN_AS_NODE'}
        log = self.c.state_dir / 'game.log'
        if log.exists():
            log.replace(self.c.state_dir / 'game.previous.log')
        started = threading.Event()
        if self.c.test:
            # 26.3's window opens without asking for the desktop. 1.21.1's can't be told, so focus is handed back.
            env['SDL_WINDOW_ACTIVATE_WHEN_SHOWN'] = '0'
        with log.open('w') as output:
            child = subprocess.Popen(command, cwd=self.c.game_dir, env=env, stdin=subprocess.DEVNULL,
                                     stdout=output, stderr=subprocess.STDOUT, **DETACHED)
        if self.c.test:
            threading.Thread(target=keep_focus_from, args=(child.pid, started), daemon=True).start()
        info = process_info(child.pid)
        self.game = Game(self.c, child.pid, info[0] if info else time.time(), artifact['id'], child)
        self.publish(running={'artifact': artifact['id'], 'builtAt': artifact['builtAt'], 'version': artifact['version'],
                              **artifact['components']}, ready=False)
        self.say(f'Started Minecraft (pid {child.pid}) from artifact {artifact["id"]}; waiting for it to be ready...',
                 phase='starting', launchedAt=int(time.time() * 1000))
        try:
            if self.wait_ready(log):
                return
        finally:
            started.set()
        self.say(f'Minecraft is running but not ready after {READY_TIMEOUT}s; check BB setup in its mod settings.',
                 phase='running')

    def wait_ready(self, log):
        deadline = time.monotonic() + READY_TIMEOUT
        while time.monotonic() < deadline:
            code = self.game.exit_code()
            if code is not None:
                self.game = None
                self.publish(ready=False)
                raise RuntimeError(f'Minecraft exited while starting (code {code}). Log: {log}')
            if self.waiting_plugin:
                self.install_waiting_plugin()
                # Nothing installs it until the player agrees in the game, or tries again after a failure there.
                setup = self.setup_state() if self.waiting_plugin else {}
                if setup.get('bbPhase') == 'CONSENT':
                    self.say('Minecraft is running. Its agents wait for the player to agree to their download.', phase='running')
                    return True
                if setup.get('bbAction') == 'UPDATE_MOD':
                    self.say(f'Minecraft is running. {setup["bbMessage"]}', phase='running')
                    self.waiting_plugin = None
                    return True
                if setup.get('bbPhase') == 'FAILED':
                    self.say(f'Minecraft is running, but its agent setup failed: {setup.get("bbMessage")} '
                             'Try again in its mod settings.', phase='running')
                    return True
            if self.probe():
                self.refresh_generation()
                self.say('Minecraft is ready.', phase='running')
                return True
            time.sleep(1)
        return False

    def setup_state(self):
        """The game's development status, with how its BB setup is going; empty until the game answers."""
        try:
            return self.game.bridge('development_status', timeout=5)
        except (OSError, ValueError, RuntimeError):
            return {}

    def probe(self):
        try:
            reply = self.game.bridge('development_status', timeout=5)
        except (OSError, ValueError, RuntimeError):
            return False
        self.publish(ready=bool(reply.get('ready')))
        return self.status['ready']

    def foreign_game(self):
        """PID of a live game that owns this directory's bridge but isn't ours (e.g. a Gradle run)."""
        try:
            info = json.loads((self.c.game_dir / 'too-many-agents/connection.json').read_text(encoding='utf-8'))
        except (OSError, ValueError):
            return None
        pid = info.get('pid')
        if self.game and pid == self.game.pid:
            return None
        found = process_info(pid)
        if not found or 'java' not in found[1].lower():
            return None
        if info.get('startedAt') and abs(found[0] - info['startedAt'] / 1000) > 2:
            return None
        return pid

    def stop_game(self, request_id, force=False):
        """Asks the game to save and quit, and waits for that exact process to exit."""
        game = self.game
        if game.exit_code() is not None:
            self.game = None
            return
        try:
            game.bridge('development_shutdown', request=request_id)
        except (OSError, ValueError, RuntimeError) as failure:
            if not force:
                raise RuntimeError(f'{failure}. The game is still running (pid {game.pid}); '
                                   'close it in game, or use tools/dev stop --force.') from None
            self.say(f'{failure}; {FORCE.format(pid=game.pid)} (--force).')
            game.terminate()
        self.say(f'Waiting for Minecraft (pid {game.pid}) to save and exit...', phase='stopping')
        deadline = time.monotonic() + EXIT_TIMEOUT
        while game.exit_code() is None:
            if time.monotonic() > deadline:
                # Its state is unknown; never escalate on our own.
                raise RuntimeError(f'Minecraft (pid {game.pid}) acknowledged shutdown but is still running after '
                                   f'{EXIT_TIMEOUT}s. Check it before stopping it yourself.')
            time.sleep(0.5)
        self.game = None
        self.publish(ready=False)

    # Requests

    def next_request(self):
        requests = self.c.state_dir / 'requests'
        for path in sorted(requests.glob('*.json'), key=lambda p: p.stat().st_mtime) if requests.is_dir() else []:
            try:
                data = json.loads(path.read_text())
                return {'id': data['id'], 'source': 'cli', 'action': data['action'], 'force': data.get('force', False),
                        'plugin': data.get('plugin', False)}
            except (ValueError, KeyError):
                print(f'Ignoring unreadable request {path.name}', flush=True)
            finally:
                path.unlink(missing_ok=True)
        try:
            data = json.loads((self.c.game_dir / 'too-many-agents/reload.request').read_text(encoding='utf-8'))
        except (OSError, ValueError):
            return None
        if data.get('id') and data['id'] != self.status.get('handledGameRequest'):
            with self.lock:
                self.status['handledGameRequest'] = data['id']
            return {'id': data['id'], 'source': 'game', 'action': 'reload'}
        return None

    def handle(self, request):
        self.publish(request={'id': request['id'], 'source': request['source'], 'action': request['action'],
                              'state': 'queued', 'change': None, 'error': '', 'log': '',
                              'requestedAt': int(time.time() * 1000)})
        try:
            if request['action'] == 'stop':
                self.request_update(state='applying')
                if self.game:
                    self.stop_game(request['id'], request.get('force'))
                self.stopping = True
            else:
                self.reload(request.get('plugin', False))
            self.request_update(state='done', finishedAt=int(time.time() * 1000))
        except Exception as failure:  # noqa: BLE001 - every failure is reported and leaves the game as it was
            phase = 'running' if self.game else 'failed'
            self.request_update(state='failed', error=str(failure), finishedAt=int(time.time() * 1000))
            self.say(f'{"Reload" if request["action"] == "reload" else "Stop"} failed: {failure}', phase=phase)

    def reload(self, plugin_only=False):
        artifact = self.build_plugin() if plugin_only else self.build()
        running = self.status.get('running') if self.game else None
        what = artifacts.change(running, artifact['components'])
        self.request_update(change=what, artifact=artifact['id'], state='applying')
        if self.game and what in ('game', 'both'):
            self.say(f'Restarting Minecraft for artifact {artifact["id"]} ({what} changed)...', phase='restarting')
            self.stop_game(self.status['request']['id'])
        plugin_changed = self.ensure_plugin(artifact)
        if not self.game:
            self.launch(artifact)
        else:
            self.publish(running={**self.status['running'], 'artifact': artifact['id'],
                                  'builtAt': artifact['builtAt'], 'plugin': artifact['components']['plugin']})
            if plugin_changed:
                if what == 'none':
                    self.request_update(change='plugin')
                self.say(f'Reloaded the plugin from artifact {artifact["id"]}; the game stayed open.', phase='running')
            else:
                self.say(f'Already running artifact {artifact["id"]}; nothing to reload.', phase='running')
        artifacts.prune(self.artifacts_in_use)

    def artifacts_in_use(self):
        import dev_server
        used = {dev_server.read_state().get('artifact')}
        for other in clients():
            status = read_status(client(other))
            used.update(filter(None, [(status.get(key) or {}).get('artifact') for key in ('running', 'plugin', 'game')]))
            request = status.get('request') or {}
            if request.get('state') in ('queued', 'building', 'applying') and request.get('artifact'):
                used.add(request['artifact'])
        return used

    # Lifecycle

    def heartbeat(self):
        while self.beating:
            time.sleep(1)
            # BB stays up for this client between games, such as while one restarts.
            with self.lock:
                if self.bb:
                    self.bb.claim()
            if self.beating and time.monotonic() - self.last_beat >= HEARTBEAT:
                self.publish()

    def check_exit(self):
        code = self.game.exit_code()
        if code is None:
            return
        self.game = None
        if code == 0:
            self.say('Minecraft closed; supervisor finished.', phase='exited', ready=False)
            self.stopping = True
        else:
            reports = sorted((self.c.game_dir / 'crash-reports').glob('*.txt'), key=lambda p: p.stat().st_mtime)
            recent = [str(path) for path in reports if path.stat().st_mtime * 1000 >= self.status.get('launchedAt', 0)]
            detail = f' Crash report: {recent[-1]}.' if recent else ''
            self.say(f'Minecraft exited unexpectedly (code {code}).{detail} Log: {self.c.state_dir / "game.log"}. '
                     'Fix and run tools/dev reload, or tools/dev stop.', phase='crashed', ready=False, exitCode=code)

    def run(self):
        self.c.state_dir.mkdir(parents=True, exist_ok=True)
        own = take_lock(self.c.state_dir / 'supervisor.lock', f'Client {self.c.id} already has a supervisor.')
        self.c.game_dir.mkdir(parents=True, exist_ok=True)
        directory = take_lock(self.c.game_dir / 'dev.lock', f'Another development session is using {self.c.game_dir}.', record=True)
        try:
            claim_target(self.c.game_dir, self.c.target, f'Client {self.c.id}')
        except ValueError as refused:
            directory.close()
            own.close()
            raise RuntimeError(str(refused)) from None
        # tools/dev agrees to the agent download for its own shared home, so its clients set up unattended.
        if self.c.bb_home == bbcli.DEV_HOME:
            bbcli.agree(bbcli.DEV_HOME)
        signal.signal(signal.SIGTERM, lambda *_: setattr(self, 'stopping', True))
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        # Requests sent to an earlier supervisor were never accepted.
        shutil.rmtree(self.c.state_dir / 'requests', ignore_errors=True)
        self.status = {key: value for key, value in read_status(self.c).items()
                       if key in ('running', 'plugin', 'fingerprint', 'handledGameRequest')}
        self.beating = True
        threading.Thread(target=self.heartbeat, name='heartbeat', daemon=True).start()
        try:
            previous = read_status(self.c).get('game')
            if previous and same_process(previous, f'-Dtoo_many_agents.devPluginId={self.c.plugin_id}'):
                self.game = Game(self.c, previous['pid'], previous['startedAt'], previous.get('artifact'))
                self.say(f'Reattached to running Minecraft (pid {self.game.pid}).', phase='running', request=None)
            else:
                with self.lock:
                    self.status.pop('running', None)
                # A reload request written before this start has already been answered or abandoned.
                try:
                    pending = json.loads((self.c.game_dir / 'too-many-agents/reload.request').read_text(encoding='utf-8'))
                    self.publish(handledGameRequest=pending.get('id'))
                except (OSError, ValueError):
                    pass
                self.say('Starting...', phase='starting',
                         request={'id': str(uuid.uuid4()), 'source': 'cli', 'action': 'start', 'state': 'queued',
                                  'change': None, 'error': '', 'log': '', 'requestedAt': int(time.time() * 1000)})
                try:
                    self.reload()
                    self.request_update(state='done', finishedAt=int(time.time() * 1000))
                except Exception as failure:  # noqa: BLE001
                    self.request_update(state='failed', error=str(failure), finishedAt=int(time.time() * 1000))
                    self.say(f'Start failed: {failure}', phase='failed')
                    return 1
            while not self.stopping:
                if self.game:
                    self.check_exit()
                if self.stopping:
                    break
                request = self.next_request()
                if request:
                    self.handle(request)
                    continue
                if self.game and self.waiting_plugin and time.monotonic() >= self.plugin_check:
                    self.plugin_check = time.monotonic() + 2
                    try:
                        self.install_waiting_plugin()
                    except Exception as failure:  # noqa: BLE001
                        self.say(f'Could not install the plugin: {failure}', phase='running')
                if self.game and time.monotonic() - self.last_beat >= HEARTBEAT:
                    self.probe()
                time.sleep(0.5)
            self.beating = False
            if self.game:
                self.say(f'Supervisor stopped; Minecraft (pid {self.game.pid}) keeps running. '
                         'tools/dev start reattaches.', phase='detached')
            elif self.status.get('phase') != 'exited':
                self.say('Stopped.', phase='stopped')
            return 0
        finally:
            self.beating = False
            with self.lock:
                if self.bb:
                    self.bb.release()
            directory.close()
            own.close()


# Command line

def supervisor_alive(c):
    return locked(c.state_dir / 'supervisor.lock')


def summary(c):
    status = read_status(c)
    alive = supervisor_alive(c)
    game = status.get('game')
    phase = status.get('phase', 'never started')
    try:
        game_alive = bool(game and same_process(game, f'-Dtoo_many_agents.devPluginId={c.plugin_id}'))
        process_error = ''
    except (OSError, ValueError) as failure:
        # A sandboxed caller can read a successful request but cannot always inspect host processes.
        # Keep that outcome; process-control paths still require their own identity check.
        game_alive, process_error = None, str(failure)
    if not alive and phase not in ('never started', 'stopped', 'exited', 'failed', 'detached'):
        # A supervisor that died left its last phase behind. With no game either, nothing is running.
        phase = 'exited' if game_alive is False else phase + ' (supervisor gone)'
    return {**status, 'client': c.id, 'target': c.target, 'pluginId': c.plugin_id, 'gameDirectory': str(c.game_dir),
            'stateDirectory': str(c.state_dir), 'supervisorAlive': alive, 'phase': phase,
            'gameAlive': game_alive, 'processCheckError': process_error}


def show(row):
    game = f'pid {row["gamePid"]}' if row.get('gameAlive') else '-'
    artifact = (row.get('running') or {}).get('artifact', '-')
    return f'{row["client"]:<16} {row["target"]:<8} {row["phase"]:<20} {game:<12} {artifact:<12} {row["gameDirectory"]}'


def wait(c, until, supervisor=None, quiet=False):
    """Follows status messages until `until(status)` holds or the supervisor goes away."""
    last = None
    while True:
        gone = supervisor.poll() is not None if supervisor else not supervisor_alive(c)
        status = read_status(c)
        current = supervisor is None or status.get('supervisorPid') == supervisor.pid
        if current and status.get('message') != last:
            last = status.get('message')
            if last and not quiet:
                print('[dev] ' + last, file=sys.stderr, flush=True)
        if current and until(status):
            return status
        if gone:
            if supervisor and not quiet:
                tail = (c.state_dir / 'supervisor.log').read_text(encoding='utf-8', errors='replace').strip().splitlines()[-3:]
                print('\n'.join('[dev] ' + line for line in tail), file=sys.stderr, flush=True)
            return None
        time.sleep(0.5)


def send(c, action, force=False, plugin=False):
    request_id = str(uuid.uuid4())
    write_json(c.state_dir / 'requests' / f'{time.time_ns()}-{request_id}.json',
               {'id': request_id, 'action': action, 'force': force, 'plugin': plugin})
    return request_id


def request_result(c, request_id):
    try:
        return json.loads((c.state_dir / 'results' / f'{request_id}.json').read_text())
    except (OSError, ValueError):
        return None


def finished(c, request_id):
    return lambda status: request_result(c, request_id) is not None


def command_start(c, args):
    if supervisor_alive(c):
        status = read_status(c)
        if status.get('phase') in ('crashed', 'failed'):
            return command_request(c, args, 'reload')
        raise RuntimeError(f'Client {c.id} is already running ({status.get("phase")}). Use tools/dev reload {c.id}.')
    if locked(c.game_dir / 'dev.lock', record=True):
        raise RuntimeError(f'Another development session is using {c.game_dir}.')
    if args.home:
        claim_home(c, args.home)
    c.state_dir.mkdir(parents=True, exist_ok=True)
    log = (c.state_dir / 'supervisor.log').open('a')
    supervisor = subprocess.Popen([sys.executable, '-u', str(Path(__file__).resolve()), 'supervise', c.id, '--target', c.target],
                                  cwd=ROOT, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                                  **DETACHED)
    if not args.json:
        print(f'[dev] Supervisor for {c.id} (Minecraft {c.target}) started (pid {supervisor.pid}); log {c.state_dir / "supervisor.log"}',
              file=sys.stderr, flush=True)
    if args.no_wait:
        return 0
    status = wait(c, lambda s: s.get('supervisorPid') == supervisor.pid and
                  s.get('phase') in ('running', 'crashed', 'failed', 'exited'), supervisor, args.json)
    return result(c, args, status is not None and status.get('phase') == 'running')


def command_request(c, args, action):
    if not supervisor_alive(c):
        if action == 'stop':
            return stop_without_supervisor(c, args)
        raise RuntimeError(f'Client {c.id} has no supervisor. Start it with tools/dev start {c.id}.')
    request_id = send(c, action, getattr(args, 'force', False), getattr(args, 'plugin', False))
    if args.no_wait:
        return result(c, args, True)
    wait(c, finished(c, request_id), quiet=args.json)
    outcome = request_result(c, request_id)
    if action == 'stop' and outcome:
        # The supervisor exits after a stop; let it publish its final state.
        deadline = time.monotonic() + 10
        while supervisor_alive(c) and time.monotonic() < deadline:
            time.sleep(0.2)
    return result(c, args, bool(outcome and outcome['state'] == 'done'), outcome)


def stop_without_supervisor(c, args):
    """The supervisor is gone but its game may not be: shut that game down directly."""
    status = read_status(c)
    if not status.get('game') or not same_process(status['game'], f'-Dtoo_many_agents.devPluginId={c.plugin_id}'):
        return result(c, args, True)
    supervisor = Supervisor(c)
    own = take_lock(c.state_dir / 'supervisor.lock', f'Client {c.id} already has a supervisor.')
    try:
        supervisor.status = status
        game = status['game']
        supervisor.game = Game(c, game['pid'], game['startedAt'], game.get('artifact'))
        request_id = str(uuid.uuid4())
        supervisor.status['request'] = {'id': request_id, 'source': 'cli', 'action': 'stop', 'state': 'applying',
                                        'change': None, 'error': '', 'log': '', 'requestedAt': int(time.time() * 1000)}
        supervisor.publish()
        supervisor.beating = True
        threading.Thread(target=supervisor.heartbeat, name='heartbeat', daemon=True).start()
        try:
            supervisor.stop_game(request_id, args.force)
        except RuntimeError as failure:
            supervisor.request_update(state='failed', error=str(failure))
            raise
        supervisor.request_update(state='done')
        supervisor.beating = False
        supervisor.say('Stopped.', phase='stopped')
    finally:
        supervisor.beating = False
        own.close()
    return result(c, args, True)


def command_dispose(c, args):
    message = f'Stop client {c.id} first (tools/dev stop {c.id}).'
    with take_lock(c.state_dir / 'supervisor.lock', message), \
            take_lock(c.game_dir / 'dev.lock', message, record=True):
        if summary(c)['gameAlive'] is not False:
            raise RuntimeError(message)
        # Without a runtime no BB ever ran for this client, so there is no plugin to remove.
        runtime = bbcli.newest_runtime(c.bb_home)
        bb = bbcli.Bb(c.bb_home, runtime) if runtime else None
        removed = False
        try:
            if bb:
                bb.ensure()
                removed = bb.remove(c.plugin_id)
        finally:
            if bb:
                bb.release()
        shutil.rmtree(c.state_dir / 'plugins', ignore_errors=True)
        c.status_file.unlink(missing_ok=True)
    message = (f'Removed BB plugin {c.plugin_id}.' if removed else f'BB had no plugin {c.plugin_id}.') + \
        f' Game directory kept: {c.game_dir}'
    if args.json:
        print(json.dumps({'client': c.id, 'pluginId': c.plugin_id, 'pluginRemoved': removed, 'gameDirectory': str(c.game_dir)}))
    else:
        print(message)
    return 0


def result(c, args, ok, request=None):
    row = summary(c)
    if request:
        row['request'] = request
    if args.json:
        print(json.dumps(row, indent=2))
    else:
        request = row.get('request') or {}
        print(show(row))
        if request.get('error'):
            print('error: ' + request['error'])
        if request.get('log'):
            print('build log: ' + request['log'])
    return 0 if ok else 1


COMMANDS = ('start', 'list', 'status', 'reload', 'stop', 'dispose', 'targets', 'supervise')


def main(argv):
    if argv[:1] == ['server']:
        import dev_server
        return dev_server.main(argv[1:])
    if not argv or argv[0] not in COMMANDS and argv[0] not in ('-h', '--help'):
        argv = ['start', *argv]
    parser = argparse.ArgumentParser(prog='tools/dev', description='Run named development clients of this checkout.')
    commands = parser.add_subparsers(dest='command', required=True)
    for name, about in [('start', 'build, start BB, install the plugin and start a client (default)'),
                        ('list', 'list clients of this checkout'), ('status', 'show one client'),
                        ('reload', 'build and apply changes: none, plugin only, game restart, or both'),
                        ('stop', 'save, quit and stop the supervisor'),
                        ('dispose', "remove a stopped client's BB plugin and staged packages; keeps worlds"),
                        ('targets', 'list the Minecraft versions this checkout builds'),
                        ('supervise', None)]:
        sub = commands.add_parser(name, **({'help': about} if about else {}))
        if name not in ('list', 'targets'):
            sub.add_argument('id', nargs='?', help='client id (default play, or test with --test)')
            sub.add_argument('--test', action='store_true', help='the guarded test client in run/')
            sub.add_argument('--target', help="Minecraft version of a new client, such as 26.3 (default: the primary "
                                              "target); a client's first game fixes it")
        sub.add_argument('--json', action='store_true')
        if name in ('start', 'reload', 'stop'):
            sub.add_argument('--no-wait', action='store_true')
        if name == 'start':
            sub.add_argument('--home', help="a new test client's own folder for BB, its downloads and consent, instead of "
                                            "run/dev/bb, which tools/dev agrees to downloads for; this one asks as a player's game does")
        if name == 'reload':
            sub.add_argument('--plugin', action='store_true',
                             help="rebuild and reinstall only the plugin, without compiling Java; the game keeps running as it is")
        if name == 'stop':
            sub.add_argument('--force', action='store_true', help=(
                'end the verified game process, without saving, if it will not quit' if sys.platform == 'win32'
                else 'SIGTERM the verified game process if it will not quit'))
    args = parser.parse_args(argv)
    if args.command == 'targets':
        names, primary = artifacts.targets(), artifacts.primary_target()
        print(json.dumps({'targets': names, 'primary': primary}, indent=2) if args.json
              else '\n'.join(name + (' (primary)' if name == primary else '') for name in names))
        return 0
    if args.command == 'list':
        rows = [summary(client(name)) for name in clients()]
        print(json.dumps(rows, indent=2) if args.json else '\n'.join(map(show, rows)) or 'No clients yet. Run tools/dev start.')
        return 0
    if args.test and args.id not in (None, 'test'):
        raise ValueError('--test names the client test; pass either --test or an id.')
    c = client(args.id or ('test' if args.test else 'play'), args.target)
    if args.command == 'supervise':
        try:
            return Supervisor(c).run()
        except RuntimeError as failure:
            print('error: ' + str(failure), flush=True)
            return 1
    if args.command == 'status':
        return result(c, args, True)
    if args.command == 'start':
        return command_start(c, args)
    if args.command == 'dispose':
        return command_dispose(c, args)
    return command_request(c, args, args.command)


def run():
    utf8_output()
    try:
        sys.exit(main(sys.argv[1:]))
    except (RuntimeError, ValueError, OSError) as error:
        print('[dev] ' + str(error), file=sys.stderr, flush=True)
        sys.exit(1)
    except KeyboardInterrupt:
        print('\n[dev] Stopped waiting; the supervisor keeps running. tools/dev status shows progress.', file=sys.stderr)
        sys.exit(130)


if __name__ == '__main__':
    run()
