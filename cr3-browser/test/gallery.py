"""Run from cr3-browser. Use the actual Pages CR2 parts without tracking the full capture."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from os import environ
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright, expect

photos = Path(environ['GALLERY_PHOTOS']).resolve()
server = ThreadingHTTPServer(('127.0.0.1', 0), partial(SimpleHTTPRequestHandler, directory=Path.cwd()))
Thread(target=server.serve_forever, daemon=True).start()
failures = 0


def serve(route):
    global failures
    name = route.request.url.split('/')[-1]
    if name == '799.cr2.0' and failures:
        failures -= 1
        route.fulfill(status=503)
    elif name.startswith('799.'):
        route.fulfill(path=photos / name)
    else:
        route.fulfill(status=404)


def check_image(label, width):
    expect(page.locator('#mode')).to_have_text(label, timeout=60000)
    assert page.locator('cr3-image canvas').evaluate("""(canvas, width) => {
        const c = canvas.getContext('2d');
        const colors = new Set();
        for (let x=0; x<canvas.width; x+=17)
            colors.add(c.getImageData(x, canvas.height/2, 1, 1).data.join());
        return canvas.width === width && colors.size > 5;
    }""", width)


try:
    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=environ.get('CHROMIUM_BIN'))
        page = browser.new_page(viewport={'width': 390, 'height': 844})
        page.route('**/photos/*', serve)
        url = f'http://127.0.0.1:{server.server_port}/gallery.html?lang=en#799'
        for failures in (0, 1, 2):
            outage = failures == 2
            page.goto(url)
            if outage:
                expect(page.locator('#status')).to_contain_text('HTTP 503')
                check_image('Thumbnail', 360)
            else:
                check_image('Camera JPEG', 1620)
            page.locator('#switch').click()
            check_image('RAW preview', 1368)
            page.locator('#switch').click()
            check_image('Camera JPEG', 1620)
            page.goto('about:blank')
        browser.close()
finally:
    server.shutdown()
    server.server_close()
