import subprocess
import unittest
from unittest.mock import patch

import safari


class SimulatorTest(unittest.TestCase):
    command = ('xcrun', 'simctl', 'openurl', 'simulator')

    @patch('safari.time.sleep')
    @patch('safari.run')
    def test_retries_only_simulator_timeouts(self, run, sleep):
        run.side_effect = [subprocess.CompletedProcess([], 1, stderr='code=60'),
                           subprocess.TimeoutExpired([], 90), subprocess.CompletedProcess([], 0)]
        safari.launch(self.command, '/test/safari.html')
        self.assertEqual(3, run.call_count)
        self.assertEqual(2, sleep.call_count)

    @patch('safari.run', return_value=subprocess.CompletedProcess([], 1, stderr='invalid device'))
    def test_other_errors_fail_immediately(self, run):
        with self.assertRaises(subprocess.CalledProcessError):
            safari.launch(self.command, '/test/safari.html')
        run.assert_called_once()

    @patch('safari.server', create=True)
    @patch('safari.launch')
    def test_stale_success_cannot_mask_failure(self, launch, server):
        def send(*args):
            safari.results.put(('/result/stale', {'ok': True}))
            safari.results.put(('/result/' + safari.active, {'ok': False}))
        launch.side_effect = send
        with self.assertRaises(RuntimeError):
            safari.check('raw', *self.command)

    @patch('safari.server', create=True)
    @patch('safari.launch')
    def test_mobile_full_mode_keeps_query_and_uses_unique_tokens(self, launch, server):
        from urllib.parse import parse_qs, urlsplit
        server.server_port = 8080
        tokens = []

        def send(command, url):
            query = parse_qs(urlsplit(url).query, keep_blank_values=True)
            self.assertIn('full', query)
            token, = query['run']
            tokens.append(token)
            safari.results.put(('/result/' + token, {'ok': True}))

        launch.side_effect = send
        for label in ('phone', 'tablet'):
            safari.check(label, *self.command, query='?full')
        self.assertEqual(2, len(set(tokens)))

    @patch('safari.ready.wait', return_value=True)
    @patch('safari.run', return_value=subprocess.CompletedProcess([], 1, stderr='code=60'))
    def test_http_probe_can_arrive_after_simctl_times_out(self, run, wait):
        safari.launch(self.command, '/ready')
        run.assert_called_once()
        wait.assert_called_once_with(5)
