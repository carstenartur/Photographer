"""Measure cold process peak RSS and warm decode latency separately on Linux."""
import os
import random
import statistics
import subprocess

runs = [
    ['./native'],
    ['java', '-Xmx140m', '-cp', '.:../../../canon-cr3-imageio/target/classes', 'Bench'],
    ['node', 'bench.mjs'],
]
order = random.Random(42)
for loop in range(2):
    for filename in ['799.cr2', '771.cr2', '131.cr2', '1294.cr2']:
        order.shuffle(runs)
        for command in runs:
            with subprocess.Popen(command + [filename], stdout=subprocess.PIPE, text=True) as process:
                _, status, usage = os.wait4(process.pid, 0)
                process.returncode = os.waitstatus_to_exitcode(status)
                if process.returncode:
                    raise subprocess.CalledProcessError(process.returncode, process.args)
                lines = process.stdout.read().strip().splitlines()
            values = [float(line.split()[0]) for line in lines[1:4]]
            if len(values) != 3:
                raise RuntimeError(f'Missing measurements for {command}')
            print(loop, filename, command[0], round(statistics.median(values)),
                  round(usage.ru_maxrss / 1024), [round(x) for x in values], flush=True)
