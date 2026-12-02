"""Checkout builds frozen into immutable artifacts, one target at a time, and which components differ between two of them.

An artifact is run/dev/artifacts/<id>/: one target's packaged mod JAR, its launch files, the plugin
staging script and manifest.json. Running clients only reference artifact files, so later
builds in the checkout never change what a running or restarting client uses.
"""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import tomllib
import uuid
import zipfile

from bbcli import build_environment
import filelock

ROOT = Path(__file__).resolve().parents[1]
DEV = ROOT / 'run/dev'
ARTIFACTS = DEV / 'artifacts'
LIBS = DEV / 'libs'
# Everything the JAR and its bundled plugin are built from.
SOURCES = ['src', 'bb-plugin', 'bb-runtime', 'build.gradle.kts', 'stonecutter.gradle.kts', 'stonecutter.properties.toml',
           'settings.gradle.kts', 'gradle.properties', 'gradle', 'tools/build', 'tools/package-plugin', 'tools/bbruntime.py',
           'tools/bbcli.py']
# What the bundled plugin alone is built from.
PLUGIN_SOURCES = ['bb-plugin', 'bb-runtime', 'tools/package-plugin', 'tools/bbruntime.py', 'tools/bbcli.py']
PLUGIN_ENTRY = 'too_many_agents/bb-plugin.zip'
CONTRACT_ENTRY = 'too_many_agents/surface/tools.json'
KEEP = 3
# Builds and game directories from before targets existed are this version's.
LEGACY_TARGET = '1.21.1'


def build_command():
    """tools/build as a command. Windows can't run a shell script itself; Git for Windows' sh can. Git Bash has it on
    PATH, but PowerShell and cmd only have git, two folders from it. Its bin/sh.exe, unlike usr/bin/sh.exe, also puts
    the commands tools/build uses on PATH."""
    if sys.platform != 'win32':
        return [str(ROOT / 'tools/build')]
    found = shutil.which('sh')
    git = shutil.which('git')
    for prefix in Path(git).resolve().parents[1:3] if not found and git else []:
        if (prefix / 'bin/sh.exe').is_file():
            found = str(prefix / 'bin/sh.exe')
            break
    if not found:
        raise RuntimeError("Building on Windows needs Git for Windows' sh. Install Git for Windows, or run this from Git Bash.")
    return [found, str(ROOT / 'tools/build')]


def targets():
    """The Minecraft versions this checkout builds, such as 1.21.1, from settings.gradle.kts."""
    found = re.search(r'^\s*versions\(([^)]*)\)', (ROOT / 'settings.gradle.kts').read_text(encoding='utf-8'), re.M)
    return re.findall(r'"([^"]+)"', found.group(1))


def primary_target():
    """The target src/ is committed as written for, and new clients' default."""
    return re.search(r'vcsVersion = "([^"]+)"', (ROOT / 'settings.gradle.kts').read_text(encoding='utf-8')).group(1)


def target(name=None):
    name = name or primary_target()
    if name not in targets():
        raise ValueError(f'Unknown target {name!r}; this checkout builds {", ".join(targets())}.')
    return name


def properties(name):
    """A target's section of stonecutter.properties.toml."""
    return tomllib.loads((ROOT / 'stonecutter.properties.toml').read_text(encoding='utf-8'))[name]


def build_directory(name):
    return ROOT / 'versions' / name / 'build'


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def source_fingerprint(name, sources=SOURCES):
    names = subprocess.run(['git', 'ls-files', '-z', '-c', '-o', '--exclude-standard', '--', *sources],
                           cwd=ROOT, capture_output=True, check=True).stdout.split(b'\0')
    digest = hashlib.sha256(name.encode() + b'\n')
    for entry in sorted(set(filter(None, names))):
        path = ROOT / os.fsdecode(entry)
        digest.update(entry + b'\0' + (sha256(path.read_bytes()).encode() if path.is_file() else b'-') + b'\n')
    return digest.hexdigest()


def change(running, built):
    """What a client must replace to move from one component set to another."""
    if running is None:
        return 'both'
    game, plugin = running['game'] != built['game'], running['plugin'] != built['plugin']
    # Java and the plugin share the physical tool contract; replace them together.
    if running['contract'] != built['contract'] or (game and plugin):
        return 'both'
    return 'game' if game else 'plugin' if plugin else 'none'


def load(artifact_id):
    manifest = json.loads((ARTIFACTS / artifact_id / 'manifest.json').read_text())
    manifest['dir'] = str(ARTIFACTS / artifact_id)
    return manifest


def artifacts():
    found = []
    for path in ARTIFACTS.glob('*/manifest.json'):
        try:
            found.append(load(path.parent.name))
        except (OSError, ValueError):
            continue
    return sorted(found, key=lambda artifact: artifact['builtAt'], reverse=True)


@contextlib.contextmanager
def build_lock(on_wait=None):
    """Serializes everything that writes or deletes artifacts and frozen JARs in this checkout."""
    DEV.mkdir(parents=True, exist_ok=True)
    with (DEV / 'build.lock').open('a') as lock:
        try:
            filelock.lock(lock)
        except BlockingIOError:
            if on_wait:
                on_wait()
            filelock.lock(lock, wait=True)
        yield


def build(name, log_path, on_wait=None, on_ready=None):
    """Returns the artifact for the checkout's current sources of one target, building it if needed.

    Builds are serialized per checkout. Sources are fingerprinted before and after; an
    artifact is only frozen if nothing changed while Gradle ran. on_ready pins the
    selected artifact in client status before pruning can acquire the lock.
    """
    with build_lock(on_wait):
        before = source_fingerprint(name)
        # A wiped Gradle cache leaves an artifact's dependency JARs missing; rebuild to restore them.
        reused = next((artifact for artifact in artifacts() if artifact['source'] == before and
                       all(Path(entry).exists() for entry in artifact['launch']['classpath'])), None)
        if reused:
            Path(log_path).write_text(f'Sources unchanged since artifact {reused["id"]}; no build needed.\n')
            if on_ready:
                on_ready(reused)
            return reused
        with open(log_path, 'w') as log:
            done = subprocess.run([*build_command(), f':{name}:build', f':{name}:devLaunch', '--console=plain'],
                                  cwd=ROOT, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
        if done.returncode != 0:
            raise RuntimeError(f'Build failed: {failure_summary(log_path)}')
        if source_fingerprint(name) != before:
            raise RuntimeError('Sources changed during the build; reload again once edits settle.')
        artifact = freeze(json.loads((build_directory(name) / 'dev/launch.json').read_text(encoding='utf-8')), name, before)
        with open(log_path, 'a') as log:
            log.write(f'\nFrozen artifact {artifact["id"]}\n')
        if on_ready:
            on_ready(artifact)
        return artifact


def with_checkout_plugin(artifact, log_path, on_wait=None):
    """The artifact with this checkout's plugin in place of its own, packaged without compiling Java, so a plugin
    change can reach a running game while the Java doesn't build. The game reads the tool contract: it must not change."""
    with build_lock(on_wait):
        before = source_fingerprint('plugin', PLUGIN_SOURCES)
        with open(log_path, 'w') as log:
            done = subprocess.run([*build_command(), ':packageBbRuntime', ':packageBbPlugin', '--console=plain'],
                                  cwd=ROOT, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT)
        if done.returncode != 0:
            raise RuntimeError(f'Plugin build failed: {failure_summary(log_path)}')
        if source_fingerprint('plugin', PLUGIN_SOURCES) != before:
            raise RuntimeError('Plugin sources changed during the build; reload again once edits settle.')
        bundle = (ROOT / 'build/bb-plugin.zip').read_bytes()
    with zipfile.ZipFile(io.BytesIO(bundle)) as archive:
        contract = archive.read('surface/tools.json')
    if sha256(contract) != artifact['components']['contract']:
        raise RuntimeError('The tool contract (bb-plugin/surface/tools.json) changed, and the game reads it: reload without --plugin.')
    return {**artifact, 'components': {**artifact['components'], 'plugin': sha256(bundle)}, 'pluginBundle': bundle}


def failure_summary(log_path):
    lines = Path(log_path).read_text(errors='replace').splitlines()
    for marker in ('error:', 'What went wrong:', 'FAILED'):
        for index, line in enumerate(lines):
            if marker in line:
                return ' '.join(part.strip() for part in lines[index:index + 2] if part.strip())[:300]
    return 'see the build log'


def _freeze_jar(path):
    """Content-addressed copy of a JAR from the checkout's build directory."""
    data = path.read_bytes()
    target = LIBS / f'{sha256(data)[:16]}-{path.name}'
    if not target.is_file():
        LIBS.mkdir(parents=True, exist_ok=True)
        temporary = LIBS / f'.{uuid.uuid4().hex}'
        temporary.write_bytes(data)
        temporary.replace(target)
    return target


def _paths_under(folder):
    """Paths under a folder in a launch file. On Windows they are written with backslashes, doubled in Gradle's argument
    files, where a backslash escapes, and single in its plain lists."""
    forms = sorted({folder.as_posix(), str(folder), str(folder).replace('\\', '\\\\')}, key=len, reverse=True)
    return re.compile('(?:' + '|'.join(map(re.escape, forms)) + r')[/\\][^\s"\':=,;]+')


def _unescaped(written):
    """A path as a launch file wrote it, and how to write another path the same way."""
    if '\\\\' in written:
        return written.replace('\\\\', '\\'), lambda path: path.replace('\\', '\\\\')
    return written, lambda path: path


def _build_files(launch, build):
    """Files under the target's build/ the launch reads, directly or through other launch files."""
    pending = [launch['vmArgsFile'], launch['programArgsFile'],
               *(entry for entry in launch['classpath'] if Path(entry).is_relative_to(build))]
    found = set()
    while pending:
        path = pending.pop()
        if path not in found:
            found.add(path)
            if not path.endswith('.jar'):
                pending += [_unescaped(written)[0] for written in _paths_under(build).findall(Path(path).read_text())]
    return {path: sha256(Path(path).read_bytes()) for path in sorted(found)}


def freeze(launch, name, source):
    build = build_directory(name)
    jar_bytes = Path(launch['jar']).read_bytes()
    with zipfile.ZipFile(launch['jar']) as archive:
        entries = {info.filename: archive.read(info) for info in archive.infolist() if not info.is_dir()}
    if PLUGIN_ENTRY not in entries or CONTRACT_ENTRY not in entries:
        raise RuntimeError('The built JAR has no bundled plugin or tool contract.')
    for entry in launch['classpath'] + launch['server']['classpath']:
        path = Path(entry)
        if path.is_relative_to(build) and path.suffix != '.jar' or \
                path.is_relative_to(ROOT) and not path.is_relative_to(build) and not path.is_relative_to(ROOT / '.gradle-user'):
            raise RuntimeError(f'Unexpected checkout file on the packaged classpath: {path}')

    # Fingerprints use content and stable original paths, never the artifact's own paths.
    files = _build_files(launch, build)
    game = hashlib.sha256()
    for entry in sorted(entries):
        if entry != PLUGIN_ENTRY:
            game.update(entry.encode() + b'\0' + sha256(entries[entry]).encode() + b'\n')
    game.update(json.dumps([launch['java'], launch['mainClass'], launch['classpath'], files], sort_keys=True).encode())
    components = {'game': game.hexdigest(), 'plugin': sha256(entries[PLUGIN_ENTRY]),
                  'contract': sha256(entries[CONTRACT_ENTRY])}
    # The development server's launch is part of the artifact but not of what clients compare.
    server = sha256(json.dumps([launch['server']['mainClass'], launch['server']['classpath'],
                                _build_files(launch['server'], build)], sort_keys=True).encode())
    artifact_id = sha256((sha256(jar_bytes) + components['game'] + server).encode())[:12]
    final = ARTIFACTS / artifact_id
    if (final / 'manifest.json').is_file():
        return load(artifact_id)

    # Gradle rewrites the target's build/ in place. Point the launch at copies inside the artifact instead.
    pending = ARTIFACTS / f'.tmp-{uuid.uuid4().hex}'
    (pending / 'launch').mkdir(parents=True)
    copies = {}

    def rewritten(match):
        original, written = _unescaped(match.group(0))
        return written(frozen(original))

    def frozen(original):
        if original.endswith('.jar'):
            return str(_freeze_jar(Path(original)))
        if original not in copies:
            file_name = Path(original).name
            copies[original] = str(final / 'launch' / file_name)
            text = _paths_under(build).sub(rewritten, Path(original).read_text())
            (pending / 'launch' / file_name).write_text(text)
        return copies[original]

    jar_name = Path(launch['jar']).name
    (pending / jar_name).write_bytes(jar_bytes)
    shutil.copyfile(ROOT / 'bb-plugin/stage-development.mjs', pending / 'stage-development.mjs')
    def run(description):
        return {'java': launch['java'], 'mainClass': description['mainClass'],
                'classpath': [frozen(entry) if Path(entry).is_relative_to(build) else entry for entry in description['classpath']],
                'vmArgsFile': frozen(description['vmArgsFile']), 'programArgsFile': frozen(description['programArgsFile'])}

    manifest = {
        'id': artifact_id, 'target': name, 'version': launch['version'], 'builtAt': int(time.time() * 1000), 'source': source,
        'jar': jar_name, 'components': components, 'launch': run(launch), 'server': run(launch['server']),
    }
    (pending / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    try:
        pending.rename(final)
    except OSError:
        # Another client froze the same build first.
        shutil.rmtree(pending)
    return load(artifact_id)


def plugin_bundle(artifact):
    if 'pluginBundle' in artifact:
        return artifact['pluginBundle']
    with zipfile.ZipFile(Path(artifact['dir']) / artifact['jar']) as archive:
        return archive.read(PLUGIN_ENTRY)


def stage_plugin(artifact, directory, plugin_id, client_id):
    """Extracts the artifact's plugin as this client's own instance in an immutable directory."""
    directory.mkdir(parents=True, exist_ok=True)
    pending = directory / f'.stage-{uuid.uuid4().hex}'
    try:
        with zipfile.ZipFile(io.BytesIO(plugin_bundle(artifact))) as archive:
            for info in archive.infolist():
                target = (pending / info.filename).resolve()
                if not target.is_relative_to(pending.resolve()):
                    raise RuntimeError(f'Invalid bundled plugin path {info.filename}')
            archive.extractall(pending)
        env = build_environment()
        node = env.get('TOO_MANY_AGENTS_NODE') or shutil.which('node', path=env.get('PATH'))
        if not node:
            raise RuntimeError('Staging the plugin requires Node.js. Add node to PATH or set TOO_MANY_AGENTS_NODE.')
        done = subprocess.run([node, str(Path(artifact['dir']) / 'stage-development.mjs'), str(pending), plugin_id, client_id],
                              env=env, capture_output=True, encoding='utf-8', errors='replace', timeout=120)
        if done.returncode != 0:
            raise RuntimeError('Plugin staging failed: ' + (done.stderr.strip().splitlines() or ['unknown error'])[-1])
        sidecar = json.loads(done.stdout)
        if sidecar.get('pluginId') != plugin_id or not sidecar.get('fingerprint'):
            raise RuntimeError('Plugin staging returned unexpected metadata.')
        final = directory / sidecar['fingerprint'][:16]
        if final.is_dir():
            shutil.rmtree(pending)
        else:
            pending.rename(final)
        return final, sidecar
    finally:
        if pending.exists():
            shutil.rmtree(pending)


def prune(in_use):
    """Removes artifacts no client uses, keeping the newest few per target, then unreferenced frozen JARs.

    `in_use` is called under the build lock, so no freeze or client pin can race the deletion.
    """
    with build_lock():
        _prune(in_use())


def _prune(keep_ids):
    known = artifacts()
    keep = set(keep_ids)
    for name in {artifact.get('target', LEGACY_TARGET) for artifact in known}:
        keep |= {artifact['id'] for artifact in [artifact for artifact in known if artifact.get('target', LEGACY_TARGET) == name][:KEEP]}
    for artifact in known:
        if artifact['id'] not in keep:
            shutil.rmtree(artifact['dir'], ignore_errors=True)
    used = set()
    for path in ARTIFACTS.glob('*/manifest.json'):
        manifest = json.loads(path.read_text())
        used.update(manifest['launch']['classpath'], manifest['server']['classpath'])
        for launch_file in (path.parent / 'launch').iterdir():
            used.update(_unescaped(written)[0] for written in _paths_under(LIBS).findall(launch_file.read_text()))
    for path in LIBS.glob('*.jar'):
        if str(path) not in used:
            path.unlink(missing_ok=True)
