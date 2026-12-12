"""The mod's own BB as development clients use it, and the plugin instances they own in it.

Test clients share one BB per checkout, in run/dev/bb, apart from the BB of the player's own game in
~/.too-many-agents. The game installs the agent runtime its JAR pins into that home (BbRuntime.java),
and tools run BB from it, started by that runtime's supervisor exactly as the game starts it.
"""
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import filelock  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
DEV_HOME = ROOT / 'run/dev/bb'
RUNTIME_ENTRY = 'too_many_agents/bb-runtime'


def build_environment():
    env = dict(os.environ)
    # Finder does not inherit the terminal's Homebrew/user PATH.
    if sys.platform == 'darwin':
        env['PATH'] = os.pathsep.join([env.get('PATH', ''), '/opt/homebrew/bin',
                                     '/usr/local/bin', str(Path.home() / '.local/bin')])
    return env


def clean_environment():
    """A launcher may run inside a BB thread. Its context must not reach this BB or its CLI."""
    return {key: value for key, value in build_environment().items()
            if not key.startswith('BB_') and key != 'ELECTRON_RUN_AS_NODE'}


def runtime_environment():
    """As the game runs the pinned Node.js: without the user's own Node.js, npm or BB settings (BbRuntime.isolate)."""
    return {key: value for key, value in clean_environment().items()
            if not key.upper().startswith(('NODE_', 'NPM_', 'BB_', 'COREPACK_'))}


class UnknownOutcome(RuntimeError):
    """BB may or may not have applied a change. Never retry it automatically."""


def own(plugin_id):
    if not plugin_id.startswith('tma-dev-'):
        raise RuntimeError(f'Refusing to manage plugin {plugin_id}; development clients only own tma-dev-* plugins.')


def agree(home):
    """Records the agent runtime download as agreed for a home, as the game's own prompt does (Downloads.agree).
    Clients starting at once each write a file of their own and move it into place."""
    consent = Path(home) / 'consent'
    consent.mkdir(parents=True, exist_ok=True)
    if (consent / 'agents').is_file():
        return
    handle, pending = tempfile.mkstemp(dir=consent, prefix='agents', suffix='.part')
    try:
        with os.fdopen(handle, 'w') as output:
            output.write(time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()) + '\n')
        os.replace(pending, consent / 'agents')
    finally:
        Path(pending).unlink(missing_ok=True)


_JVM_PLATFORMS = {}


def jvm_platform(java):
    """The platform a Java runs as, named as BbRuntime names it: on Apple silicon an Intel Java runs under Rosetta,
    whatever this Python is, and installs a runtime of its own."""
    if java not in _JVM_PLATFORMS:
        shown = subprocess.run([java, '-XshowSettings:properties', '-version'], capture_output=True, encoding='utf-8',
                               errors='replace', timeout=60).stderr
        found = dict(re.findall(r'^\s*(os\.name|os\.arch) = (.*)$', shown, re.MULTILINE))
        name, arch = found.get('os.name', '').lower(), found.get('os.arch', '').lower()
        system = 'macos' if name.startswith('mac') else 'windows' if name.startswith('windows') else 'linux' if name == 'linux' else None
        cpu = {'aarch64': 'arm64', 'arm64': 'arm64', 'amd64': 'x64', 'x86_64': 'x64'}.get(arch)
        if not system or not cpu:
            raise RuntimeError(f'Too Many Agents has no agent runtime for this Java ({name} {arch}).')
        _JVM_PLATFORMS[java] = f'{system}-{cpu}'
    return _JVM_PLATFORMS[java]


def runtime_folder(home, jar, java):
    """Where the game, on this Java, installs the runtime a JAR pins, whether or not it has yet."""
    with zipfile.ZipFile(jar) as archive:
        manifest = json.loads(archive.read(f'{RUNTIME_ENTRY}/runtime.json'))
    return Path(home) / 'components/bb' / f'{manifest["id"]}-{jvm_platform(java)}'


def installed(runtime):
    """Whether the runtime is whole and current. Only the game may change the shared runtime pin."""
    runtime = Path(runtime)
    try:
        current = json.loads((runtime.parents[1] / 'agents.json').read_text())['pins']
        if not runtime.name.startswith(current + '-'):
            return False
    except (OSError, ValueError, KeyError, TypeError):
        pass  # Before the game's first successful install there may be no record yet.
    binary = node(runtime)
    npm = binary.parent / 'node_modules/npm' if sys.platform == 'win32' else binary.parent.parent / 'lib/node_modules/npm'
    return (binary.is_file() and (npm / 'bin/npm-cli.js').is_file() and (runtime / 'supervisor.ts').is_file()
            and all((runtime / 'node_modules/bb-app/dist' / name).is_file() for name in ('bb-app.js', 'bb.js')))


def node(runtime):
    """The Node.js release a runtime runs on, which its runtime.json names."""
    runtime = Path(runtime)
    try:
        release = json.loads((runtime / 'runtime.json').read_text())['node']
    except (OSError, ValueError, KeyError):
        return runtime / 'missing-node'
    folder = runtime.parents[1] / 'node' / release
    return folder / 'node.exe' if sys.platform == 'win32' else folder / 'bin/node'


def newest_runtime(home):
    """The runtime a game installed in this home most recently, or None. Any platform's runs here, natively or not."""
    found = [path for path in (Path(home) / 'components/bb').iterdir()
             if not path.name.startswith('extract-') and installed(path)] if (Path(home) / 'components/bb').is_dir() else []
    return max(found, key=lambda path: path.stat().st_mtime) if found else None


class Bb:
    """One home's BB, run from one extracted runtime."""

    def __init__(self, home, runtime):
        self.home, self.runtime = Path(home), Path(runtime)
        self.lease = self.home / 'server/games' / f'tools-{os.getpid()}'
        self.url = self.daemon = None

    def claim(self):
        """Keeps BB running while this tool needs it; BB stops soon after its last claim goes stale."""
        self.lease.parent.mkdir(parents=True, exist_ok=True)
        self.lease.write_text(str(time.time()))

    def release(self):
        self.lease.unlink(missing_ok=True)

    def _node(self, *args, env=None, timeout=60):
        return subprocess.run([str(node(self.runtime)), *args], cwd=self.runtime, env={**runtime_environment(), **(env or {})},
                              stdin=subprocess.DEVNULL, capture_output=True, encoding='utf-8', errors='replace', timeout=timeout)

    def ensure(self):
        """Starts BB if it isn't running. Returns its address."""
        self.claim()
        # The game takes the same lock, a record lock, so only one of us starts BB.
        with (self.home / 'server/ensure.lock').open('a') as lock:
            filelock.lock(lock, wait=True, record=True)
            done = self._node('supervisor.ts', 'ensure', str(self.home), self.lease.name, timeout=150)
        try:
            reply = json.loads(done.stdout.strip().splitlines()[-1])
        except (ValueError, IndexError):
            raise RuntimeError(f'The BB supervisor gave no answer: {done.stderr.strip()[-300:]}') from None
        if reply.get('error'):
            raise RuntimeError(reply['error'])
        self.url, self.daemon = reply['url'], reply['daemon']
        return self.url

    def cli_environment(self):
        """What points BB's CLI at this BB once it runs. Without all three, the CLI reads the settings in
        ~/.bb and talks to a BB the user installed."""
        return {'BB_SERVER_URL': self.url, 'BB_HOST_DAEMON_PORT': str(self.daemon),
                'BB_DATA_DIR': str(self.home / 'bb-data')}

    def run(self, *args, timeout=60):
        """Runs BB's CLI against this BB, which must be running, and returns its JSON."""
        try:
            done = self._node('node_modules/bb-app/dist/bb.js', *args, '--json', env=self.cli_environment(), timeout=timeout)
        except subprocess.TimeoutExpired:
            raise UnknownOutcome(f"BB did not finish 'bb {' '.join(args[:3])}' in {timeout}s; check BB before retrying.") from None
        if done.returncode != 0:
            detail = (done.stderr or done.stdout).strip().splitlines()
            raise RuntimeError(f"'bb {' '.join(args[:3])}' failed: {detail[-1] if detail else 'exit ' + str(done.returncode)}")
        return json.loads(done.stdout or '{}')

    def installed(self, plugin_id):
        return next((row for row in self.run('plugin', 'list')['plugins'] if row['id'] == plugin_id), None)

    def install(self, plugin_id, directory):
        """Points our plugin instance at an immutable staged directory and waits until it runs there."""
        own(plugin_id)
        directory = Path(directory).resolve()
        current = self.installed(plugin_id)
        try:
            if current and Path(current['rootDir']).resolve() == directory:
                if current['status'] != 'running':
                    self.run('plugin', 'reload', plugin_id)
            else:
                self.run('plugin', 'install', f'path:{directory}', '--yes', timeout=180)
            # A path move preserves a disabled plugin's state.
            self.run('plugin', 'enable', plugin_id)
        except RuntimeError as failure:
            raise UnknownOutcome(f'{failure}. Inspect {plugin_id} in BB, then reload this client to retry.') from None
        deadline = time.monotonic() + 30
        while True:
            row = self.installed(plugin_id)
            if row and Path(row['rootDir']).resolve() == directory and row['status'] == 'running':
                return row
            if time.monotonic() > deadline:
                state = 'missing' if not row else f"{row['status']} at {row['rootDir']}"
                raise UnknownOutcome(f'BB did not confirm {plugin_id} running from {directory} ({state}).')
            time.sleep(0.5)

    def remove(self, plugin_id):
        own(plugin_id)
        if self.installed(plugin_id):
            self.run('plugin', 'remove', plugin_id)
            return True
        return False

    def setup_status(self, plugin_id):
        """The plugin's own setup report, or None while BB isn't running it."""
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(f'{self.url}/api/v1/plugins/{plugin_id}/http/v1/setup', timeout=5) as response:
                return json.loads(response.read())
        except (OSError, ValueError):
            return None


def main(argv):
    """tools/bb: BB's CLI against this checkout's development BB, starting it if needed."""
    runtime = newest_runtime(DEV_HOME)
    if not runtime:
        raise RuntimeError('This checkout has no development BB yet. Start a client first (tools/dev start alpha), which installs it.')
    bb = Bb(DEV_HOME, runtime)
    try:
        bb.ensure()
        # The caller's own folder and terminal, so file arguments and output work as with any bb.
        return subprocess.run([str(node(runtime)), str(runtime / 'node_modules/bb-app/dist/bb.js'), *argv],
                              env={**runtime_environment(), **bb.cli_environment()}).returncode
    finally:
        bb.release()

