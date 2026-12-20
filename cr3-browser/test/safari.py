"""Exercise the built package in macOS Safari and disposable iOS simulators."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import time
import sys
from pathlib import Path
from queue import Queue
from subprocess import check_output, run, TimeoutExpired
from threading import Thread
from urllib.parse import urlsplit

root = Path.cwd()
fixtures = root.parent / 'canon-cr3-imageio/src/test/resources/samples'
results = Queue()


peaks = {}
stage = 'idle'


excluded = set()
darwin = sys.platform == 'darwin'


def renderers():
    # On a Mac use only executable names. Simulator processes can have
    # very long argument lists. Discard Safari PIDs from earlier tests.
    column = 'comm' if darwin else 'command'
    rows = run(['ps', '-axww', '-o', 'pid=,rss=,' + column + '='],
               capture_output=True, timeout=5).stdout.decode(errors='replace').splitlines()
    result = {}
    for row in rows:
        fields = row.split(None, 2)
        if len(fields) != 3 or not fields[1].isdigit():
            continue
        pid, rss, command = fields
        if 'sandbox-policy' not in command and re.search(
                r'WebKit[.]WebContent|WebKitWebProcess|WPEWebProcess|--type=renderer', command):
            result[pid] = int(rss)
    return result


def record():
    key = stage
    if key == 'idle':
        return
    try:
        samples = renderers()
    except (OSError, TimeoutExpired) as error:
        print('RSS sample unavailable', error, flush=True)
        return
    rss = max((value for pid, value in samples.items() if pid not in excluded), default=0)
    if stage == key:
        peaks[key] = max(peaks.get(key, 0), rss)


def sample_memory():
    while True:
        record()
        time.sleep(0.05)


class Handler(SimpleHTTPRequestHandler):
    def translate_path(self, path):
        name = urlsplit(path).path
        if name in ('/sample.cr3', '/eosr-iso-low.cr3'):
            return str(fixtures / name[1:])
        return super().translate_path(path)

    def do_GET(self):
        path = Path(self.translate_path(self.path))
        match = re.fullmatch(r'bytes=(\d+)-(\d+)', self.headers.get('Range', ''))
        if not match or path.parent != fixtures:
            return super().do_GET()
        start, end = map(int, match.groups())
        total = path.stat().st_size
        end = min(end, total - 1)
        if start > end:
            return self.send_error(416)
        self.send_response(206)
        self.send_header('Content-Range', f'bytes {start}-{end}/{total}')
        self.send_header('Content-Length', str(end-start+1))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        with path.open('rb') as stream:
            stream.seek(start)
            remaining = end-start+1
            while remaining:
                chunk = stream.read(min(remaining, 65536))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    def do_POST(self):
        global stage
        if self.path == '/mark':
            if darwin:
                record()
            stage = self.rfile.read(min(64, int(self.headers['Content-Length']))).decode()
            self.send_response(204)
            self.end_headers()
            return
        size = int(self.headers.get('Content-Length', '0'))
        if self.path != '/result' or not 1 <= size <= 4096:
            return self.send_error(400)
        results.put(json.loads(self.rfile.read(size)))
        self.send_response(204)
        self.end_headers()


def devices():
    listing = json.loads(check_output(['xcrun', 'simctl', 'list', 'devices', 'available', '-j']))
    for family in ['iPhone', 'iPad']:
        yield next(device for key, entries in reversed(list(listing['devices'].items()))
                   if '.iOS-' in key for device in entries
                   if device['name'].startswith(family) and device['state'] == 'Shutdown')


def check(label, *command, query=''):
    peaks.clear()
    run([*command, f'http://127.0.0.1:{server.server_port}/test/safari.html{query}'], check=True)
    report = results.get(timeout=240)
    report["rendererKiB"] = peaks.copy()
    print(label, report, flush=True)
    if not report.get('ok'):
        raise RuntimeError(report)


if __name__ == '__main__':
    server = ThreadingHTTPServer(('127.0.0.1', 0), partial(Handler, directory=root))
    Thread(target=sample_memory, daemon=True).start()
    Thread(target=server.serve_forever, daemon=True).start()
    try:
        check('macOS Safari', 'open', '-a', 'Safari')
        check('macOS full', 'open', '-a', 'Safari', query='?full')
        for device in devices():
            udid = device['udid']
            excluded.update(renderers())
            run(['xcrun', 'simctl', 'boot', udid], check=True)
            try:
                run(['xcrun', 'simctl', 'bootstatus', udid], check=True, timeout=180)
                check(device['name'], 'xcrun', 'simctl', 'openurl', udid)
                check(device['name'] + ' full', 'xcrun', 'simctl', 'openurl', udid, query='?full')
            finally:
                run(['xcrun', 'simctl', 'shutdown', udid], check=True)
    finally:
        server.shutdown()
        server.server_close()
