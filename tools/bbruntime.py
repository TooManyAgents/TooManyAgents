"""The BB the mod bundles: Node, the pinned bb-app package and our supervisor, assembled per platform.

bb-runtime/ pins everything: package.json and package-lock.json name bb-app and its dependencies,
platforms.json names Node's archives and their checksums. Nothing is compiled, so any machine can
assemble any platform's runtime.

  build/bb-runtime/<platform>/     the assembled runtime, also what builds use as the BB CLI
  build/bb-runtime-<platform>.zip  the same files, as the mod JAR carries them
  build/bb-runtime-<platform>.json what the JAR says about that archive
"""
import hashlib
import json
import os
from pathlib import Path
import platform as host
import shutil
import stat
import subprocess
import sys
import tarfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PINS = ROOT / 'bb-runtime'
BUILD = ROOT / 'build'
WORK = BUILD / 'bb-runtime'
# Everything an assembled runtime is made from.
INPUTS = [PINS / 'package.json', PINS / 'package-lock.json', PINS / 'platforms.json', PINS / 'supervisor.mjs',
          Path(__file__).resolve()]


def pins():
    return json.loads((PINS / 'platforms.json').read_text())


def host_platform():
    system = {'Darwin': 'macos', 'Linux': 'linux', 'Windows': 'windows'}.get(host.system())
    cpu = {'arm64': 'arm64', 'aarch64': 'arm64', 'x86_64': 'x64', 'amd64': 'x64'}.get(host.machine().lower())
    name = f'{system}-{cpu}'
    if name not in pins()['platforms']:
        raise RuntimeError(f'Too Many Agents bundles no BB for this computer ({host.system()} {host.machine()}).')
    return name


def bb_version():
    return json.loads((PINS / 'package.json').read_text())['dependencies']['bb-app']


def node_name(pin):
    return 'node.exe' if pin['os'] == 'win32' else 'node'


def _npm():
    npm = os.environ.get('TOO_MANY_AGENTS_NPM') or shutil.which('npm')
    if not npm:
        raise RuntimeError('Assembling BB requires Node.js and npm. Add npm to PATH or set TOO_MANY_AGENTS_NPM.')
    return npm


def _node_archive(pin, version):
    """Node's own release archive, downloaded once and checked against its pinned checksum every time."""
    cache = WORK / 'cache' / pin['archive']
    if not cache.is_file():
        cache.parent.mkdir(parents=True, exist_ok=True)
        pending = cache.with_name(cache.name + '.part')
        with urllib.request.urlopen(f'https://nodejs.org/dist/v{version}/{pin["archive"]}', timeout=120) as reply, \
                pending.open('wb') as output:
            shutil.copyfileobj(reply, output)
        pending.replace(cache)
    if hashlib.sha256(cache.read_bytes()).hexdigest() != pin['sha256']:
        cache.unlink()
        raise RuntimeError(f'{pin["archive"]} does not match its checksum in bb-runtime/platforms.json.')
    return cache


def _extract_node(archive, pin, directory):
    """Only Node's binary and its licence; the rest of its release is npm and headers."""
    root = archive.name.removesuffix('.tar.gz').removesuffix('.zip')
    wanted = {f'{root}/node.exe' if pin['os'] == 'win32' else f'{root}/bin/node': node_name(pin),
              f'{root}/LICENSE': 'NODE-LICENSE'}
    if archive.suffix == '.zip':
        with zipfile.ZipFile(archive) as source:
            for member, name in wanted.items():
                (directory / name).write_bytes(source.read(member))
    else:
        with tarfile.open(archive) as source:
            for member, name in wanted.items():
                (directory / name).write_bytes(source.extractfile(member).read())
    if pin['os'] != 'win32':
        (directory / 'node').chmod(0o755)


def _foreign(path, pin):
    """Whether a file is another platform's prebuilt binary, which this runtime never loads."""
    parts = path.parts
    if 'prebuilds' in parts and parts.index('prebuilds') + 1 < len(parts):
        return parts[parts.index('prebuilds') + 1].removesuffix('.node') != f'{pin["os"]}-{pin["cpu"]}'
    if 'conpty' in parts and 'third_party' in parts:
        return f'win10-{pin["cpu"]}' not in parts or pin['os'] != 'win32'
    return False


def _fingerprint(name):
    digest = hashlib.sha256(name.encode())
    for path in INPUTS:
        digest.update(path.read_bytes())
    return digest.hexdigest()


def assemble(name=None):
    """The runtime folder for a platform, built if its pins changed."""
    name = name or host_platform()
    pinned = pins()
    if name not in pinned['platforms']:
        raise RuntimeError(f'Unknown platform {name}. Choose one of: {", ".join(pinned["platforms"])}.')
    pin = pinned['platforms'][name]
    directory, stamp = WORK / name, WORK / f'{name}.stamp'
    fingerprint = _fingerprint(name)
    if directory.is_dir() and stamp.is_file() and stamp.read_text() == fingerprint:
        return directory
    stamp.unlink(missing_ok=True)
    shutil.rmtree(directory, ignore_errors=True)
    directory.mkdir(parents=True)
    for file in ('package.json', 'package-lock.json', 'supervisor.mjs'):
        shutil.copyfile(PINS / file, directory / file)
    # Scripts are skipped: every native module ships prebuilt, and nothing may compile or download here.
    command = [_npm(), 'ci', '--omit=dev', '--ignore-scripts', '--no-audit', '--no-fund',
               f'--os={pin["os"]}', f'--cpu={pin["cpu"]}']
    if pin['os'] == 'linux':
        command.append('--libc=glibc')
    done = subprocess.run(command, cwd=directory, capture_output=True, text=True)
    if done.returncode != 0:
        raise RuntimeError('npm could not install BB: ' + (done.stderr.strip().splitlines() or ['unknown error'])[-1])
    shutil.rmtree(directory / 'node_modules/.bin', ignore_errors=True)
    for path in sorted((directory / 'node_modules').rglob('*'), reverse=True):
        if path.is_symlink() or path.is_file() and _foreign(path.relative_to(directory), pin):
            path.unlink()
        elif path.is_dir() and not any(path.iterdir()):
            path.rmdir()
    if pin['os'] == 'darwin':
        # node-pty's install script would do this; terminals in BB fail without it.
        helper = directory / f'node_modules/node-pty/prebuilds/darwin-{pin["cpu"]}/spawn-helper'
        helper.chmod(0o755)
    _extract_node(_node_archive(pin, pinned['node']), pin, directory)
    if not (directory / 'node_modules/bb-app/dist/bb-app.js').is_file():
        raise RuntimeError('The installed bb-app package has no dist/bb-app.js.')
    stamp.write_text(fingerprint)
    return directory


def package(name=None):
    """Writes the archive and its description for the mod JAR. Returns the archive's path."""
    name = name or host_platform()
    directory = assemble(name)
    pinned = pins()
    archive, manifest = BUILD / f'bb-runtime-{name}.zip', BUILD / f'bb-runtime-{name}.json'
    stamp = WORK / f'{name}.stamp'
    if archive.is_file() and manifest.is_file() and json.loads(manifest.read_text()).get('source') == stamp.read_text():
        return archive
    files = sorted(path for path in directory.rglob('*') if path.is_file())
    pending = archive.with_name(archive.name + '.part')
    with zipfile.ZipFile(pending, 'w', zipfile.ZIP_DEFLATED) as output:
        for path in files:
            # A fixed date keeps the archive, and so the runtime's id, the same for the same files.
            info = zipfile.ZipInfo(path.relative_to(directory).as_posix(), (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            output.writestr(info, path.read_bytes())
    digest = hashlib.sha256(pending.read_bytes()).hexdigest()
    pending.replace(archive)
    # Zip readers drop Unix permissions, so whoever extracts the archive restores these.
    executables = [path.relative_to(directory).as_posix() for path in files if path.stat().st_mode & stat.S_IXUSR]
    manifest.write_text(json.dumps({
        'id': f'{bb_version()}-{digest[:12]}', 'platform': name, 'label': pinned['platforms'][name]['label'],
        'executables': executables, 'source': stamp.read_text(),
    }, indent=2) + '\n')
    return archive


def host_cli():
    """The pinned BB's own CLI, for build steps that need no server."""
    directory = assemble()
    pin = pins()['platforms'][host_platform()]
    return [str(directory / node_name(pin)), str(directory / 'node_modules/bb-app/dist/bb.js')]


if __name__ == '__main__':
    try:
        print(package(sys.argv[1] if len(sys.argv) > 1 else None))
    except (RuntimeError, OSError) as failure:
        sys.exit(f'{failure}')
