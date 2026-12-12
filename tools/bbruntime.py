"""The agent runtime the mod installs: Node.js and the pinned bb-app package, run by our supervisor.

bb-runtime/ pins everything: package.json and package-lock.json name bb-app and its dependencies,
platforms.json names Node.js's archives with their sizes and checksums. The mod JAR carries only these
pins; the game downloads Node.js from nodejs.org and installs BB from npm once the player agrees
(BbRuntime.java).

  build/bb-runtime-jar/       what the JAR carries: the pins, our supervisor and runtime.json
  build/bb-runtime/<platform> this computer's runtime, assembled for build steps that use BB's own CLI
"""
import hashlib
import json
import os
from pathlib import Path
import platform as host
import shutil
import subprocess
import sys
import tarfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PINS = ROOT / 'bb-runtime'
BUILD = ROOT / 'build'
WORK = BUILD / 'bb-runtime'
# What a runtime is made from. Any change makes a new runtime id, which players' games install beside the old one.
SOURCES = ['package.json', 'package-lock.json', 'platforms.json', 'supervisor.ts']


def pins():
    return json.loads((PINS / 'platforms.json').read_text())


def host_platform():
    system = {'Darwin': 'macos', 'Linux': 'linux', 'Windows': 'windows'}.get(host.system())
    cpu = {'arm64': 'arm64', 'aarch64': 'arm64', 'x86_64': 'x64', 'amd64': 'x64'}.get(host.machine().lower())
    name = f'{system}-{cpu}'
    if name not in pins()['platforms']:
        raise RuntimeError(f'Too Many Agents has no agent runtime for this computer ({host.system()} {host.machine()}).')
    return name


def bb_version():
    return json.loads((PINS / 'package.json').read_text())['dependencies']['bb-app']


def runtime_id():
    """The folder name a runtime installs under: BB's version and a digest of everything it is made from."""
    digest = hashlib.sha256()
    for name in SOURCES:
        digest.update((PINS / name).read_bytes())
    return f'{bb_version()}-{digest.hexdigest()[:12]}'


def package():
    """Writes what the mod JAR carries into build/bb-runtime-jar. Returns that folder."""
    for name, row in json.loads((PINS / 'package-lock.json').read_text())['packages'].items():
        if not name or row.get('inBundle'):
            continue  # The root, or files covered by the containing package's integrity.
        if not row.get('resolved', '').startswith('https://registry.npmjs.org/') or not row.get('integrity', '').startswith('sha512-'):
            raise RuntimeError(f'{name} needs an npm registry URL and SHA-512 integrity in bb-runtime/package-lock.json.')
    output = BUILD / 'bb-runtime-jar'
    shutil.rmtree(output, ignore_errors=True)
    output.mkdir(parents=True)
    for name in ('package.json', 'package-lock.json', 'supervisor.ts'):
        shutil.copyfile(PINS / name, output / name)
    pinned = pins()
    manifest = {'id': runtime_id(), 'bb': bb_version(), 'node': {'version': pinned['node'], 'platforms': pinned['platforms']}}
    (output / 'runtime.json').write_text(json.dumps(manifest, indent=2) + '\n', newline='\n')
    return output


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
    """Only Node's binary; the build needs nothing else of its release."""
    root = archive.name.removesuffix('.tar.gz').removesuffix('.zip')
    name = 'node.exe' if pin['os'] == 'win32' else 'node'
    if archive.suffix == '.zip':
        with zipfile.ZipFile(archive) as source:
            (directory / name).write_bytes(source.read(f'{root}/node.exe'))
    else:
        with tarfile.open(archive) as source:
            (directory / name).write_bytes(source.extractfile(f'{root}/bin/node').read())
        (directory / name).chmod(0o755)


def assemble():
    """This computer's runtime folder for build steps, built again when its pins change."""
    name = host_platform()
    pinned = pins()
    pin = pinned['platforms'][name]
    directory, stamp = WORK / name, WORK / f'{name}.stamp'
    fingerprint = runtime_id() + hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    if directory.is_dir() and stamp.is_file() and stamp.read_text() == fingerprint:
        return directory
    stamp.unlink(missing_ok=True)
    shutil.rmtree(directory, ignore_errors=True)
    directory.mkdir(parents=True)
    for file in ('package.json', 'package-lock.json'):
        shutil.copyfile(PINS / file, directory / file)
    done = subprocess.run([_npm(), 'ci', '--omit=dev', '--ignore-scripts', '--no-audit', '--no-fund'], cwd=directory,
                          capture_output=True, encoding='utf-8', errors='replace')
    if done.returncode != 0:
        raise RuntimeError('npm could not install BB: ' + (done.stderr.strip().splitlines() or ['unknown error'])[-1])
    _extract_node(_node_archive(pin, pinned['node']), pin, directory)
    if not (directory / 'node_modules/bb-app/dist/bb.js').is_file():
        raise RuntimeError('The installed bb-app package has no dist/bb.js.')
    stamp.write_text(fingerprint)
    return directory


def host_cli():
    """The pinned BB's own CLI, for build steps that need no server."""
    directory = assemble()
    node = 'node.exe' if sys.platform == 'win32' else 'node'
    return [str(directory / node), str(directory / 'node_modules/bb-app/dist/bb.js')]


if __name__ == '__main__':
    try:
        print(package())
    except (RuntimeError, OSError) as failure:
        sys.exit(f'{failure}')
