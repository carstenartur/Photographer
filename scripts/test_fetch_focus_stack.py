"""Offline checks for the opt-in dataset cache."""

import hashlib
import json
import io
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import fetch_focus_depth as depth
import fetch_focus_stack as stack
import fetch_focus_scenes as scenes


class FocusCacheTest(unittest.TestCase):
    @patch("fetch_focus_depth.fetch")
    def test_depth_pairs_cover_contiguous_test_split(self, download):
        depth.prepare(Path("unused"), True, 1)
        self.assertEqual(42, download.call_count)
        offset = depth.LAYOUT["stack"][0]
        for kind in ("stack", "disp"):
            for i, call in enumerate(download.call_args_list[::2] if kind == "stack" else download.call_args_list[1::2]):
                self.assertEqual(f"{kind}{i}.bin", call.args[1])
                self.assertRegex(call.args[2], "^[0-9a-f]{64}$")
                start, size, total = call.kwargs["byte_range"]
                self.assertEqual((offset, depth.TOTAL), (start, total))
                offset += size
        self.assertEqual(depth.TOTAL, offset)

    @patch("fetch_focus_stack.urllib.request.urlopen")
    def test_range_download_refuses_whole_container_and_accepts_exact_block(self, download):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sha = hashlib.sha256(b"ok").hexdigest()
            wrong = io.BytesIO(b"ok")
            wrong.status = 200
            right = io.BytesIO(b"ok")
            right.status = 206
            right.headers = {"Content-Range": "bytes 7-8/9"}
            download.side_effect = [wrong, right]
            with self.assertRaises(ValueError):
                stack.fetch(root, "tile", sha, False, byte_range=(7, 2, 9))
            self.assertFalse((root / "tile").exists())
            stack.fetch(root, "tile", sha, False, byte_range=(7, 2, 9))
            self.assertEqual("bytes=7-8", download.call_args.args[0].get_header("Range"))
            self.assertEqual(b"ok", (root / "tile").read_bytes())

    @patch("fetch_focus_scenes.fetch")
    def test_public_scene_order_hashes_and_optional_screen(self, download):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scenes.prepare(root, True, 1, False)
            suite = json.loads((root / "unrated.json").read_text(encoding="utf-8"))
            self.assertEqual(10, len(suite))
            self.assertEqual(90, download.call_count)
            self.assertEqual(90, len({f["sha256"] for s in suite for f in s["plan"]["frames"]}))
            for call in download.call_args_list:
                name, sha, offline = call.args[1:]
                self.assertTrue(offline)
                self.assertRegex(sha, r"^[0-9a-f]{64}$")
                self.assertIn(scenes.REVISION, call.kwargs["url"])
                self.assertTrue(call.kwargs["url"].endswith(f"focal_position_000{name[-5]}_frame_0000.jpg"))
            scenes.prepare(root, True, 1, True)
            screened = json.loads((root / "screen.json").read_text(encoding="utf-8"))
            for base, rated in zip(suite, screened, strict=True):
                self.assertIsNone(base["plan"]["labels"])
                labels = rated["plan"].pop("labels")
                self.assertEqual(2, len(labels))
                self.assertTrue(all(len(row) == 9 for row in labels))
                self.assertEqual(base["plan"], dict(rated["plan"], labels=None))
            (root / "screen.json").write_text("private", encoding="utf-8")
            with self.assertRaises(ValueError):
                scenes.prepare(root, True, 1, True)
            self.assertEqual("private", (root / "screen.json").read_text(encoding="utf-8"))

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
