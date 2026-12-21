"""Linux RGB16 smoke benchmark, isolated peak RSS and median of three warm reads."""
import os
from pathlib import Path
import statistics
import subprocess
import sys

here = Path(__file__).resolve().parent
commands = {
    'libraw': [os.environ['LIBRAW_BENCH']],
    'java': ['java', '-Xmx320m', '-cp', os.environ['CP'], 'Full'],
    'node': ['node', '--max-old-space-size=96', str(here / 'full.mjs')],
}
for file in sys.argv[1:]:
    for engine, command in commands.items():
        args = command + [file] + (['rgb'] if engine == 'libraw' else [])
        with subprocess.Popen(args, stdout=subprocess.PIPE, text=True) as proc:
            lines = proc.stdout.read().splitlines()
            _, status, usage = os.wait4(proc.pid, 0)
            proc.returncode = os.waitstatus_to_exitcode(status)
            if proc.returncode or len(lines) != (5 if engine == 'libraw' else 4):
                raise RuntimeError((args, proc.returncode, lines))
            times = [round(float(line.split()[0])) for line in lines[-3:]]
            print(Path(file).name, engine, statistics.median(times), round(usage.ru_maxrss/1024),
                  *times, flush=True)
