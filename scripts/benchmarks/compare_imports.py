"""Fresh-file Java, npm and LibRaw probes. Run on Linux from the repository root."""
import argparse
import json
import os
from pathlib import Path
from statistics import median
import subprocess

PROBE = 'com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe'
SAMPLES = Path('canon-cr3-imageio/src/test/resources/samples')


def run(command, options, env):
    result = subprocess.run(command + options, env=env, check=True, stdout=subprocess.PIPE, text=True)
    return [json.loads(line) for line in result.stdout.splitlines() if line.startswith('{')]


def fingerprint(row):
    return tuple(row[k] for k in ('width', 'height', 'bits', 'channels', 'fnv1a64'))


def check_defaults(name, base, head, camera, legacy):
    if len(head) != 1 or head != camera:
        raise ValueError(f'ImageIO camera mismatch: {name} {head} {camera}')
    if base != head:
        # A control predating the camera default must reproduce the explicit
        # configurable pipeline on the candidate, including every pixel.
        if len(base) != 1 or base != legacy():
            raise ValueError(f'Unexpected control output: {name} {base}')
        print(f'{name} default development changed: configurable base vs camera head')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', help='classpath of control reader with Cr3ImportProbe')
    parser.add_argument('head', help='classpath of candidate reader with Cr3ImportProbe')
    parser.add_argument('native', help='compiled libraw_bench')
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--warmup', type=int, default=4)
    parser.add_argument('--iterations', type=int, default=5)
    parser.add_argument('--workers', type=int, default=4)
    parser.add_argument('--reuse-control', type=Path, help='Previous npm index.js for paired reusable RGB16 imports')
    parser.add_argument('--streaming', action='store_true',
                        help='Compare full RGB16 ImageIO, LOW_MEMORY, strip callbacks and reusable destinations')
    parser.add_argument('--npm', action='store_true', help='Compare staged npm single and parallel imports')
    parser.add_argument('--npm-control', type=Path, help='Previous staged package import probe')
    parser.add_argument('--isolated', action='store_true',
                        help='Use Serial GC and request collection before each timed Java read')
    parser.add_argument('--output', type=Path, default=Path('target/imports.jsonl'))
    parser.add_argument('--samples', nargs='+', default=['sample', 'sample-iso-high', 'eosr-iso-low'])
    args = parser.parse_args()
    if min(args.workers, args.iterations, args.rounds) < 1 or args.warmup < 0:
        parser.error('Invalid worker or trial count')
    workers = min(args.workers, len(os.sched_getaffinity(0)))
    env = dict(os.environ, OMP_NUM_THREADS=str(workers), OMP_THREAD_LIMIT=str(workers), OMP_DYNAMIC='FALSE')
    heap = ['-Xms128m', '-Xmx768m', '-XX:+UseSerialGC'] if args.isolated else ['-Xms64m', '-Xmx1g']
    java = ['java', *heap, '-XX:ActiveProcessorCount=' + str(workers), '-cp']
    engines = {'base': java + [args.base, PROBE], 'head': java + [args.head, PROBE],
               'native': [args.native]}
    if args.reuse_control:
        if args.npm or args.streaming or args.isolated or workers not in (2, 4) or args.warmup < 1:
            parser.error('Paired reuse requires 2 or 4 workers, warmup and no other modes')
        parallel = workers
        env['MALLOC_ARENA_MAX'] = '2'
        node = ['node', 'cr3-browser/bench/import.mjs', '--workers', str(workers), '--reuse']
        engines['npmBase'] = node + ['--package', str(args.reuse_control)]
        engines[f'npm{parallel}'] = node + ['--file']
    if args.npm_control and not args.npm:
        parser.error('--npm-control requires --npm')
    if args.npm:
        if args.isolated:
            parser.error('Isolated Java GC is a separate control')
        parallel = 4 if workers >= 4 else 2 if workers >= 2 else 1
        if args.npm_control:
            package = args.npm_control.parent.parent / 'target/npm/index.js'
            control = ['node', 'cr3-browser/bench/import.mjs', '--package', str(package), '--workers']
            engines['npmBase'] = control + [str(parallel)]
            # The single-worker decoder uses a separate streaming path. Compare
            # it with the same worker count on the base revision as well.
            if parallel > 1:
                engines['npmBase1'] = control + ['1']
        for count in sorted({1, parallel}):
            engines[f'npm{count}'] = ['node', 'cr3-browser/bench/import.mjs', '--workers', str(count)]
    args.output.parent.mkdir(exist_ok=True, parents=True)
    subprocess.run([args.native, '--version'], check=True)
    print(f'workers={workers} rounds={args.rounds} warmup={args.warmup} iterations={args.iterations} isolated={args.isolated}')
    with args.output.open('w') as stream:
        for name in args.samples:
            for mode in (('default',) if args.streaming or args.reuse_control else ('sensor', 'default')):
                extra = {}
                if args.reuse_control:
                    fast = ['--mode', 'rgb16camera', '--memory-mode', 'FAST', '--workers', str(workers), '--reuse-destination']
                    extra = dict(base=fast, head=fast)
                engines.pop('javaCamera', None)
                engines.pop('npmFile', None)
                # Retain the ArrayBuffer benchmark and separately measure fresh
                # Node file reads without a caller-supplied RGB16 destination.
                if args.npm and mode == 'default' and parallel > 1:
                    engines['npmFile'] = engines[f'npm{parallel}'] + ['--file']
                camera = mode == 'default' and (args.reuse_control or args.npm)
                fresh = mode == 'default' and not (args.streaming or args.reuse_control)
                if camera or fresh:
                    engines['javaCamera'] = engines['head']
                    extra['javaCamera'] = ['--mode', 'rgb16camera-srgb', '--memory-mode', 'FAST',
                                           '--workers', str(workers)]
                    if args.reuse_control:
                        extra['javaCamera'].append('--reuse-destination')
                if args.streaming:
                    low = ['--mode', 'rgb16camera', '--memory-mode', 'LOW_MEMORY']
                    extra = {'lowBase': low, 'low': low, 'strips': ['--mode', 'strips'],
                             'reuse': low + ['--reuse-destination']}
                    # Strip callbacks use the configurable development.
                    extra.update(base=['--mode', 'rgb16camera'], head=['--mode', 'rgb16camera'])
                    for arm in extra:
                        engines[arm] = engines['base' if arm in ('base', 'lowBase') else 'head']
                options = ['--input', str(SAMPLES / (name + '.cr3')), '--warmup', str(args.warmup),
                           '--iterations', str(args.iterations), '--checksum']
                results = {engine: [] for engine in engines}
                fingerprints = set()
                npm_rgb = set()
                base_defaults = set()
                for r in range(args.rounds):
                    order = list(engines)
                    for engine in order[r % len(order):] + order[:r % len(order)]:
                        native = engine == 'native'
                        flags = list(extra.get(engine, ['--mode', mode]))
                        if args.isolated and not native:
                            flags.append('--gc-between')
                        if native and mode == 'default':
                            flags = ['--mode', 'rgb16', '--transfer', 'srgb', '--quality', '0']
                        rows = run(engines[engine], options + flags, env)
                        if len(rows) != args.iterations:
                            raise ValueError(f'Unexpected record count for {engine}')
                        for row in rows:
                            print(json.dumps(dict(row, arm=engine, round=r)), file=stream, flush=True)
                            signature = fingerprint(row)
                            if engine == 'javaCamera':
                                npm_rgb.add(signature)
                            elif fresh and engine == 'base':
                                base_defaults.add(signature)
                            elif mode == 'sensor' or engine in ('base', 'head') or engine in extra:
                                fingerprints.add(signature)
                            elif engine.startswith('npm'):
                                npm_rgb.add(signature)
                        results[engine].append([median(row['total_ms'] for row in rows),
                                                median(row['cpu_ms'] for row in rows),
                                                max(row['maxrss_kb'] for row in rows)])
                if len(npm_rgb) > 1:
                    raise ValueError(f'Camera sRGB16 mismatch: {name} {npm_rgb}')
                if fresh:
                    def legacy():
                        flags = ['--input', options[1], '--warmup', '0', '--iterations', '1',
                                 '--checksum', '--mode', 'rgb16camera']
                        return {fingerprint(row) for row in run(engines['head'], flags, env)}
                    check_defaults(name, base_defaults, fingerprints, npm_rgb, legacy)
                if len(fingerprints) != 1:
                    raise ValueError(f'Output changed: {name} {mode} {fingerprints}')
                label = 'reuse' if args.reuse_control else 'configurable' if args.streaming else mode
                summary = {k: list(map(median, zip(*v))) for k, v in results.items()}
                for engine, (ms, cpu, rss) in summary.items():
                    print(f'{name} {label} {engine} {ms:.1f} ms {cpu:.1f} CPU-ms {rss/1024:.1f} MiB', flush=True)
                pairs = [('head', 'base')]
                if camera:
                    pairs.append(('javaCamera', f'npm{parallel}'))
                if args.streaming:
                    pairs += [('low', 'lowBase'), ('strips', 'head'), ('reuse', 'head')]
                if args.npm_control or args.reuse_control:
                    pairs.append((f'npm{parallel}', 'npmBase'))
                    if parallel > 1 and not args.reuse_control:
                        pairs.append(('npm1', 'npmBase1'))
                for candidate, control in pairs:
                    time_saved = 1 - summary[candidate][0] / summary['native'][0]
                    control_saved = 1 - summary[candidate][0] / summary[control][0]
                    rss_saved = 1 - summary[candidate][2] / summary[control][2]
                    print(f'{name} {label} {candidate} time saved vs LibRaw {time_saved:+.1%}, '
                          f'time saved vs {control} {control_saved:+.1%}, '
                          f'peak RSS saved vs {control} {rss_saved:+.1%}', flush=True)
                # Compare within each round. A fast run must not mask a slow
                # capture or a peak above the independent process on another run.
                candidates = ['head', *extra]
                if args.npm or args.reuse_control:
                    candidates.append(f'npm{parallel}')
                if args.npm:
                    candidates.append('npm1')
                if 'npmFile' in engines:
                    candidates.append('npmFile')
                for candidate in dict.fromkeys(candidates):
                    trials = list(zip(results[candidate], results['native'], strict=True))
                    worst_time = max(row[0] / ref[0] for row, ref in trials)
                    worst_rss = max(row[2] / ref[2] for row, ref in trials)
                    met = worst_time <= 0.8 and worst_rss < 1
                    print(f'{name} {label} {candidate} vs LibRaw worst round ratios '
                          f'time={worst_time:.3f} RSS={worst_rss:.3f} '
                          f'20% less time and lower RSS: {met}', flush=True)
                print('Head time reduction', *(f'{k} {1-summary["head"][0]/summary[k][0]:+.1%}'
                                               for k in ('base', 'native')), flush=True)


if __name__ == '__main__':
    main()
