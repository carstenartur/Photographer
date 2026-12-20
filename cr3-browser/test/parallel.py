"""Run from cr3-browser after packaging, with Playwright and Chromium."""
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from os import environ
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright


class Isolated(SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header('Cross-Origin-Opener-Policy', 'same-origin')
        self.send_header('Cross-Origin-Embedder-Policy', 'require-corp')
        super().end_headers()

    def translate_path(self, path):
        if path == '/sample.cr3':
            return str(Path('../canon-cr3-imageio/src/test/resources/samples/sample.cr3').resolve())
        return super().translate_path(path)


with ThreadingHTTPServer(('127.0.0.1', 0), Isolated) as server:
    Thread(target=server.serve_forever, daemon=True).start()
    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(executable_path=environ.get('CHROMIUM_BIN'))
            page = browser.new_page()
            requests = []
            page.on('request', lambda request: requests.append(request.url))
            page.goto(f'http://127.0.0.1:{server.server_port}/target/npm/demo.html')
            result = page.evaluate("""async () => {
                if (!crossOriginIsolated) throw Error('Isolation unavailable');
                const {decodeCR3, decodeSequence} = await import('./index.js');
                const file = await (await fetch('/sample.cr3')).blob();
                const digest = async workers => {
                    const {data} = await decodeCR3(file, {workers});
                    const bytes = await crypto.subtle.digest('SHA-256', data);
                    return Array.from(new Uint8Array(bytes)).join(',');
                };
                const rows = [0, 0];
                let height;
                await decodeSequence([file, file], (frame, strip) => {
                    if (frame && rows[0] !== height) throw Error('Out of order');
                    rows[frame] += strip.height;
                    height = strip.imageHeight;
                }, {optics:false});
                if (!height || rows.some(n => n !== height)) throw Error('Missing rows');
                return [await digest(1), await digest(4)];
            }""")
            assert any(url.endswith('/partition.js') for url in requests)
            assert result[0] == result[1]
            print('Chromium RGB16 parity', browser.version, flush=True)
            browser.close()
    finally:
        server.shutdown()
