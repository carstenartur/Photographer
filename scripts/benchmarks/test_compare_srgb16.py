import unittest

from compare_imports import check_defaults
from profile_srgb16 import counts, EVENTS

from compare_srgb16 import ROUNDS, measure, paired, parse_jmh, signature


class FreshImports(unittest.TestCase):
    def setUp(self):
        self.rows = [dict(libraw=measure([100], 100), java=measure([80], 99)) for _ in range(ROUNDS)]

    def test_default_development_requires_an_exact_reference(self):
        check_defaults('same', {1}, {1}, {1}, lambda: self.fail('unexpected legacy read'))
        check_defaults('transition', {2}, {1}, {1}, lambda: {2})
        for base, head in [({3}, {1}), ({1, 2}, {1}), ({1}, {2}), ({1}, {1, 2})]:
            with self.assertRaises(ValueError):
                check_defaults('bad', base, head, {1}, lambda: {2})

    def test_perf_requires_real_hardware_events(self):
        metrics = {e + ':u': dict(scoreUnit='#/op', score=25) for e in EVENTS}
        result = dict(secondaryMetrics=metrics)
        self.assertEqual(counts(result)['cycles'], 25)
        for value in (0, -1, 'NaN', float('nan')):
            metrics['cycles:u']['score'] = value
            with self.assertRaises(ValueError):
                counts(result)
        metrics['task-clock:u'] = metrics.pop('cycles:u')
        with self.assertRaises(ValueError):
            counts(result)

    def test_exact_time_target_and_strict_memory(self):
        self.assertTrue(paired(self.rows, 'java')['passed'])
        self.rows[0]['java']['rss_kib'] = 100
        self.assertFalse(paired(self.rows, 'java')['passed'])

    def test_no_round_can_hide_a_miss(self):
        self.assertFalse(paired(self.rows[:-1], 'java')['passed'])
        self.rows[-1]['libraw']['ms'] = 99
        self.assertFalse(paired(self.rows, 'java')['passed'])

    def test_jmh_uses_iteration_median_and_fork_peak(self):
        result = dict(mode='ss', primaryMetric=dict(scoreUnit='ms/op', rawData=[[1, 100, 2]]),
                      secondaryMetrics={'peakRSS': dict(rawData=[[2, 4, 5]]),
                                        'heapUsed': dict(rawData=[[1, 2, 1]]),
                                        'gc.alloc.rate.norm': dict(score=42)})
        self.assertEqual(parse_jmh(result, 3), dict(ms=2, rss_kib=5, heap_used_b=2, allocated_b=42))
        with self.assertRaises(ValueError):
            parse_jmh(result, 4)

    def test_reject_invalid_measurement_or_reuse(self):
        for value in [float('nan'), 0, -1]:
            with self.assertRaises(ValueError):
                measure([value], 123)
        with self.assertRaises(ValueError):
            signature(dict(channels=3, bits=16, reuse_destination=True))


if __name__ == '__main__':
    unittest.main()
