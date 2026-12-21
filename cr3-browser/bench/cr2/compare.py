"""Linux process peak and increase over pre-read RSS. No destination reuse."""
import os
import random
import statistics
import subprocess
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
classes = os.getenv('CLASSES', str(here / '../../../canon-cr3-imageio/target/classes'))
commands = [['java', '-Xmx240m', '-cp', '.:' + classes, 'Compare'],
            ['node', '--max-old-space-size=96', str(here / 'compare.mjs')], ['./compare']]
randomizer = random.Random(42)
print('mode round file command median_ms peak_MiB delta_MiB samples_ms', flush=True)
for mode in sys.argv[1:] or ['raw', 'rgb']:
    for run in range(2):
        for file in ['799.cr2', '771.cr2', '131.cr2', '1294.cr2']:
            randomizer.shuffle(commands)
            for cmd in commands:
                with subprocess.Popen(cmd+[file,mode],stdout=subprocess.PIPE,text=True) as process:
                    _, status, usage = os.wait4(process.pid, 0)
                    process.returncode = os.waitstatus_to_exitcode(status)
                    if process.returncode:
                        raise subprocess.CalledProcessError(process.returncode,process.args)
                    lines = process.stdout.read().splitlines()
                baseline = int(lines[0])
                samples = [round(float(s.split()[0])) for s in lines[2:]]
                if len(samples)!=3:
                    raise ValueError(lines)
                print(mode,run,file,cmd[0],statistics.median(samples),round(usage.ru_maxrss/1024),
                      round((usage.ru_maxrss-baseline)/1024),*samples,flush=True)
