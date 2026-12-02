"""The BB the mod bundles: Node, the pinned bb-app package and our supervisor, assembled per platform.

bb-runtime/ pins everything: package.json and package-lock.json name bb-app and its dependencies,
platforms.json names Node's archives and their checksums. Nothing is compiled, so any machine can
assemble any platform's runtime.

  build/bb-runtime/<platform>/  an assembled runtime, also what builds use as the BB CLI
  build/bb-runtime-jar/         every platform's runtime, as the one mod JAR carries them:
    common.zip                  the files all platforms share, which is most of BB
    <platform>.zip              the rest of each platform's runtime, chiefly Node
    runtime.json                what the JAR says about them
"""
import base64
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
INPUTS = [PINS / 'package.json', PINS / 'package-lock.json', PINS / 'platforms.json', PINS / 'supervisor.ts',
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


def _executables(directory, pin):
    """The runtime's executable files, as an install on macOS or Linux marks them: what each package's archive marks
    executable, the commands its package.json names, and Node. They are read from the archives npm installed from, not
    from the files, since Windows keeps no file modes and a runtime built there must still run everywhere."""
    npm_cache = subprocess.run([_npm(), 'config', 'get', 'cache'], capture_output=True, encoding='utf-8', check=True)
    content = Path(npm_cache.stdout.strip()) / '_cacache/content-v2'
    found = {node_name(pin)} if pin['os'] != 'win32' else set()
    for place, package in json.loads((directory / 'package-lock.json').read_text(encoding='utf-8'))['packages'].items():
        if not place or not (directory / place).is_dir():
            continue
        # A bundled package has no integrity of its own: it came in its parent's archive.
        if 'integrity' in package:
            algorithm, digest = package['integrity'].split()[0].split('-', 1)
            digest = base64.b64decode(digest).hex()
            with tarfile.open(content / algorithm / digest[:2] / digest[2:4] / digest[4:]) as archive:
                found.update(f'{place}/{member.name.split("/", 1)[1]}' for member in archive
                             if member.isfile() and member.mode & stat.S_IXUSR)
        found.update(f'{place}/{command}' for command in package.get('bin', {}).values())
    if pin['os'] == 'darwin':
        found.add(f'node_modules/node-pty/prebuilds/darwin-{pin["cpu"]}/spawn-helper')
    return sorted(path for path in found if (directory / path).is_file())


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
    for file in ('package.json', 'package-lock.json', 'supervisor.ts'):
        shutil.copyfile(PINS / file, directory / file)
    # Scripts are skipped: every native module ships prebuilt, and nothing may compile or download here.
    command = [_npm(), 'ci', '--omit=dev', '--ignore-scripts', '--no-audit', '--no-fund',
               f'--os={pin["os"]}', f'--cpu={pin["cpu"]}']
    if pin['os'] == 'linux':
        command.append('--libc=glibc')
    done = subprocess.run(command, cwd=directory, capture_output=True, encoding='utf-8', errors='replace')
    if done.returncode != 0:
        raise RuntimeError('npm could not install BB: ' + (done.stderr.strip().splitlines() or ['unknown error'])[-1])
    # npm links packages' commands into .bin folders: symlinks, which go below, but on Windows script files.
    for commands in [path for path in (directory / 'node_modules').rglob('.bin') if path.is_dir()]:
        shutil.rmtree(commands)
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
    (WORK / f'{name}.executables.json').write_text(json.dumps(_executables(directory, pin)))
    stamp.write_text(fingerprint)
    return directory


def _zip(path, directory, names):
    pending = path.with_name(path.name + '.part')
    with zipfile.ZipFile(pending, 'w', zipfile.ZIP_DEFLATED) as output:
        for name in names:
            # A fixed date keeps the archive, and so the runtime's id, the same for the same files, and so does a
            # fixed system: Python records Windows' on Windows and Unix's elsewhere.
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.compress_type = zipfile.ZIP_DEFLATED
            output.writestr(info, (directory / name).read_bytes())
    digest = hashlib.sha256(pending.read_bytes()).hexdigest()
    pending.replace(path)
    return digest


def package():
    """Writes every platform's runtime for the mod JAR into build/bb-runtime-jar. Returns that folder."""
    pinned = pins()
    output, manifest = BUILD / 'bb-runtime-jar', BUILD / 'bb-runtime-jar/runtime.json'
    directories = {name: assemble(name) for name in pinned['platforms']}
    source = {name: (WORK / f'{name}.stamp').read_text() for name in directories}
    if manifest.is_file() and json.loads(manifest.read_text()).get('source') == source:
        return output
    shutil.rmtree(output, ignore_errors=True)
    output.mkdir(parents=True)

    executables = {name: json.loads((WORK / f'{name}.executables.json').read_text()) for name in directories}

    def files(directory, executable):
        # Whether a file is executable counts too, so a shared file is executable on every platform or none.
        return {path.relative_to(directory).as_posix(): (hashlib.sha256(path.read_bytes()).digest(), path.relative_to(directory).as_posix() in executable)
                for path in directory.rglob('*') if path.is_file()}
    contents = {name: files(directory, set(executables[name])) for name, directory in directories.items()}
    first, *others = contents.values()
    common = sorted(name for name, content in first.items() if all(other.get(name) == content for other in others))
    some = next(iter(directories.values()))
    common_digest = _zip(output / 'common.zip', some, common)
    platforms = {}
    for name, directory in directories.items():
        own = sorted(set(contents[name]) - set(common))
        digest = hashlib.sha256((common_digest + _zip(output / f'{name}.zip', directory, own)).encode()).hexdigest()
        platforms[name] = {
            'id': f'{bb_version()}-{digest[:12]}', 'label': pinned['platforms'][name]['label'],
            # Zip readers drop Unix permissions, so whoever extracts the archives restores these.
            'executables': executables[name],
        }
    manifest.write_text(json.dumps({'platforms': platforms, 'source': source}, indent=2) + '\n', newline='\n')
    return output


def host_cli():
    """The pinned BB's own CLI, for build steps that need no server."""
    directory = assemble()
    pin = pins()['platforms'][host_platform()]
    return [str(directory / node_name(pin)), str(directory / 'node_modules/bb-app/dist/bb.js')]


if __name__ == '__main__':
    try:
        print(package())
    except (RuntimeError, OSError) as failure:
        sys.exit(f'{failure}')
