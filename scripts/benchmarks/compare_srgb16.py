"""Paired fresh sRGB16 imports. Run on Linux from the repository root."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import platform
from statistics import median
import subprocess

PACKAGE = 'com.photographer.focusstack.cr3.benchmark.'
METHODS = {'imageio': 'importDefaultRgb16ViaImageIo', 'java': 'importCameraSrgb16Direct',
           'fiji': 'importFijiColor'}
ARMS = ['libraw', 'imageio', 'npm-array', 'java', 'npm-file', 'fiji']
SAMPLES = ['sample.cr3', 'sample-iso-high.cr3', 'eosr-iso-low.cr3']
JVM = ['-Xms64m', '-Xmx1g', '-XX:ActiveProcessorCount=4']
COMPACT_JVM = ['-Xms64m', '-Xmx224m', '-XX:ActiveProcessorCount=4']
G1_JVM = ['-Xms256m', '-Xmx1g', '-XX:ActiveProcessorCount=4', '-XX:+UseG1GC',
          '-XX:-G1UseAdaptiveIHOP', '-XX:InitiatingHeapOccupancyPercent=80']
ROUNDS, WARMUP, COUNT = 5, 5, 7


def measure(values, peak):
    if not values or any(not math.isfinite(x) or x <= 0 for x in [*values, peak]):
        raise ValueError('Missing or invalid timing or peak RSS')
    return dict(ms=median(values), rss_kib=peak)


def parse_jmh(result, count):
    primary = result['primaryMetric']
    other = result['secondaryMetrics']
    values, = primary['rawData']
    if result['mode'] != 'ss' or primary['scoreUnit'] != 'ms/op' or len(values) != count:
        raise ValueError('Expected one single-shot observation per import')
    return dict(**measure(values, max(other['peakRSS']['rawData'][0])),
                allocated_b=other['gc.alloc.rate.norm']['score'],
                heap_used_b=max(other['heapUsed']['rawData'][0]))


def paired(rows, arm):
    times = [r[arm]['ms']/r['libraw']['ms'] for r in rows]
    rss = [r[arm]['rss_kib']/r['libraw']['rss_kib'] for r in rows]
    return dict(median_time_ratio=median(times), worst_time_ratio=max(times),
                worst_rss_ratio=max(rss), passed=len(rows) == ROUNDS
                and max(times) <= 0.8 and max(rss) < 1)


def run(cmd, env, log):
    with log.open('w') as stream:
        subprocess.run(cmd, check=True, env=env, stdout=stream)
    return [json.loads(line) for line in log.read_text().splitlines() if line.startswith('{')]


def signature(row):
    if row['channels'] != 3 or row['bits'] != 16 or row.get('reuse_destination'):
        raise ValueError('Expected fresh RGB16')
    return row['width'], row['height'], row['fnv1a64']


def compare(args, sample, env):
    folder = args.output / sample
    folder.mkdir(parents=True, exist_ok=True)
    file = args.samples / sample
    opts = ['--input', str(file), '--checksum']
    checks = {}
    for arm in METHODS:
        if arm == 'fiji':
            row, = run(['java', *args.jvm, '-cp', args.jar, PACKAGE+'FijiImportCheck', str(file)],
                       env, folder / 'fiji.check')
            checks[arm] = signature(row)
            continue
        flags = ['--mode', 'default'] if arm == 'imageio' else [
            '--mode', 'rgb16camera-srgb', '--memory-mode', 'FAST', '--workers', '4']
        row, = run(['java', *args.jvm, '-cp', args.jar, PACKAGE+'Cr3ImportProbe', *flags, *opts,
                    '--warmup', '0', '--iterations', '1'], env, folder / (arm+'.check'))
        checks[arm] = signature(row)
    # All three fixtures are upright captures with calibrated camera styles.
    if checks['fiji'] != checks['java']:
        raise ValueError(f'Fiji composite and camera RGB16 output differ for {sample}')
    if checks['imageio'] != checks['java']:
        raise ValueError(f'ImageIO and camera RGB16 output differ for {sample}')
    rows = []
    for index in range(ROUNDS):
        record = {}
        for arm in ARMS[index:] + ARMS[:index]:
            prefix = folder / f'{index}-{arm}'
            print(sample, index+1, arm, flush=True)
            if arm in METHODS:
                path = prefix.with_suffix('.json')
                run(['java', '-cp', args.jar, 'org.openjdk.jmh.Main',
                     'Cr3ImageImportBenchmark.'+METHODS[arm]+'$', '-p', 'sample='+sample,
                     '-bm', 'ss', '-tu', 'ms', '-f', '1', '-wi', str(WARMUP), '-i', str(COUNT),
                     '-jvmArgs', ' '.join(args.jvm), '-prof', 'gc', '-prof', PACKAGE+'ImportMemoryProfiler',
                     '-foe', 'true', '-rf', 'json', '-rff', str(path)], env, prefix.with_suffix('.log'))
                result, = json.loads(path.read_text())
                record[arm] = parse_jmh(result, COUNT)
            else:
                cmd = [args.native, '--mode', 'rgb16', '--transfer', 'srgb', '--quality', '0']
                if arm.startswith('npm'):
                    cmd = ['node', 'cr3-browser/bench/import.mjs', '--mode', 'default', '--workers', '4']
                    if arm == 'npm-file':
                        cmd.append('--file')
                data = run([*cmd, *opts, '--warmup', str(WARMUP), '--iterations', str(COUNT)],
                           env, prefix.with_suffix('.jsonl'))
                key = 'libraw' if arm == 'libraw' else 'java'
                if len(data) != COUNT or any(r['transfer'] != 'srgb' or
                        signature(r) != checks.setdefault(key, signature(r)) for r in data):
                    raise ValueError(f'Invalid or inconsistent output for {sample} {arm}')
                record[arm] = measure([r['total_ms'] for r in data], max(r['maxrss_kb'] for r in data))
            width, height, _ = checks[arm if arm in checks else 'java']
            record[arm]['pixel_bytes'] = width * height * 6
        rows.append(record)
        (folder/'rounds.json').write_text(json.dumps(rows, indent=2))
    results = {arm: paired(rows, arm) for arm in ARMS[1:]}
    for arm, values in results.items():
        print(sample, arm, values, flush=True)
    return results


def report(results, passed):
    lines = ['## Fresh sRGB16 imports', '',
             f'**Both targets for all inputs and paths: {passed}**', '',
             'Ratios to LibRaw. Each round uses seven imports after five warmups. '
             'Worst time must be ≤ 0.80 and worst peak RSS < 1.00 across five rounds.', '',
             '| Capture | Path | Median time ratio | Worst time ratio | Worst RSS ratio | Pass |',
             '|---|---|---:|---:|---:|---|']
    for sample, arms in results.items():
        for arm, v in arms.items():
            lines.append(f"| {sample} | {arm} | {v['median_time_ratio']:.4f} | "
                         f"{v['worst_time_ratio']:.4f} | {v['worst_rss_ratio']:.4f} | {v['passed']} |")
    return '\n'.join(lines) + '\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar')
    parser.add_argument('native')
    parser.add_argument('--samples', type=Path, default=Path('canon-cr3-imageio/src/test/resources/samples'))
    parser.add_argument('--output', type=Path, default=Path('target/srgb16'))
    profiles = parser.add_mutually_exclusive_group()
    profiles.add_argument('--compact', action='store_true',
                          help='Use a 224 MiB Java heap and mmap large glibc allocations in all engines')
    profiles.add_argument('--g1', action='store_true',
                          help='Use a 256 MiB initial G1 heap with a 1 GiB limit and fixed 80% IHOP. '
                               'Apply the compact glibc settings to all engines.')
    args = parser.parse_args()
    args.jvm = COMPACT_JVM if args.compact else G1_JVM if args.g1 else JVM
    args.output.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ, OMP_NUM_THREADS='4', OMP_THREAD_LIMIT='4', OMP_DYNAMIC='FALSE',
               PHOTOGRAPHER_SAMPLES_DIR=str(args.samples.resolve()))
    if args.compact or args.g1:
        env['MALLOC_MMAP_THRESHOLD_'] = '131072'
    info = dict(platform=platform.platform(), jvm=args.jvm, mmap_threshold=env.get('MALLOC_MMAP_THRESHOLD_'),
                rounds=ROUNDS, warmup=WARMUP, count=COUNT,
                sha256={s: hashlib.sha256((args.samples/s).read_bytes()).hexdigest() for s in SAMPLES})
    for cmd in [['git', 'rev-parse', 'HEAD'], ['node', '--version'], ['java', '-version'], [args.native, '--version']]:
        info[cmd[0]] = subprocess.check_output(cmd, text=True, stderr=subprocess.STDOUT).strip()
    (args.output/'environment.json').write_text(json.dumps(info, indent=2))
    results = {sample: compare(args, sample, env) for sample in SAMPLES}
    passed = all(v['passed'] for group in results.values() for v in group.values())
    (args.output/'summary.json').write_text(json.dumps(dict(passed=passed, results=results), indent=2))
    label = 'Compact (224 MiB heap, glibc mmap threshold 128 KiB)' if args.compact else 'Standard (1 GiB heap)'
    if args.g1:
        label = 'G1 (256 MiB initial, 1 GiB maximum, fixed 80% IHOP, glibc mmap threshold 128 KiB)'
    (args.output/'report.md').write_text(f'# {label}\n\n' + report(results, passed), encoding='utf-8')
    print('All fresh sRGB16 targets met:', passed)


if __name__ == '__main__':
    main()
