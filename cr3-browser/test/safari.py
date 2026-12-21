"""Exercise the built package in macOS Safari and disposable iOS simulators."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import time
import sys
from pathlib import Path
from queue import Queue, Empty
from uuid import uuid4
from subprocess import check_output, run, TimeoutExpired
from threading import Thread, Event
from urllib.parse import urlsplit

root = Path.cwd()
fixtures = root.parent / 'canon-cr3-imageio/src/test/resources/samples'
results = Queue()
ready = Event()
active = None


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
        if self.path == '/ready':
            self.send_response(200)
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(b'Safari ready')
            ready.set()
            return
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
        if self.path != '/result/' + str(active) or not 1 <= size <= 4096:
            return self.send_error(400)
        results.put((self.path, json.loads(self.rfile.read(size))))
        self.send_response(204)
        self.end_headers()


def devices():
    listing = json.loads(check_output(['xcrun', 'simctl', 'list', 'devices', 'available', '-j']))
    for family in ['iPhone', 'iPad']:
        yield next(device for key, entries in reversed(list(listing['devices'].items()))
                   if '.iOS-' in key for device in entries
                   if device['name'].startswith(family) and device['state'] == 'Shutdown')


def launch(command, url):
    args = [*command, url]
    if command[0] != 'xcrun':
        run(args, check=True)
        return
    # A cold iOS runtime can register URL handlers minutes after SpringBoard starts.
    warming = url.endswith('/ready')
    attempts = 8 if warming else 3
    for attempt in range(attempts):
        try:
            result = run(args, timeout=90, capture_output=True, text=True)
            if result.returncode == 0:
                return
            if 'code=60' not in result.stderr or attempt == attempts - 1:
                print(result.stderr, flush=True)
                result.check_returncode()
        except TimeoutExpired:
            if attempt == attempts - 1:
                raise
        if warming and ready.wait(5):
            return
        print('Simulator openurl timed out, retrying', flush=True)
        time.sleep(min(20, 5 * (attempt + 1)))


def check(label, *command, query=''):
    global active
    active = uuid4().hex
    peaks.clear()
    separator = '&' if query else '?'
    launch(command, f'http://127.0.0.1:{server.server_port}/test/safari.html{query}{separator}run={active}')
    deadline = time.monotonic() + 240
    while True:
        try:
            path, report = results.get(timeout=max(0, deadline - time.monotonic()))
        except Empty as error:
            raise TimeoutError(f'No result for {label}') from error
        if path == '/result/' + active:
            break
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
            try:
                run(['xcrun', 'simctl', 'bootstatus', udid, '-b'], check=True, timeout=480)
                # Give MobileSafari a chance to initialize before exercising its URL handler.
                try:
                    run(['xcrun', 'simctl', 'launch', udid, 'com.apple.mobilesafari'], timeout=90)
                except TimeoutExpired:
                    print('MobileSafari launch still pending, checking HTTP readiness', flush=True)
                ready.clear()
                launch(('xcrun', 'simctl', 'openurl', udid), f'http://127.0.0.1:{server.server_port}/ready')
                if not ready.wait(60):
                    raise TimeoutError(f"Safari did not reach the server on {device['name']}")
                check(device['name'], 'xcrun', 'simctl', 'openurl', udid)
                check(device['name'] + ' full', 'xcrun', 'simctl', 'openurl', udid, query='?full')
            finally:
                run(['xcrun', 'simctl', 'shutdown', udid], check=True)
    finally:
        server.shutdown()
        server.server_close()
