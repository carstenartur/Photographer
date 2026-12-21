"""Check the full-size RGB16 workspace on non-transposed EXIF reflections."""
import argparse
import json
import os
from statistics import median

from compare_imports import PROBE, SAMPLES, run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base')
    parser.add_argument('head')
    args = parser.parse_args()
    workers = min(4, len(os.sched_getaffinity(0)))
    java = ['java', '-Xms64m', '-Xmx1g', f'-XX:ActiveProcessorCount={workers}', '-cp']
    for name in ['sample', 'eosr-iso-low']:
        for orientation in (2, 3, 4):
            options = ['--input', str(SAMPLES / (name+'.cr3')), '--mode', 'rgb16camera',
                       '--orientation', str(orientation), '--memory-mode', 'FAST',
                       '--iterations', '2', '--warmup', '2', '--checksum']
            samples = {}
            signatures = set()
            for label, cp in [('base', args.base), ('head', args.head)]:
                rows = run(java+[cp, PROBE], options, os.environ)
                if len(rows) != 2:
                    raise ValueError('Missing reflection result')
                for row in rows:
                    signatures.add(tuple(row[k] for k in ('width', 'height', 'channels', 'bits', 'fnv1a64')))
                samples[label] = median(row['total_thread_allocated_bytes'] for row in rows)
            if len(signatures) != 1:
                raise ValueError(f'Pixel change in {name} at EXIF {orientation}')
            print(json.dumps(dict(input=name, orientation=orientation, allocated=samples,
                                  saved_MiB=(samples['base']-samples['head'])/1048576)), flush=True)


if __name__ == '__main__':
    main()
