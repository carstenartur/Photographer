"""Measure hardware events separately from the fresh import latency gate."""
import argparse
import json
import math
import os
from pathlib import Path
import subprocess

from compare_srgb16 import COUNT, JVM, METHODS, SAMPLES, WARMUP

EVENTS = ('cycles', 'instructions', 'cache-misses')


def counts(result):
    metrics = result['secondaryMetrics']
    values = {}
    for event in EVENTS:
        candidates = [m for name, m in metrics.items() if name in (event, event + ':u')]
        if len(candidates) != 1:
            raise ValueError(f'No unambiguous counter for {event}')
        metric, = candidates
        value = metric['score']
        if (metric['scoreUnit'] != '#/op' or not isinstance(value, (float, int))
                or not math.isfinite(value) or value < 0 or (value == 0 and event != 'cache-misses')):
            raise ValueError(f'Invalid counter for {event}')
        values[event] = value
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar')
    parser.add_argument('--output', type=Path, default=Path('target/srgb16/perfnorm'))
    parser.add_argument('--samples', type=Path, default=Path('canon-cr3-imageio/src/test/resources/samples'))
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, PHOTOGRAPHER_SAMPLES_DIR=str(args.samples.resolve()), LC_ALL='C')
    summary = args.output / 'counters.json'
    summary.unlink(missing_ok=True)
    measured = {}
    for arm, method in METHODS.items():
        for sample in SAMPLES:
            path = args.output / f'{arm}-{sample}.json'
            command = ['java', '-cp', args.jar, 'org.openjdk.jmh.Main',
                       'Cr3ImageImportBenchmark.' + method + '$', '-p', 'sample=' + sample,
                       '-bm', 'avgt', '-tu', 'ms', '-f', '1', '-wi', str(WARMUP), '-i', str(COUNT),
                       '-jvmArgs', ' '.join(JVM), '-prof', 'perfnorm:events=' + ','.join(EVENTS),
                       '-foe', 'true', '-rf', 'json', '-rff', str(path)]
            with path.with_suffix('.log').open('w') as log:
                subprocess.run(command, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
            result, = json.loads(path.read_text())
            measured.setdefault(sample, {})[arm] = counts(result)
            print(sample, arm, measured[sample][arm], flush=True)
    summary.write_text(json.dumps(measured, indent=2) + '\n')


if __name__ == '__main__':
    main()
