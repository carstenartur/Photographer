#!/usr/bin/env python3
"""Install a verified stable Fiji site archive into a checked-out gh-pages branch."""

import argparse
import filecmp
import gzip
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from time import monotonic, sleep
from urllib.error import URLError
from urllib.parse import quote
from urllib.request import Request, urlopen
from http.client import HTTPException
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from build_cr3_fiji_site import COLOR_EXAMPLE, INSTALL_ARCHIVE, LIBRARIES, PLUGIN, SITE_ARCHIVE, current_payloads, zip_files

ARTIFACTS = {f'jars/cr3-{suffix}.jar': f'cr3-{suffix}' for suffix in LIBRARIES}
ARTIFACTS[PLUGIN] = 'cr3-imagej'
VERSION = re.compile(r'(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)')
STAMP = re.compile(r'[0-9]{14}')
MARKER = 'version.txt'


def tagged_source(root, tag):
    """Accept a released main commit or its Maven-generated version-only child."""
    import release_handoff as release

    version = tag.removeprefix('v')
    if tag != 'v' + version or not VERSION.fullmatch(version):
        raise ValueError('Expected a stable release tag')
    sha = release.git(root, 'rev-parse', '--verify', f'refs/tags/{tag}^{{commit}}')
    if release.version_at(root, sha) != version:
        raise ValueError('Tag and Maven version differ')
    main = 'refs/remotes/origin/main'
    ancestry = subprocess.run(['git', 'merge-base', '--is-ancestor', sha, main], cwd=root)
    if ancestry.returncode == 0:
        return sha
    if ancestry.returncode != 1:
        ancestry.check_returncode()
    source = release.git(root, 'show', '-s', '--format=%P', sha)
    if not re.fullmatch('[0-9a-f]{40}', source):
        raise ValueError('A Maven release commit must have one parent')
    release.git(root, 'merge-base', '--is-ancestor', source, main)
    members = release.reactor_members(root, source)
    snapshot = release.version_at(root, source)
    if not snapshot.endswith('-SNAPSHOT'):
        raise ValueError('Expected a snapshot source for the Maven release')
    for line in release.git(root, 'diff', '--name-status', '--no-renames', source, sha).splitlines():
        status, path = line.split('\t', 1)
        if status != 'M' or path not in members:
            raise ValueError('Release contains a change outside its reactor POMs: ' + path)
        expected = release.projected_pom(root, source, path, snapshot, version, tag)
        actual = release.git(root, 'show', sha + ':' + path)
        options = dict(strip_text=True, with_comments=True)
        if ET.canonicalize(expected, **options) != ET.canonicalize(actual, **options):
            raise ValueError('Unexpected Maven release model: ' + path)
    return sha


def database_history(site):
    with gzip.open(site / 'db.xml.gz') as stream:
        db = ET.parse(stream)
    if db.getroot().tag != 'pluginRecords' or db.findall('update-site') or db.findall('disabled-update-site'):
        raise ValueError('Hosted database must contain only the CR3 update records')
    result = {}
    for plugin in db.findall('plugin'):
        for entry in [plugin.find('version'), *plugin.findall('previous-version')]:
            filename = entry.get('filename', plugin.get('filename'))
            stamp = entry.get('timestamp', '')
            digest = entry.get('checksum', '')
            if filename not in ARTIFACTS or not STAMP.fullmatch(stamp) or not re.fullmatch('[a-f0-9]{40}', digest):
                raise ValueError('Invalid Fiji update history')
            key = filename + '-' + stamp
            if not (site / key).is_file() or key in result:
                raise ValueError('Missing or duplicate timestamped Fiji history: ' + key)
            result[key] = digest
    return result


def previous_archive(site, archive):
    """Extract only updater records and immutable payloads, including initial preview history."""
    current_payloads(site, ARTIFACTS)
    files = {name: site / name for name in database_history(site)}
    zip_files(archive, {**files, 'db.xml.gz': site / 'db.xml.gz'})


def install(archive, tag, checkout):
    version = tag.removeprefix('v')
    if tag != 'v' + version or not VERSION.fullmatch(version):
        raise ValueError('Expected a stable release tag vX.Y.Z')
    destination = checkout / 'fiji' / 'cr3'
    if any(p.is_symlink() for p in (destination.parent, destination)):
        raise ValueError('Refusing a symbolic link in the hosted site path')
    if destination.exists() and any(p.is_symlink() for p in destination.rglob('*')):
        raise ValueError('Refusing a symbolic link inside the hosted site')
    with tempfile.TemporaryDirectory() as temp:
        site = Path(temp)
        with ZipFile(archive) as zipfile:
            names = zipfile.namelist()
            if len(names) != len(set(names)) or 'db.xml.gz' not in names:
                raise ValueError('Missing or duplicate update-site archive entry')
            for name in names:
                if name not in {'db.xml.gz', COLOR_EXAMPLE}:
                    filename, _, stamp = name.rpartition('-')
                    if filename not in ARTIFACTS or not STAMP.fullmatch(stamp):
                        raise ValueError('Unexpected archive path: ' + name)
                zipfile.extract(name, site)
        for name, payload in current_payloads(site, ARTIFACTS).items():
            artifact = ARTIFACTS[name]
            with ZipFile(payload) as jar:
                path = f'META-INF/maven/io.github.carstenartur/{artifact}/pom.properties'
                properties = set(jar.read(path).decode('ascii').splitlines())
                if not {f'version={version}', f'artifactId={artifact}', 'groupId=io.github.carstenartur'} <= properties:
                    raise ValueError(f'{name} is not the release artifact {artifact}:{version}')
        history = database_history(site)
        ancillary = {COLOR_EXAMPLE} & set(names)
        if set(names) != set(history) | {'db.xml.gz'} | ancillary:
            raise ValueError('Archive contains payloads outside the Fiji database history')
        marker = destination / MARKER
        if destination.exists():
            previous = marker.read_text().strip()
            previous_core = previous.removesuffix('-SNAPSHOT')
            if not VERSION.fullmatch(previous_core) or tuple(map(int, previous_core.split('.'))) > tuple(map(int, version.split('.'))):
                raise ValueError('Refusing to roll back the published Fiji release')
            unchanged = filecmp.cmp(destination / 'db.xml.gz', site / 'db.xml.gz', shallow=False)
            if previous == version and not unchanged:
                raise ValueError('Published Fiji releases are immutable')
            if previous == version and COLOR_EXAMPLE in ancillary:
                example = destination / COLOR_EXAMPLE
                if not example.is_file() or not filecmp.cmp(example, site / COLOR_EXAMPLE, shallow=False):
                    raise ValueError('Published Fiji release examples are immutable')
            if not database_history(destination).items() <= history.items():
                raise ValueError('The new Fiji database forks the published history')
            for path in destination.rglob('*'):
                relative = path.relative_to(destination)
                if relative.parts[0] in {'jars', 'plugins'} and path.is_file():
                    new = site / relative
                    if not new.is_file() or not filecmp.cmp(path, new, shallow=False):
                        raise ValueError('Missing or changed immutable Fiji payload: ' + str(path))
        shutil.copytree(site, destination, dirs_exist_ok=True)
        marker.write_text(version + '\n')


def verify_pair(archives, tag):
    """Check that the offline installer ships the same seven JARs as the tagged site."""
    with tempfile.TemporaryDirectory() as temp:
        checkout = Path(temp)
        install(archives / SITE_ARCHIVE, tag, checkout)
        payloads = current_payloads(checkout / 'fiji/cr3', ARTIFACTS)
        with ZipFile(archives / INSTALL_ARCHIVE) as installer:
            if sorted(installer.namelist()) != sorted(payloads):
                raise ValueError('Fiji installer must contain exactly the seven update-site JARs')
            for name, payload in payloads.items():
                if installer.read(name) != payload.read_bytes():
                    raise ValueError(f'Fiji installer differs from the tagged update site: {name}')


def missing_archives(repo, release, archives, app_sha256):
    from release_handoff import gh, verify_app

    release_path = f'repos/{repo}/releases'
    names = (INSTALL_ARCHIVE, SITE_ARCHIVE)
    pages = json.loads(gh('api', f"{release_path}/{release['id']}/assets", '--paginate', '--slurp'))
    if not isinstance(pages, list) or not pages or not all(isinstance(page, list) for page in pages):
        raise ValueError('Incomplete release asset inventory')
    assets = [asset for page in pages for asset in page]
    if app_sha256:
        verify_app(assets, 'focusstack.jar', app_sha256)
    if release['draft'] and any(asset['name'] not in (*names, 'focusstack.jar') for asset in assets):
        raise ValueError('Unexpected asset in release draft')
    existing = {}
    for entry in assets:
        name = entry['name']
        if name in names:
            if name in existing or entry['state'] != 'uploaded':
                raise ValueError(f'Conflicting or incomplete release asset: {name}')
            existing[name] = entry['id']
    # Compare the entire pair before adding anything, including a missing first file.
    for name in names:
        local = archives / name
        if not local.is_file():
            raise ValueError(f'Missing verified distribution artifact: {name}')
        if name in existing:
            with tempfile.NamedTemporaryFile() as remote:
                subprocess.run(['gh', 'api', f'{release_path}/assets/{existing[name]}',
                                '-H', 'Accept: application/octet-stream'], stdout=remote, check=True)
                if not filecmp.cmp(local, remote.name, shallow=False):
                    raise ValueError(f'Existing {name} differs in bytes from the verified Actions artifact')
    return [name for name in names if name not in existing]


def attach_archives(repo, tag, archives, app_sha256=''):
    """Finish an automatic draft or verify an already published Fiji distribution."""
    from release_handoff import gh, release_record

    verify_pair(archives, tag)
    release = release_record(repo, tag)
    if release is None:
        raise ValueError(f'Missing GitHub release for {tag}')
    if release['draft'] and not re.fullmatch('[a-f0-9]{64}', app_sha256):
        raise ValueError('Publishing a draft requires the application digest from Maven release verification')
    missing = missing_archives(repo, release, archives, app_sha256)
    if not release['draft']:
        if missing:
            raise ValueError(f'Cannot add missing assets to published release {tag}: {", ".join(missing)}')
        return
    for name in missing:
        gh('release', 'upload', tag, str(archives / name), '--repo', repo)
    if missing and missing_archives(repo, release, archives, app_sha256):
        raise ValueError('GitHub draft is missing verified Fiji archives after upload')
    published = json.loads(gh('api', f"repos/{repo}/releases/{release['id']}", '--method', 'PATCH', '-F', 'draft=false'))
    if published['id'] != release['id'] or published['tag_name'] != tag or published['draft'] or published['prerelease']:
        raise ValueError(f'GitHub did not publish the verified stable release {tag}')


def verify_served(site, base_url, tag):
    """Compare the anonymous downloads Fiji needs against the exact published tree."""
    # First establish that the public db.xml.gz equals our checked database. Its
    # current version timestamps select the seven payloads Fiji would download.
    if (site / MARKER).read_text().strip() != tag.removeprefix('v'):
        raise ValueError('Expected a matching release in the local version.txt')
    paths = [site / 'db.xml.gz', site / MARKER, *current_payloads(site, ARTIFACTS).values()]
    if (site / COLOR_EXAMPLE).is_file():
        paths.append(site / COLOR_EXAMPLE)
    for path in paths:
        name = path.relative_to(site).as_posix()
        url = f"{base_url.rstrip('/')}/{quote(name)}"
        request = Request(url, headers={'Cache-Control': 'no-cache'})
        with urlopen(request, timeout=8) as response, path.open('rb') as local:
            while chunk := local.read(65536):
                if response.read(len(chunk)) != chunk:
                    raise ValueError(f'Public bytes differ: {name}')
            if response.read(1):
                raise ValueError(f'Unexpected trailing bytes: {name}')


def wait_until_served(site, base_url, tag):
    deadline = monotonic() + 480
    while True:
        try:
            verify_served(site, base_url, tag)
            return
        except (URLError, TimeoutError, HTTPException, ValueError) as exc:
            remaining = deadline - monotonic()
            if remaining <= 0:
                raise RuntimeError('Fiji update site did not propagate within eight minutes') from exc
            print(f'Waiting for the public Fiji site: {exc}', flush=True)
            sleep(min(10, remaining))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    source_parser = commands.add_parser('tagged-source')
    source_parser.add_argument('tag')
    publish = commands.add_parser('install')
    publish.add_argument('archive', type=Path)
    publish.add_argument('tag')
    publish.add_argument('pages_checkout', type=Path)
    previous = commands.add_parser('previous')
    previous.add_argument('site', type=Path)
    previous.add_argument('archive', type=Path)
    served = commands.add_parser('verify-served')
    served.add_argument('site', type=Path)
    served.add_argument('base_url')
    served.add_argument('tag')
    attach = commands.add_parser('attach')
    attach.add_argument('repo')
    attach.add_argument('tag')
    attach.add_argument('archives', type=Path)
    attach.add_argument('--app-sha256', default='')
    args = parser.parse_args()
    if args.command == 'tagged-source':
        print(tagged_source(Path.cwd(), args.tag))
    elif args.command == 'attach':
        attach_archives(args.repo, args.tag, args.archives, args.app_sha256)
    elif args.command == 'previous':
        previous_archive(args.site, args.archive)
    elif args.command == 'verify-served':
        wait_until_served(args.site, args.base_url, args.tag)
    else:
        install(args.archive, args.tag, args.pages_checkout)
