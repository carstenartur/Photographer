"""Verify the reactor tarball before handoff and publish the exact bytes with npm OIDC."""
import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tarfile
from urllib.error import HTTPError
from urllib.request import urlopen

NAME = '@carstenhammer/cr3-decoder'
ARTIFACT = Path('target/npm-release/package.tgz')


def verify(path, version, expected):
    if not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+', version):
        raise ValueError('Expected a stable reactor version')
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError('Unexpected npm artifact digest')
    with tarfile.open(path, 'r:gz') as archive:
        manifest = json.load(archive.extractfile('package/package.json'))
    if (manifest.get('name') != NAME or manifest.get('version') != version
            or manifest.get('private') is not False or 'scripts' in manifest):
        raise ValueError('Unexpected npm manifest')
    return 'sha512-' + base64.b64encode(hashlib.sha512(data).digest()).decode()


def stage(checkout, root, version):
    target = checkout / 'cr3-browser/target'
    pack = json.loads((target / 'pack.json').read_text())
    path = target / ('carstenhammer-cr3-decoder-' + version + '.tgz')
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if verify(path, version, digest) != pack['integrity']:
        raise ValueError('npm pack integrity mismatch')
    dest = root / ARTIFACT
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(path.read_bytes())
    return digest


def publish(path, tag, digest):
    version = tag.removeprefix('v')
    integrity = verify(path, version, digest)
    try:
        with urlopen('https://registry.npmjs.org/' + NAME.replace('/', '%2F') + '/' + version,
                     timeout=30) as response:
            previous = json.load(response)
    except HTTPError as error:
        if error.code != 404:
            raise
    else:
        if previous['dist']['integrity'] != integrity:
            raise ValueError('npm version already has different content')
        print('Identical package already published')
        return
    subprocess.run(['npm', 'publish', str(path.resolve()), '--access', 'public', '--tag', 'latest',
                    '--provenance', '--ignore-scripts', '--registry=https://registry.npmjs.org/'], check=True)


if __name__ == '__main__':
    publish(ARTIFACT, *sys.argv[1:])
