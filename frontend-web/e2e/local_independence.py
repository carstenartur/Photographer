"""Packaged local-runtime and camera-independence browser acceptance helpers."""

import base64
from contextlib import contextmanager
from hashlib import sha256
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
import time
from urllib.parse import parse_qs, urlsplit
import urllib.request
from uuid import uuid4
import zipfile

from playwright.sync_api import expect


def authorization(password):
    token = base64.b64encode(('admin:' + password).encode()).decode()
    return {'Authorization': 'Basic ' + token, 'Accept': 'application/json'}


def sign_in(page, password):
    page.get_by_label('Username').fill('admin')
    page.get_by_label('Password').fill(password)
    page.get_by_role('button', name='Sign in').click()


def screenshot(page, directory, name):
    if directory:
        directory.mkdir(parents=True, exist_ok=True)
        page.screenshot(path=directory / name, animations='disabled', full_page=True)


class LocalOnlyBrowser:
    """Apply an exact application-origin allowlist to every test context, including OBS."""

    def __init__(self, browser, url):
        self.browser = browser
        origin = urlsplit(url)
        self.origins = {(origin.scheme, origin.netloc),
                        ('wss' if origin.scheme == 'https' else 'ws', origin.netloc)}
        self.denied_origins = set()

    def new_context(self, **options):
        context = self.browser.new_context(service_workers='block', **options)

        def allowed(address):
            parsed = urlsplit(address)
            if (parsed.scheme, parsed.netloc) in self.origins:
                return True
            self.denied_origins.add(parsed.scheme + '://' + parsed.netloc)
            return False

        def route(request):
            if allowed(request.request.url):
                request.continue_()
            else:
                request.abort('blockedbyclient')

        def websocket(request):
            if allowed(request.url):
                request.connect_to_server()
            else:
                request.close()

        context.route('**/*', route)
        context.route_web_socket('**/*', websocket)
        return context

    def close(self):
        self.browser.close()


class LocalApplication:
    """A real Java process, launched outside its persistent data directory."""

    def __init__(self, jar, java, directory, artifacts):
        self.jar = jar.resolve()
        self.java = java
        self.directory = Path(directory)
        self.artifacts = artifacts.resolve()
        self.password = secrets.token_urlsafe(24)
        self.process = None
        self.log = None
        self.starts = 0
        with socket.socket() as port:
            port.bind(('127.0.0.1', 0))
            self.port = port.getsockname()[1]
        self.url = f'http://127.0.0.1:{self.port}'

    def start(self):
        self.starts += 1
        self.artifacts.mkdir(parents=True, exist_ok=True)
        self.log = (self.artifacts / f'local-application-{self.starts}.log').open('w')
        env = dict(os.environ, FOCUSSTACK_SECURITY_ADMIN_PASSWORD=self.password,
                   PHOTOGRAPHER_DATA_DIR=str(self.directory / 'persisted'),
                   CAMERA_MOCK_ENABLED='true', FOCUSSTACK_CAMERA_MOCK_ENABLED='true',
                   FOCUSSTACK_FRESNEL_ENABLED='true', FOCUSSTACK_FRESNEL_TRUST_PRIVATE_NETWORK='true')
        self.process = subprocess.Popen([
            self.java, '-Djava.awt.headless=true', '-jar', str(self.jar),
            '--spring.profiles.active=local', f'--server.port={self.port}',
        ], cwd=self.directory, env=env, stdout=self.log, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(f'Packaged Java application exited: {self.process.returncode}')
            try:
                ready = urllib.request.Request(self.url + '/api/v1/cameras', headers=authorization(self.password))
                with urllib.request.urlopen(ready, timeout=2) as reply:
                    if reply.status == 200:
                        return
            except OSError:
                pass
            time.sleep(.25)
        raise RuntimeError('Packaged Java application did not become ready in 120 seconds')

    def stop(self):
        try:
            if self.process:
                self.process.terminate()
                try:
                    self.process.wait(timeout=45)
                except subprocess.TimeoutExpired:
                    self.process.kill()
                    self.process.wait(timeout=5)
                    raise AssertionError('Packaged application did not complete graceful shutdown')
        finally:
            self.process = None
            if self.log:
                self.log.close()
                self.log = None

    def restart(self):
        self.stop()
        self.start()


@contextmanager
def local_app(jar, java, artifacts):
    with TemporaryDirectory(prefix='photographer-browser-') as directory:
        app = LocalApplication(jar, java, directory, artifacts)
        try:
            app.start()
            yield app
        finally:
            app.stop()


def check_recipes(page, url, password, camera_id, captures):
    page.get_by_role('link', name='Recipes', exact=True).click()
    page.get_by_role('combobox', name='Camera').select_option(camera_id)
    click_with_status_retry(page, page.get_by_role('button', name='Check camera capabilities'),
                            url + '/api/v1/capture-recipes/capabilities/' + camera_id, 'GET', 200)
    expect(page.get_by_role('status')).to_contain_text('available, current 0 EV')
    page.get_by_label('Recipe name').fill('Browser exposure sequence')
    page.get_by_label('Minimum repeat interval (seconds)').fill('0')
    page.get_by_label('EV offset 1', exact=True).fill('-1')
    page.get_by_role('button', name='Add step', exact=True).click()
    page.get_by_role('button', name='Add step', exact=True).click()
    page.get_by_label('EV offset 3', exact=True).fill('1')
    with page.expect_response(lambda reply: reply.request.method == 'POST'
                              and reply.url == url + '/api/v1/capture-recipes') as saved:
        page.get_by_role('button', name='Save recipe', exact=True).click()
    assert saved.value.status == 201
    recipe_id = saved.value.json()['id']
    expect(page.get_by_role('button', name='Start Browser exposure sequence')).to_be_enabled()
    click_with_status_retry(page, page.get_by_role('button', name='Start Browser exposure sequence'),
                            url + f'/api/v1/capture-recipes/{recipe_id}/runs', 'POST', 202)
    expect(page.get_by_text('COMPLETED · 3/3 originals', exact=False)).to_be_visible(timeout=30000)
    expect(page.get_by_role('button', name=re.compile('Download original '))).to_have_count(3)
    reply = page.request.get(url + '/api/v1/capture-recipes/runs', headers=authorization(password))
    assert reply.status == 200
    run = next(run for run in reply.json() if run['recipe']['name'] == 'Browser exposure sequence')
    state = page.request.get(url + '/api/v1/capture-recipes/runs/' + run['id'],
                             headers=authorization(password)).json()
    assert [frame['acknowledgedEv'] for frame in state['frames']] == [-1, 0, 1]
    assert len({frame['sha256'] for frame in state['frames']}) == 3
    capability = page.request.get(url + '/api/v1/capture-recipes/capabilities/' + camera_id,
                                  headers=authorization(password)).json()
    assert capability['exposure']['currentEv'] == 0
    with page.expect_download() as download:
        page.get_by_role('button', name='Download original ' + state['frames'][0]['fileName'], exact=True).click()
    assert sha256(Path(download.value.path()).read_bytes()).hexdigest() == state['frames'][0]['sha256']
    for width, height, name in [(1280, 850, 'recipes-desktop.png'), (390, 844, 'recipes-phone.png')]:
        page.set_viewport_size({'width': width, 'height': height})
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
        screenshot(page, captures, name)
    page.reload()
    sign_in(page, password)
    expect(page.get_by_text('COMPLETED · 3/3 originals', exact=False)).to_be_visible()
    page.get_by_role('button', name='Open Browser exposure sequence').click()
    expect(page.get_by_role('button', name=re.compile('Download original '))).to_have_count(3)
    page.set_viewport_size({'width': 1152, 'height': 810})
    return {'camera_id': camera_id, 'run_id': run['id'], 'frames': state['frames']}


def click_with_status_retry(page, button, endpoint, method, expected):
    """A footer status read may briefly own DIRECT_CONTROL; active workflows must still fail."""
    for _attempt in range(5):
        with page.expect_response(lambda reply: reply.url == endpoint and reply.request.method == method) as pending:
            button.click()
        reply = pending.value
        if reply.status == expected:
            return
        assert reply.status == 409 and reply.json().get('workflowType') == 'DIRECT_CONTROL', \
            f'Unexpected camera operation response: HTTP {reply.status}'
        page.wait_for_timeout(150)
    raise AssertionError('A short camera status read did not release ownership')


@contextmanager
def original_camera(fixture):
    """A loopback CCAPI fixture server; browser and application responses stay real."""
    data = fixture.read_bytes()
    contents = '/ccapi/ver100/contents'
    card = contents + '/sd'
    folder = card + '/100CANON'
    original = folder + '/control.CR3'

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_args):
            pass

        def do_GET(self):
            request = urlsplit(self.path)
            query = parse_qs(request.query)
            if request.path == original and not query:
                extent = re.fullmatch(r'bytes=(\d+)-(\d+)', self.headers.get('Range', ''))
                assert extent, 'Original transfers must be bounded range requests'
                first, last = map(int, extent.groups())
                last = min(last, len(data) - 1)
                assert 0 <= first <= last < len(data)
                result = data[first:last + 1]
                self.send_response(206)
                self.send_header('Content-Type', 'application/octet-stream')
                self.send_header('Content-Length', str(len(result)))
                self.send_header('Content-Range', f'bytes {first}-{last}/{len(data)}')
            else:
                if request.path == '/ccapi':
                    value = {'ver100': [{'url': contents, 'get': True}]}
                elif request.path == contents:
                    value = {'path': [card]}
                elif request.path == card:
                    value = {'path': [folder]}
                elif request.path == folder:
                    value = {'contentsnumber': 1, 'pagenumber': 1} if query.get('kind') == ['number'] else {'path': [original]}
                elif request.path == original and query.get('kind') == ['info']:
                    value = {'filesize': len(data), 'lastmodifieddate': '20261201T120000'}
                else:
                    self.send_error(404)
                    return
                result = json.dumps(value).encode()
                self.send_response(200)
                self.send_header('Content-Type', 'application/json')
                self.send_header('Content-Length', str(len(result)))
            self.end_headers()
            self.wfile.write(result)

    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    worker = Thread(target=server.serve_forever, daemon=True)
    worker.start()
    try:
        yield f'http://127.0.0.1:{server.server_port}', data
    finally:
        server.shutdown()
        server.server_close()
        worker.join(timeout=5)


def check_original_import(page, url, password, fixture, captures):
    auth = authorization(password)
    with original_camera(fixture) as (camera_url, source):
        camera_id = 'original-' + uuid4().hex
        reply = page.request.post(url + '/api/v1/cameras', headers=auth, data={
            'id': camera_id, 'name': 'CCAPI fixture camera', 'backendType': 'canon-ccapi', 'host': camera_url,
            'defaultStepSize': 1, 'maxFrames': 10, 'movementThreshold': .1})
        assert reply.status == 201
        page.goto(url + f'/cameras/{camera_id}/imports')
        sign_in(page, password)
        page.get_by_role('button', name='Browse card').click()
        page.get_by_role('button', name='Import control.CR3', exact=True).click()
        expect(page.get_by_role('button', name='Download original', exact=True)).to_be_visible(timeout=30000)
        result = page.request.get(url + '/api/v1/imports', headers=auth).json()
        imported = next(item for item in result if item['camera'] == camera_id)
        assert imported['state'] == 'VERIFIED' and imported['sha256'] == sha256(source).hexdigest()
        original = page.request.get(url + '/api/v1/imports/' + imported['id'] + '/original', headers=auth)
        assert original.status == 200 and original.body() == source
        screenshot(page, captures, 'original-import.png')
        page.get_by_role('link', name='Inspect RAW frames', exact=True).click()
        expect(page.get_by_text('Frame 1 of 3', exact=False)).to_be_visible()
        expect(page.get_by_role('img', name='Preview of track 0, frame 1')).to_be_visible()
        page.get_by_role('button', name='Frame 3', exact=True).click()
        expect(page.get_by_role('img', name='Preview of track 0, frame 3')).to_be_visible()
        page.get_by_label('Export format').select_option('CRX')
        with page.expect_download() as download:
            page.get_by_role('button', name='Download frame', exact=True).click()
        raw_base = url + '/api/v1/imports/' + imported['id'] + '/raw-frames'
        sample = page.request.get(raw_base + '/samples?track=0&start=2&limit=1', headers=auth).json()[0]
        assert Path(download.value.path()).read_bytes() == source[sample['offset']:sample['offset'] + sample['bytes']]
        page.get_by_label('Go to frame').fill('2')
        page.get_by_label('Export through frame').fill('3')
        page.get_by_label('Export format').select_option('TIFF')
        with page.expect_download() as download:
            page.get_by_role('button', name='Download range as ZIP').click()
        with zipfile.ZipFile(download.value.path()) as archive:
            assert len(archive.namelist()) == 2
            assert all(archive.read(name)[:4] in (b'II*\0', b'MM\0*') for name in archive.namelist())
        page.get_by_label('Sensor track').select_option('1')
        expect(page.get_by_text('Frame 1 of 1', exact=False)).to_be_visible()
        expect(page.get_by_role('option', name='Developed PNG')).to_have_count(0)
        page.get_by_label('Sensor track').select_option('0')
        for width, height, name in [(1280, 850, 'raw-desktop.png'), (390, 844, 'raw-phone.png')]:
            page.set_viewport_size({'width': width, 'height': height})
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth')
            screenshot(page, captures, name)
    return {'id': imported['id'], 'sha256': imported['sha256']}


def check_after_restart(page, app, state, imported, captures):
    page.goto(app.url + '/capture-recipes')
    sign_in(page, app.password)
    expect(page.get_by_text('COMPLETED · 3/3 originals', exact=False)).to_be_visible()
    page.get_by_role('button', name='Open Browser exposure sequence').click()
    expect(page.get_by_role('button', name=re.compile('Download original '))).to_have_count(3)
    auth = authorization(app.password)
    cameras = page.request.get(app.url + '/api/v1/cameras', headers=auth).json()
    assert any(camera['id'] == state['camera_id'] for camera in cameras)
    run = page.request.get(app.url + '/api/v1/capture-recipes/runs/' + state['run_id'], headers=auth).json()
    assert run['frames'] == state['frames'] and run['status'] == 'COMPLETED'
    original = page.request.get(app.url + '/api/v1/imports/' + imported['id'] + '/original', headers=auth)
    assert original.status == 200 and sha256(original.body()).hexdigest() == imported['sha256']
    assert not (app.directory / 'data').exists(), 'The application created a fallback data directory'
    assert (app.directory / 'persisted/database/photographer.mv.db').is_file()
    screenshot(page, captures, 'recipes-after-restart.png')
