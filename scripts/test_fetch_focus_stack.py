"""Offline checks for the opt-in dataset cache."""

import hashlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import fetch_focus_stack as stack


class FocusCacheTest(unittest.TestCase):
    def test_sweep_spans_range_instead_of_truncating_the_tail(self):
        for count in (2, 65, 999):
            selected = stack.indices(count)
            self.assertEqual(len(selected), count)
            self.assertEqual(sorted(set(selected)), selected)
            self.assertEqual((selected[0], selected[-1]), (0, 998))
        self.assertEqual(stack.indices(65)[32], 499)
        for size in (1, 1000):
            with self.assertRaises(ValueError):
                stack.indices(size)

    @patch("fetch_focus_stack.urllib.request.urlopen")
    def test_cache_hit_and_corrupt_entry_offline(self, download):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            name = "raw/frame_000.CR3"
            sha = hashlib.sha256(b"ok").hexdigest()
            with self.assertRaises(OSError):
                stack.fetch(root, name, sha, True)
            download.assert_not_called()
            download.return_value = io.BytesIO(b"ok")
            stack.fetch(root, name, sha, False)
            stack.fetch(root, name, sha, False)
            stack.fetch(root, name, sha, True)
            (root / name).write_bytes(b"bad")
            with self.assertRaises(OSError):
                stack.fetch(root, name, sha, True)
            download.assert_called_once()

    @patch("fetch_focus_stack.time.sleep")
    @patch("fetch_focus_stack.urllib.request.urlopen")
    def test_damaged_download_does_not_replace_a_file(self, download, _sleep):
        download.side_effect = lambda *a, **kw: io.BytesIO(b"damaged")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "existing").write_bytes(b"old")
            with self.assertRaises(OSError):
                stack.fetch(root, "existing", stack.SUMS, False)
            self.assertEqual((root / "existing").read_bytes(), b"old")
            self.assertEqual(list(root.iterdir()), [root / "existing"])


if __name__ == "__main__":
    unittest.main()
