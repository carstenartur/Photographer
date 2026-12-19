"""Offline camera agent checks; no camera or running Photographer required."""
import io
import json
import tempfile
import threading
import unittest
from contextlib import redirect_stdout
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import camera_agent as agent


PLAN = {"operation": "focus-stack", "frames": 3, "focusStep": -2, "settleTimeMs": 50}


class CameraAgentTest(unittest.TestCase):
    def test_preview_includes_focus_and_settle_before_first_shutter(self):
        frames = list(agent.simulate(agent.recipe(PLAN)))
        self.assertEqual([50, 100, 150], [f["earliestShutterMs"] for f in frames])
        self.assertEqual([-2] * 3, [f["focusStep"] for f in frames])

    def test_rejects_unsupported_or_unsafe_plans(self):
        for change in ({"frames": True}, {"frames": 1001}, {"focusStep": 0}, {"focusStep": -4},
                       {"settleTimeMs": -1}, {"operation": "script"}, {"exposureMs": 125}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                agent.recipe(PLAN | change)

    def test_plain_http_is_local_only(self):
        with self.assertRaises(ValueError):
            agent.Photographer("http://example.org", "alice")

    @patch("camera_agent.getpass.getpass", return_value="")
    def test_missing_or_unsupported_focus_never_saves_or_starts(self, _prompt):
        client = agent.Photographer("https://example.org", "alice")
        for reply in ({"focus": False}, {}, {"focus": "false"}, None):
            with self.subTest(reply=reply), patch.object(client, "request", return_value=reply) as request:
                with self.assertRaisesRegex(ValueError, "relative focus"):
                    client.start("EOS R", agent.recipe(PLAN))
                request.assert_called_once_with("GET", "/capabilities/EOS%20R", 200)

    @patch("camera_agent.getpass.getpass", return_value="")
    def test_start_status_and_cancel_over_http(self, _prompt):
        saved, run = str(uuid4()), str(uuid4())
        requests = []
        replies = iter([(200, {"focus": True}), (201, {"id": saved}), (202, {"id": run, "status": "RUNNING"}),
                        (200, {"id": run, "status": "RUNNING"}), (204, None)])

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                requests.append((self.command, self.path, json.loads(body) if body else None))
                code, result = next(replies)
                self.send_response(code)
                self.end_headers()
                if result:
                    self.wfile.write(json.dumps(result).encode())

            do_GET = do_POST

        with HTTPServer(("127.0.0.1", 0), Handler) as server, tempfile.TemporaryDirectory() as tmp:
            plan = Path(tmp) / "plan.json"
            plan.write_text(json.dumps(PLAN), encoding="utf-8")
            options = ["--server", f"http://127.0.0.1:{server.server_port}", "--user", "alice"]
            worker = threading.Thread(target=server.serve_forever)
            worker.start()
            try:
                for args in (["start", str(plan), "--camera", "cam"], ["status", run], ["cancel", run]):
                    with patch("sys.argv", ["camera_agent.py", *args, *options]), redirect_stdout(io.StringIO()):
                        agent.main()
            finally:
                server.shutdown()
                worker.join()
        root = "/api/v1/capture-recipes"
        self.assertEqual(("GET", f"{root}/capabilities/cam", None), requests.pop(0))
        self.assertEqual(("POST", root), requests[0][:2])
        self.assertEqual(3, requests[0][2]["repeats"])
        self.assertEqual([{"evOffset": 0, "focusStep": -2, "settleMillis": 50}], requests[0][2]["steps"])
        self.assertEqual([("POST", f"{root}/{saved}/runs", {"cameraId": "cam"}),
                          ("GET", f"{root}/runs/{run}", None),
                          ("POST", f"{root}/runs/{run}/cancel", None)], requests[1:])


if __name__ == "__main__":
    unittest.main()
