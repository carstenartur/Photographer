"""Run from cr3-browser with Playwright and its Chromium and WebKit binaries."""
from pathlib import Path
import os
import sys
sys.path.insert(0, str(Path('test').resolve()))
import safari
from playwright.sync_api import sync_playwright

server = safari.ThreadingHTTPServer(('127.0.0.1', 0), safari.Handler)
safari.Thread(target=server.serve_forever, daemon=True).start()
safari.Thread(target=safari.sample_memory, daemon=True).start()
mode = '&full' if '--full' in sys.argv else ''
with sync_playwright() as pw:
    for engine, preset in [('chromium','Pixel 7'), ('webkit','iPhone 15'), ('webkit','iPad Pro 11')]:
        for name in ['sample','eosr-iso-low']:
            # Select one file so the second image never inherits allocations.
            for iteration in range(1 if mode else 3):
                browser = getattr(pw, engine).launch(executable_path=os.getenv(engine.upper()+'_BIN'))
                page = browser.new_page(**pw.devices[preset])
                safari.peaks.clear()
                page.goto(f'http://127.0.0.1:{server.server_port}/test/safari.html?file={name}{mode}')
                result = safari.results.get(timeout=120)
                print(preset, browser.version, result, safari.peaks, flush=True)
                browser.close()
                assert result.get('ok')
server.shutdown()
