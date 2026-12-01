"""Packaged mock-camera browser acceptance for guided composition and OBS."""
import base64
import time
from pathlib import Path
from urllib.parse import quote, urlencode
from uuid import uuid4

from playwright.sync_api import expect


def _sign_in(page, password):
    page.get_by_label('Username').fill('admin')
    page.get_by_label('Password').fill(password)
    page.get_by_role('button', name='Sign in').click()


def check_preview(browser, page, url, password, profile_id, captures=None):
    """Use a fresh OBS cookie jar. The caller supplies one existing mock profile."""
    second = 'obs-' + uuid4().hex
    api = url + '/api/v1/cameras'
    creds = base64.b64encode(('admin:' + password).encode()).decode()
    auth = {'Authorization': 'Basic ' + creds}
    created = page.request.post(api, headers=auth, data={
        'id': second, 'name': 'OBS second camera', 'backendType': 'mock',
        'defaultStepSize': 1, 'maxFrames': 10, 'movementThreshold': 0.1,
    })
    assert created.status == 201
    guided = browser.new_context(viewport={'width': 1280, 'height': 850})
    obs = browser.new_context(viewport={'width': 960, 'height': 540})
    errors = []

    def capture(view, name):
        if captures is not None:
            directory = Path(captures)
            directory.mkdir(parents=True, exist_ok=True)
            view.screenshot(path=directory / name, animations='disabled')

    try:
        display = guided.new_page()
        display.on('pageerror', lambda error: errors.append(str(error)))
        display.goto(url + '/cameras/' + quote(profile_id, safe='') + '/live-view')
        _sign_in(display, password)
        expect(display.get_by_text('640 × 480', exact=False)).to_be_visible(timeout=20000)
        display.get_by_label('Crop aspect').select_option('1:1')
        display.get_by_label('Grid', exact=True).select_option('Thirds')
        for width, height in [(1280, 850), (390, 844)]:
            display.set_viewport_size({'width': width, 'height': height})
            display.wait_for_function("""() => {
              const view = document.querySelector('.guided-stage').getBoundingClientRect();
              const img = document.querySelector('.preview-image').getBoundingClientRect();
              const crop = document.querySelector('.preview-guides > rect').getBoundingClientRect();
              return img.width > 0 && Math.abs(img.width/img.height - 4/3) < 0.01
                && Math.abs(img.left + img.width/2 - view.left - view.width/2) < 2
                && Math.abs(crop.width - crop.height) < 2 && Math.abs(crop.height - img.height) < 2;
            }""")
            capture(display, 'guided-preview-desktop.png' if width == 1280 else 'guided-preview-narrow.png')

        source = obs.new_page()
        source.on('pageerror', lambda error: errors.append(str(error)))
        source.goto(url + '/obs?' + urlencode([('camera',profile_id),('camera',second)]))
        expect(source).to_have_url(url + '/obs/login')
        assert obs.request.get(url + '/obs/session').status == 401
        _sign_in(source, password)
        expect(source.locator('.clean-stage img:visible')).to_have_count(2,timeout=20000)
        expect(source.locator('nav, .preview-guides, .preview-metrics, button')).to_have_count(0)
        capture(source, 'obs-two-cameras.png')
        assert obs.request.get(api, headers={'Accept':'application/json'}, max_redirects=0).status == 401
        source.reload()
        expect(source.locator('.clean-stage img:visible')).to_have_count(2, timeout=20000)
        display.get_by_role('button',name='Stop preview').click()
        capture = api + '/' + quote(profile_id, safe='') + '/capture'
        assert page.request.post(capture, headers=auth).status == 409
        source.close()
        deadline = time.monotonic() + 12
        while True:
            status = page.request.post(capture, headers=auth).status
            if status == 200:
                break
            assert status == 409 and time.monotonic() < deadline
            time.sleep(.25)
        assert not errors, errors
    finally:
        guided.close()
        obs.close()
        deadline = time.monotonic() + 12
        while True:
            status = page.request.delete(api + '/' + second, headers=auth).status
            if status in (204,404):
                break
            assert status == 409 and time.monotonic() < deadline
            time.sleep(.25)
