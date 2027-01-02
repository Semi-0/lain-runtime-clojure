"""Single bounded JVM. Run only under a dedicated, swap-disabled systemd cgroup."""
from pathlib import Path
import json, os, subprocess, sys, time

cg = Path('/sys/fs/cgroup') / Path('/proc/self/cgroup').read_text().strip().split('::')[1].lstrip('/')
def count(file):
    return int((cg/file).read_text())
def stats(file):
    return {f[0].strip(':'):int(f[1]) for line in Path(file).read_text().splitlines() if len(f:=line.split())>=2}
def available():
    return stats('/proc/meminfo')['MemAvailable']/1024
def swap():
    return stats('/proc/vmstat')['pswpout']*os.sysconf('SC_PAGE_SIZE')/2**20

if not (0 < count('memory.max') <= 3*2**30 and count('memory.swap.max')==0):
    sys.exit('Refusing to run without the host memory limits')
if available()<20*1024:
    sys.exit('Insufficient starting headroom')
initial=swap()
low=available()
start=time.monotonic()
cpus = 8 if os.environ.get("WIRED") == "parallel" else 3
child=subprocess.Popen([os.environ['JVM'], '-Xms256m', '-Xmx1536m', '-XX:MaxDirectMemorySize=128m',
                        f'-XX:ActiveProcessorCount={cpus}','-XX:+ExitOnOutOfMemoryError','-cp',os.environ['CP'],
                        'clojure.main','dev/workers/scale.clj',*sys.argv[1:]])
try:
    while child.poll() is None:
        low=min(low,available())
        if (low<16*1024 or count('memory.current')>=2560*2**20 or swap()-initial>=64
                or count('memory.swap.current')>0 or time.monotonic()-start>580):
            sys.exit('Stop before increasing the domain')
        time.sleep(.2)
finally:
    if child.poll() is None:
        child.kill()
        child.wait()
    summary=dict(peak_MiB=count('memory.peak')/2**20, host_min_available_MiB=low,
                 host_swap_out_MiB=swap()-initial, events=stats(cg/'memory.events'),
                 seconds=time.monotonic()-start, exit=child.returncode)
    print(json.dumps(summary),file=sys.stderr)
if child.returncode or summary['peak_MiB']>=2560 or summary['events']['max'] or summary['host_swap_out_MiB']>=64:
    sys.exit('Failed resource or completion gate')
