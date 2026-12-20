"""Run from cr3-browser with Playwright, Chromium and WebKit installed."""
from functools import partial
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from os import environ
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright

root = Path.cwd()
samples = root.parent / 'canon-cr3-imageio/src/test/resources/samples'
server = ThreadingHTTPServer(('127.0.0.1', 0), partial(SimpleHTTPRequestHandler, directory=root))
Thread(target=server.serve_forever, daemon=True).start()
try:
    with sync_playwright() as pw:
        for engine, device in [('chromium', None), ('webkit', 'iPhone 15'), ('webkit', 'iPad Pro 11')]:
            browser = getattr(pw, engine).launch(executable_path=environ.get(engine.upper()+'_BIN'))
            page = browser.new_page(**(pw.devices[device] if device else {}))
            page.on('pageerror', lambda error: print(error, flush=True))
            page.goto(f'http://127.0.0.1:{server.server_port}/demo.html')
            for name in ['sample', 'eosr-iso-low']:
                page.locator('input').set_input_files(samples / (name+'.cr3'))
                page.wait_for_function("document.querySelector('output').textContent.match(/RGB16|Fehler/)", timeout=90000)
                status = page.locator('output').inner_text()
                print(engine, browser.version, device, status, flush=True)
                assert 'Optik korrigiert' in status
                assert page.locator('canvas').evaluate("""c => {
                    const d = c.getContext('2d').getImageData(0,0,c.width,c.height).data;
                    return c.width > 500 && c.width <= 1600 && d.some((v,i)=>i%4!==3 && v>0);
                }""")
                assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
            browser.close()
finally:
    server.shutdown()
    server.server_close()
