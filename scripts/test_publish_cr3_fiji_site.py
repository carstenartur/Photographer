import gzip
import json
import os
import re
import subprocess
import io
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import shutil
from threading import Thread
from pathlib import Path
import tempfile
from unittest.mock import patch
import unittest
import xml.etree.ElementTree as ET
from zipfile import ZipFile

import build_cr3_fiji_site as builder
import publish_cr3_fiji_site as publisher
from publish_cr3_fiji_site import tagged_source
from publish_cr3_fiji_site import ARTIFACTS, attach_archives, install, previous_archive, verify_served


def archive(root, version, timestamp, example=None):
    temp = io.BytesIO()
    with ZipFile(temp, 'w') as zipped:
        db = ET.Element('pluginRecords')
        for filename, coordinate in ARTIFACTS.items():
            payload = io.BytesIO()
            with ZipFile(payload, 'w') as jar:
                jar.writestr(f'META-INF/maven/io.github.carstenartur/{coordinate}/pom.properties',
                             f'version={version}\ngroupId=io.github.carstenartur\nartifactId={coordinate}\n')
            jar = payload.getvalue()
            plugin = ET.SubElement(db, 'plugin', filename=filename)
            ET.SubElement(plugin, 'version', timestamp=timestamp, filesize=str(len(jar)), checksum='a' * 40)
            zipped.writestr(filename + '-' + timestamp, jar)
        zipped.writestr('db.xml.gz', gzip.compress(ET.tostring(db), mtime=0))
        if example is not None:
            zipped.writestr('open-cr3-color.groovy', example)
    path = root / (timestamp + '.zip')
    path.write_bytes(temp.getvalue())
    return path


class WorkflowRecoveryTest(unittest.TestCase):
    workflow = (builder.ROOT / '.github/workflows/cr3-fiji-distribution.yml').read_text()

    def test_bundle_cannot_write_to_actions_caches(self):
        bundle = self.workflow.split('\n  bundle:\n', 1)[1]
        bundle = re.split(r'\n  [\w-]+:\n', bundle, maxsplit=1)[0]
        self.assertIsNotNone(re.search(r'^    cache-mode: (read|none)$', bundle, re.MULTILINE),
                             'The Fiji bundle must not have Actions cache write access')

    def test_selects_latest_nonexpired_retry_artifact_across_pages(self):
        command = re.search(r'^ *artifact=\$\((.*)\)$', self.workflow, re.MULTILINE).group(1)
        pages = [{'artifacts': [{'name': 'cr3-fiji-distribution-1', 'id': 11, 'expired': False}]},
                 {'artifacts': [{'name': 'cr3-fiji-distribution-2', 'id': 22, 'expired': False},
                                {'name': 'other', 'id': 44, 'expired': False},
                                {'name': 'cr3-fiji-distribution-3', 'id': 33, 'expired': True}]}]
        with tempfile.TemporaryDirectory() as temp:
            gh = Path(temp, 'gh')
            gh.write_text('#!/bin/sh\ncase " $* " in *" --jq "*|*" --template "*|*" --slurp "*) exit 2;; esac\n'
                          'case " $* " in *" --paginate "*) cat;; *) exit 2;; esac\n')
            gh.chmod(0o755)
            recovered = {'artifacts': [{'name': 'cr3-fiji-distribution-recovered-3', 'id': 90, 'expired': False}]}
            for example, expected in [(pages + [recovered], '22'), ([recovered], '90'), ([{'artifacts': []}], '')]:
                result = subprocess.run(['bash', '-euo', 'pipefail', '-c', command], text=True, capture_output=True,
                                        input='\n'.join(map(json.dumps, example)),
                                        env={**os.environ, 'GH_REPO': 'owner/project', 'GITHUB_RUN_ID': '12',
                                             'PATH': temp + os.pathsep + os.environ['PATH']})
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), expected)

    def test_manual_recovery_builds_and_attaches_from_resolved_release(self):
        self.assertIn('refs/tags/$RELEASE_TAG^{commit}', self.workflow)
        self.assertIn('inputs.release_tag || inputs.publish_existing_tag', self.workflow)
        self.assertIn('ref: ${{ needs.source.outputs.sha }}', self.workflow)
        self.assertIn('needs: [source, bundle]', self.workflow)
        self.assertIn('needs: [source, attach]', self.workflow)
        self.assertNotIn('if: ${{ !inputs.publish_existing_tag }}', self.workflow)


class TaggedSourceTest(unittest.TestCase):
    def test_off_main_tag_only_changes_maven_version_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def git(*args):
                return subprocess.check_output(['git', *args], cwd=root, text=True).strip()

            def commit(version, tag):
                (root / 'pom.xml').write_text(f'<project><version>{version}</version><properties>'
                                              f'<revision>{version}</revision></properties><scm><tag>{tag}</tag></scm></project>')
                git('add', '.')
                git('commit', '-qm', version)
                return git('rev-parse', 'HEAD')

            git('init', '-q', '-b', 'main')
            git('config', 'user.email', 'release@example.invalid')
            git('config', 'user.name', 'Release test')
            historical = commit('0.1.5', 'HEAD')
            git('tag', 'v0.1.5')
            snapshot = commit('0.1.6-SNAPSHOT', 'HEAD')
            git('update-ref', 'refs/remotes/origin/main', snapshot)
            stable = commit('0.1.6', 'v0.1.6')
            git('tag', '-a', 'v0.1.6', '-m', 'v0.1.6')
            self.assertEqual(tagged_source(root, 'v0.1.5'), historical)
            self.assertEqual(tagged_source(root, 'v0.1.6'), stable)
            git('switch', '--detach', '-q', snapshot)
            (root / 'unreviewed.py').write_text('additional code')
            commit('0.1.7', 'v0.1.7')
            git('tag', 'v0.1.7')
            with self.assertRaisesRegex(ValueError, 'outside'):
                tagged_source(root, 'v0.1.7')


class BuildInputTest(unittest.TestCase):
    def test_previous_site_accepts_the_versioned_color_example_only(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            previous = archive(root, '0.1.8', '20260101000000', b'// versioned example\n')
            site = root / 'site'
            builder.restore_previous(previous, site, ARTIFACTS)
            self.assertEqual(b'// versioned example\n', (site / 'open-cr3-color.groovy').read_bytes())
            with ZipFile(previous, 'a') as zipped:
                zipped.writestr('unrelated.groovy', '// unexpected')
            with self.assertRaisesRegex(ValueError, 'Unexpected path'):
                builder.restore_previous(previous, root / 'invalid', ARTIFACTS)

    def test_rejects_missing_or_different_license_before_accessing_fiji(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            module = root / 'cr3-imagej'
            libraries = root / 'libraries'
            output = root / 'target' / 'site'
            version = '0.1.5'
            license_notice = (builder.ROOT / 'LICENSE').read_bytes()
            plugin = module / 'target' / f'cr3-imagej-{version}.jar'
            library_jars = [libraries / f'cr3-{name}-{version}.jar' for name in builder.LIBRARIES]
            for artifact in [*library_jars, plugin]:
                artifact.parent.mkdir(parents=True, exist_ok=True)
                with ZipFile(artifact, 'w') as jar:
                    jar.writestr('META-INF/cr3/LICENSE', license_notice)

            with patch.object(builder, 'MODULE', module):
                for artifact, notice in [(library_jars[0], None), (plugin, b'wrong notice')]:
                    with self.subTest(artifact=artifact.name):
                        with ZipFile(artifact, 'w') as jar:
                            if notice is not None:
                                jar.writestr('META-INF/cr3/LICENSE', notice)
                        with self.assertRaisesRegex(ValueError, 'META-INF/cr3/LICENSE') as error:
                            builder.build(root / 'fiji', version, libraries, output, None)
                        self.assertIn(artifact.name, str(error.exception))
                        self.assertFalse(output.parent.exists())
                        with ZipFile(artifact, 'w') as jar:
                            jar.writestr('META-INF/cr3/LICENSE', license_notice)


class PublicationTest(unittest.TestCase):
    def test_publishes_versioned_example_and_rejects_changed_release_retry(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            original = b'// 16-bit color example\n'
            asset = archive(root, '0.1.8', '20260101000000', original)
            install(asset, 'v0.1.8', root)
            install(asset, 'v0.1.8', root)
            example = root / 'fiji/cr3/open-cr3-color.groovy'
            self.assertEqual(original, example.read_bytes())
            modified = archive(root, '0.1.8', '20260101000000', b'// changed example\n')
            with self.assertRaisesRegex(ValueError, 'immutable'):
                install(modified, 'v0.1.8', root)
            self.assertEqual(original, example.read_bytes())

    def test_replaying_exact_release_preserves_other_pages(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'index.html').write_text('existing reports')
            asset = archive(root, '0.1.5', '20260101000000')
            install(asset, 'v0.1.5', root)
            expected = (root / 'fiji/cr3/db.xml.gz').read_bytes()
            install(asset, 'v0.1.5', root)
            self.assertEqual(expected, (root / 'fiji/cr3/db.xml.gz').read_bytes())
            self.assertEqual('existing reports', (root / 'index.html').read_text())
            self.assertEqual('0.1.5', (root / 'fiji/cr3/version.txt').read_text().strip())

    def test_snapshot_archive_is_rejected_before_any_publication(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with self.assertRaisesRegex(ValueError, '0.1.5'):
                install(archive(root, '0.1.5-SNAPSHOT', '20260101000000'), 'v0.1.5', root)
            self.assertFalse((root / 'fiji').exists())

    def test_release_rejects_a_fork_or_overwriting_an_existing_version(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            install(archive(root, '0.1.5', '20260101000000'), 'v0.1.5', root)
            with self.assertRaisesRegex(ValueError, 'immutable'):
                install(archive(root, '0.1.5', '20260102000000'), 'v0.1.5', root)
            with self.assertRaisesRegex(ValueError, 'history'):
                install(archive(root, '0.1.6', '20260103000000'), 'v0.1.6', root)
            self.assertEqual('0.1.5', (root / 'fiji/cr3/version.txt').read_text().strip())

    def test_first_stable_release_extends_the_live_preview(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            site = root / 'fiji' / 'cr3'
            preview = archive(root, '0.1.5-SNAPSHOT', '20260101000000')
            with ZipFile(preview) as z:
                z.extractall(site)
            (site / 'version.txt').write_text('0.1.5-SNAPSHOT\n')
            (site / 'index.html').write_text('Subscribe here')
            (site / 'LICENSE.txt').write_text('Project license')
            example = site / 'open-cr3-color.groovy'
            example.write_bytes(b'// Fiji example\n')
            previous = root / 'previous.zip'
            previous_archive(site, previous)
            with ZipFile(previous) as old:
                self.assertNotIn('index.html', old.namelist())
                self.assertNotIn('version.txt', old.namelist())
                self.assertNotIn('LICENSE.txt', old.namelist())
                self.assertNotIn(example.name, old.namelist())
                fresh = archive(root, '0.1.5', '20260201000000')
                stable = root / 'release.zip'
                with ZipFile(fresh) as current, ZipFile(stable, 'w') as z:
                    for source in (old, current):
                        for name in source.namelist():
                            if name != 'db.xml.gz':
                                z.writestr(name, source.read(name))
                    db = ET.fromstring(gzip.decompress(current.read('db.xml.gz')))
                    for plugin in db.findall('plugin'):
                        ET.SubElement(plugin, 'previous-version', checksum='a' * 40, timestamp='20260101000000')
                    z.writestr('db.xml.gz', gzip.compress(ET.tostring(db), mtime=0))
            install(stable, 'v0.1.5', root)
            self.assertEqual('0.1.5', (site / 'version.txt').read_text().strip())
            self.assertEqual('Subscribe here', (site / 'index.html').read_text())
            self.assertEqual('Project license', (site / 'LICENSE.txt').read_text())
            self.assertEqual(14, len(list(site.glob('*/*.jar-*'))))
            install(stable, 'v0.1.5', root)
            self.assertEqual(b'// Fiji example\n', example.read_bytes())
            previous_jar = next((site / 'jars').glob('*-20260101000000'))
            previous_jar.write_bytes(b'damaged')
            with self.assertRaisesRegex(ValueError, 'immutable Fiji payload'):
                install(stable, 'v0.1.5', root)

    def test_rejects_an_unexpected_archive_entry(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            bad = archive(root, '0.1.5', '20260101000000')
            with ZipFile(bad, 'a') as z:
                z.writestr('../index.html', 'foreign file')
            with self.assertRaisesRegex(ValueError, 'Unexpected'):
                install(bad, 'v0.1.5', root)
            self.assertFalse((root / 'index.html').exists())

    def test_public_verification_includes_the_versioned_example(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            asset = archive(root, '0.1.5', '20260101000000', b'// color example\n')
            install(asset, 'v0.1.5', root)
            site = root / 'fiji/cr3'
            published = root / 'public'
            shutil.copytree(site, published)
            requests = []

            class Handler(SimpleHTTPRequestHandler):
                def log_message(self, *args):
                    pass

                def do_GET(self):
                    requests.append((self.path.lstrip('/'), self.headers.get('Authorization')))
                    super().do_GET()

            with ThreadingHTTPServer(('127.0.0.1', 0), partial(Handler, directory=published)) as server:
                thread = Thread(target=server.serve_forever)
                thread.start()
                url = f'http://127.0.0.1:{server.server_port}/'
                try:
                    verify_served(site, url, 'v0.1.5')
                    expected = {p.relative_to(site).as_posix() for p in site.rglob('*') if p.is_file()}
                    self.assertEqual(10, len(expected))
                    self.assertEqual({(name, None) for name in expected}, set(requests))
                    jar = next((published / 'jars').iterdir())
                    original = jar.read_bytes()
                    jar.write_bytes(original[:-1] + bytes([original[-1] ^ 1]))
                    with self.assertRaisesRegex(ValueError, jar.name):
                        verify_served(site, url, 'v0.1.5')
                    jar.write_bytes(original)
                    example = published / 'open-cr3-color.groovy'
                    example.write_bytes(b'// stale example\n')
                    with self.assertRaisesRegex(ValueError, 'open-cr3-color.groovy'):
                        verify_served(site, url, 'v0.1.5')
                    example.write_bytes((site / example.name).read_bytes())
                    (published / 'version.txt').write_text('0.1.5-SNAPSHOT\n')
                    with self.assertRaisesRegex(ValueError, 'version.txt'):
                        verify_served(site, url, 'v0.1.5')
                finally:
                    server.shutdown()
                    thread.join()



class ReleaseAssetsTest(unittest.TestCase):
    tag = 'v0.1.5'
    app_digest = 'a' * 64
    names = ('cr3-fiji-install.zip', 'cr3-fiji-update-site.zip')

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.local = Path(temporary.name)
        stamp = '20260101000000'
        archive(self.local, '0.1.5', stamp).rename(self.local / self.names[1])
        with ZipFile(self.local / self.names[1]) as site, ZipFile(self.local / self.names[0], 'w') as installer:
            for name in ARTIFACTS:
                installer.writestr(name, site.read(name + '-' + stamp))
        self.draft = True
        self.assets = {'focusstack.jar': (1, b'jar')}
        self.events = []
        self.damage_upload = False
        mock = patch('subprocess.run', side_effect=self.github)
        mock.start()
        self.addCleanup(mock.stop)

    def github(self, args, *, stdout=None, **kwargs):
        def record():
            return {'id': 42, 'tag_name': self.tag, 'draft': self.draft,
                    'prerelease': False, 'immutable': not self.draft, 'assets': entries}

        entries = [{'name': name, 'id': identifier, 'state': 'uploaded',
                    'digest': 'sha256:' + self.app_digest if name == 'focusstack.jar' else None}
                   for name, (identifier, _) in self.assets.items()]
        path = args[2]
        if args[1] == 'api' and '/tags/' in path:
            data = record()
        elif args[1] == 'api' and path.startswith('repos/owner/repo/releases?'):
            data = [[record()]]
        elif args[1] == 'api' and path.endswith('/releases/42/assets'):
            data = [entries]
        elif args[1] == 'api' and '/assets/' in path:
            asset_id = int(path.split('/')[-1])
            name, content = next((name, content) for name, (i, content) in self.assets.items() if i == asset_id)
            stdout.write(content)
            stdout.flush()
            self.events.append(('verified bytes', name))
            data = None
        elif args[1:3] == ['release', 'upload']:
            name = Path(args[4]).name
            self.assertNotIn('--clobber', args)
            self.assertNotIn(name, self.assets)
            self.assets[name] = (len(self.assets) + 10, b'corrupt' if self.damage_upload else Path(args[4]).read_bytes())
            self.events.append(('upload', name))
            data = None
        elif args[1] == 'api' and 'PATCH' in args and 'draft=false' in args:
            self.assertIn('repos/owner/repo/releases/42', args)
            self.events.append(('publish', self.tag))
            self.draft = False
            data = record()
        else:
            self.fail(f'Unexpected GitHub command {args!r}')
        return subprocess.CompletedProcess(args, 0, json.dumps(data).encode())

    def attach(self):
        attach_archives('owner/repo', self.tag, self.local, self.app_digest)

    def test_partial_draft_publishes_only_after_both_verified_then_retries_read_only(self):
        self.assets[self.names[0]] = (5, (self.local / self.names[0]).read_bytes())
        self.attach()
        self.assertIn(('upload', self.names[1]), self.events)
        self.assertLess(self.events.index(('verified bytes', self.names[1])), self.events.index(('publish', self.tag)))
        self.events.clear()
        self.attach()
        self.assertEqual(self.events, [('verified bytes', name) for name in self.names])

    def test_wrong_jar_prevents_publication(self):
        self.app_digest = 'b' * 64
        with self.assertRaises(ValueError):
            attach_archives('owner/repo', self.tag, self.local, 'a' * 64)
        self.assertEqual([], self.events)
        self.assertTrue(self.draft)

    def test_mismatching_existing_zip_blocks_the_missing_first_upload(self):
        self.assets[self.names[1]] = (5, b'other build')
        with self.assertRaisesRegex(ValueError, 'byte'):
            self.attach()
        self.assertNotIn(self.names[0], self.assets)
        self.assertTrue(self.draft)

    def test_newly_uploaded_corrupted_bytes_leave_release_in_draft(self):
        self.damage_upload = True
        with self.assertRaises(ValueError):
            self.attach()
        self.assertTrue(self.draft)

    def test_published_release_never_accepts_a_missing_zip(self):
        self.draft = False
        with self.assertRaisesRegex(ValueError, 'published'):
            attach_archives('owner/repo', self.tag, self.local)
        self.assertEqual([], self.events)

    def test_manual_fiji_recovery_cannot_publish_a_draft(self):
        with self.assertRaises(ValueError):
            attach_archives('owner/repo', self.tag, self.local)
        self.assertEqual([], self.events)
        self.assertTrue(self.draft)

    def test_recovered_installation_and_update_site_must_contain_the_same_seven_jars(self):
        with ZipFile(self.local / self.names[0]) as installer:
            payloads = {name: installer.read(name) for name in installer.namelist()}
        for change in ({}, {'jars/cr3-core.jar': b'different version'}, {'unexpected': b'extra file'}):
            with ZipFile(self.local / self.names[0], 'w') as installer:
                for name, payload in (payloads | change).items():
                    installer.writestr(name, payload)
            if change:
                with self.assertRaises(ValueError):
                    publisher.verify_pair(self.local, self.tag)
            else:
                publisher.verify_pair(self.local, self.tag)

    def test_release_asset_inventory_error_does_not_trigger_upload(self):
        def fail_inventory(args, **kwargs):
            if args[1] == 'api' and args[2].endswith('/releases/42/assets'):
                raise subprocess.CalledProcessError(1, args)
            return self.github(args, **kwargs)
        self.draft = False
        with patch('subprocess.run', side_effect=fail_inventory):
            with self.assertRaises(subprocess.CalledProcessError):
                attach_archives('owner/repo', self.tag, self.local)
        self.assertEqual([], self.events)
