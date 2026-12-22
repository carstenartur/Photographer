import hashlib
import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError

import npm_release as npm


class PackageTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.path = self.root / 'cr3-browser/target/carstenhammer-cr3-decoder-1.2.3.tgz'
        self.path.parent.mkdir(parents=True)
        data = json.dumps(dict(name=npm.NAME, version='1.2.3', private=False)).encode()
        with tarfile.open(self.path, 'w:gz') as archive:
            header = tarfile.TarInfo('package/package.json')
            header.size = len(data)
            archive.addfile(header, io.BytesIO(data))
        self.digest = hashlib.sha256(self.path.read_bytes()).hexdigest()
        self.integrity = npm.verify(self.path, '1.2.3', self.digest)

    def test_stage(self):
        self.path.with_name('pack.json').write_text(json.dumps(dict(integrity=self.integrity)))
        self.assertEqual(self.digest, npm.stage(self.root, self.root, '1.2.3'))
        self.assertEqual(self.path.read_bytes(), (self.root / npm.ARTIFACT).read_bytes())

    def test_invalid(self):
        for version, digest in [('1.2.3-SNAPSHOT', self.digest), ('1.2.4', self.digest), ('1.2.3', 'invalid')]:
            with self.assertRaises(ValueError):
                npm.verify(self.path, version, digest)

    @patch('npm_release.subprocess.run')
    @patch('npm_release.urlopen')
    def test_retry(self, lookup, run):
        for integrity in [self.integrity, 'changed']:
            lookup.return_value = io.BytesIO(json.dumps(dict(dist=dict(integrity=integrity))).encode())
            if integrity == self.integrity:
                npm.publish(self.path, 'v1.2.3', self.digest)
            else:
                with self.assertRaises(ValueError):
                    npm.publish(self.path, 'v1.2.3', self.digest)
        lookup.side_effect = HTTPError('', 503, '', {}, None)
        with self.assertRaises(HTTPError):
            npm.publish(self.path, 'v1.2.3', self.digest)
        run.assert_not_called()
        lookup.side_effect = HTTPError('', 404, '', {}, None)
        npm.publish(self.path, 'v1.2.3', self.digest)
        run.assert_called_once()
        command = run.call_args.args[0]
        self.assertEqual(command[command.index('--tag') + 1], 'latest')
        self.assertEqual(run.call_args.args[0][:3], ['npm', 'publish', str(self.path)])


if __name__ == '__main__':
    unittest.main()
