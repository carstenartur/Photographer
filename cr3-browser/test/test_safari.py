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
        safari.launch(self.command, '/ready')
        self.assertEqual(3, run.call_count)
        self.assertEqual(2, sleep.call_count)

    @patch('safari.run', return_value=subprocess.CompletedProcess([], 1, stderr='invalid device'))
    def test_other_errors_fail_immediately(self, run):
        with self.assertRaises(subprocess.CalledProcessError):
            safari.launch(self.command, '/ready')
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
