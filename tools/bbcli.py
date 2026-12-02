"""The mod's own BB as development clients use it, and the plugin instances they own in it.

Test clients share one BB per checkout, in run/dev/bb, apart from the BB of the player's own game in
~/.too-many-agents. A BB runs from the runtime the mod JAR carries, started by that runtime's
supervisor exactly as the game starts it.
"""
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import urllib.request
import uuid
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bbruntime  # noqa: E402
import filelock  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
DEV_HOME = ROOT / 'run/dev/bb'
RUNTIME_ENTRY = 'too_many_agents/bb-runtime'
NODE = 'node.exe' if sys.platform == 'win32' else 'node'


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


class UnknownOutcome(RuntimeError):
    """BB may or may not have applied a change. Never retry it automatically."""


def own(plugin_id):
    if not plugin_id.startswith('tma-dev-'):
        raise RuntimeError(f'Refusing to manage plugin {plugin_id}; development clients only own tma-dev-* plugins.')


def extract_runtime(home, jar):
    """This computer's BB runtime from the JAR, in the folder the game itself would extract it to."""
    platform = bbruntime.host_platform()
    with zipfile.ZipFile(jar) as archive:
        manifest = json.loads(archive.read(f'{RUNTIME_ENTRY}/runtime.json'))['platforms'][platform]
        target = Path(home) / 'runtime' / manifest['id']
        if target.is_dir():
            return target
        target.parent.mkdir(parents=True, exist_ok=True)
        pending = target.parent / f'extract-{uuid.uuid4().hex}'
        try:
            for part in ('common', platform):
                with zipfile.ZipFile(io.BytesIO(archive.read(f'{RUNTIME_ENTRY}/{part}.zip'))) as runtime:
                    runtime.extractall(pending)
            # Zip readers drop Unix permissions.
            for name in manifest['executables']:
                (pending / name).chmod(0o755)
            try:
                pending.rename(target)
            except OSError:
                if not target.is_dir():
                    raise
        finally:
            shutil.rmtree(pending, ignore_errors=True)
    return target


def newest_runtime(home):
    """A runtime some game or tool already extracted for this home, or None."""
    found = [path for path in (Path(home) / 'runtime').glob('*')
             if (path / 'supervisor.ts').is_file() and not path.name.startswith('extract-')]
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
        return subprocess.run([str(self.runtime / NODE), *args], cwd=self.runtime, env={**clean_environment(), **(env or {})},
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
        raise RuntimeError('This checkout has no development BB yet. Start a client first (tools/dev start alpha).')
    bb = Bb(DEV_HOME, runtime)
    try:
        bb.ensure()
        # The caller's own folder and terminal, so file arguments and output work as with any bb.
        return subprocess.run([str(runtime / NODE), str(runtime / 'node_modules/bb-app/dist/bb.js'), *argv],
                              env={**clean_environment(), **bb.cli_environment()}).returncode
    finally:
        bb.release()

