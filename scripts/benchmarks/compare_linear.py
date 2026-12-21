"""Paired, full camera RGB16 imports with linear transfer and reusable destinations."""
import argparse
import json
import os
from pathlib import Path
from statistics import median
import subprocess
import tempfile

from compare_imports import PROBE, SAMPLES, run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('classpath')
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--iterations', type=int, default=3)
    parser.add_argument('--warmup', type=int, default=3)
    parser.add_argument('--samples', nargs='+', default=['sample', 'sample-iso-high', 'eosr-iso-low'])
    parser.add_argument('--output', type=Path, default=Path('target/linear.jsonl'))
    args = parser.parse_args()
    if min(args.rounds, args.iterations, args.warmup) < 1:
        parser.error('Positive counts required for reusable imports')
    workers = '4' if len(os.sched_getaffinity(0)) >= 4 else '2'
    env = dict(os.environ, MALLOC_ARENA_MAX='2')
    probe = ['java', '-Xms64m', '-Xmx1g', '-XX:ActiveProcessorCount='+workers,
             '-cp', args.classpath, PROBE, '--memory-mode', 'FAST', '--reuse-destination']
    engines = {'java': probe, 'npm': ['node', 'cr3-browser/bench/import.mjs', '--reuse', '--file']}
    args.output.parent.mkdir(exist_ok=True, parents=True)
    with args.output.open('w') as stream, tempfile.TemporaryDirectory() as tmp:
        ppm = str(Path(tmp) / 'java.ppm')
        for name in args.samples:
            path = str(SAMPLES / (name+'.cr3'))
            opts = ['--input', path, '--workers', workers, '--mode', 'rgb16camera-linear', '--checksum']
            hashes = {}
            dimensions = set()
            ratios = []
            for r in range(args.rounds):
                result = {}
                for engine in (list(engines) if r % 2 == 0 else reversed(engines)):
                    rows = run(engines[engine], opts+['--warmup', str(args.warmup),
                               '--iterations', str(args.iterations)], env)
                    if len(rows) != args.iterations:
                        raise ValueError('Incomplete measurements')
                    for row in rows:
                        print(json.dumps(dict(row, arm=engine, round=r)), file=stream, flush=True)
                        dimensions.add((row['width'], row['height'], row['channels'], row['bits']))
                        if len(dimensions) != 1 or hashes.setdefault(engine, row['fnv1a64']) != row['fnv1a64']:
                            raise ValueError('Dimension mismatch or unstable output')
                    result[engine] = (median(row['total_ms'] for row in rows),
                                      max(row['maxrss_kb'] for row in rows)/1024)
                ratios.append([a/b for a, b in zip(result['java'], result['npm'])])
                print(name, r, 'ms and peak MiB', result, flush=True)
            time, rss = map(max, zip(*ratios))
            print(name, f'worst Java/npm time={time:.4f} RSS={rss:.4f} speed and memory met={time <= 1 and rss < 1}', flush=True)
            run(probe[:-1], opts+['--warmup', '0', '--iterations', '1', '--dump', ppm], env)
            quality, = run(['node', 'cr3-browser/bench/quality.mjs'], [path, ppm, workers], env)
            print(json.dumps(quality), flush=True)
            print(json.dumps(quality), file=stream, flush=True)
            if quality['different'] or len(set(hashes.values())) != 1:
                raise ValueError(f'Java/npm pixel mismatch for {name}')


if __name__ == '__main__':
    main()
