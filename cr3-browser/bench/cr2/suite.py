import subprocess,os,statistics
for f in ['799.cr2','771.cr2','131.cr2','1294.cr2']:
 for cmd in ['python bench.py','node bench.mjs','java -Xmx360m -cp .:../../../canon-cr3-imageio/target/classes Bench']:
  p=subprocess.Popen(cmd.split()+[f],stdout=subprocess.PIPE,text=True)
  _,status,r=os.wait4(p.pid,0);p.returncode=os.waitstatus_to_exitcode(status)
  lines=p.stdout.read().strip().splitlines()
  print(f,cmd,p.returncode,round(statistics.median(float(x.split()[0]) for x in lines[1:])) if len(lines)>1 else '-',round(r.ru_maxrss/1024),lines,flush=True)
