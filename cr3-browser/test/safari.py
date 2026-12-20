"""Exercise the built package in macOS Safari and disposable iOS simulators."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
from queue import Queue
from subprocess import check_output, run
from threading import Thread
from urllib.parse import urlsplit

root = Path.cwd()
fixtures = root.parent / 'canon-cr3-imageio/src/test/resources/samples'
results = Queue()


class Handler(SimpleHTTPRequestHandler):
    def translate_path(self, path):
        name = urlsplit(path).path
        if name in ('/sample.cr3', '/eosr-iso-low.cr3'):
            return str(fixtures / name[1:])
        return super().translate_path(path)

    def do_POST(self):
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


def check(label, *command):
    run([*command, f'http://127.0.0.1:{server.server_port}/test/safari.html'], check=True)
    report = results.get(timeout=150)
    print(label, report, flush=True)
    if not report.get('ok'):
        raise RuntimeError(report)


if __name__ == '__main__':
    server = ThreadingHTTPServer(('127.0.0.1', 0), partial(Handler, directory=root))
    Thread(target=server.serve_forever, daemon=True).start()
    try:
        check('macOS Safari', 'open', '-a', 'Safari')
        for device in devices():
            udid = device['udid']
            run(['xcrun', 'simctl', 'boot', udid], check=True)
            try:
                run(['xcrun', 'simctl', 'bootstatus', udid], check=True, timeout=180)
                check(device['name'], 'xcrun', 'simctl', 'openurl', udid)
            finally:
                run(['xcrun', 'simctl', 'shutdown', udid], check=True)
    finally:
        server.shutdown()
        server.server_close()
