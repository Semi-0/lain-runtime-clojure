from pathlib import Path
from statistics import median
import sys
samples={}
checks={}
for order, filename in enumerate(sys.argv[1:]):
    for line in Path(filename).read_text().splitlines():
        if line.startswith(':all '):
            _,label,_,full,_,ordered=line.split()
            checks.setdefault(label,set()).add((full,ordered))
        if line.startswith(':sample '):
            _,label,arm,seed,b,c,t,w,f,ans=line.split(maxsplit=9)
            key=label,arm,int(seed)
            assert key not in samples
            samples[key]=[int(b)/1e6,int(c)/1e6,int(t)/1e6,int(w),int(f),ans]
assert len(samples)==100 and len(checks)==5
print('| Case | MB | CPU ms | Elapsed ms | Worlds | Conflicts | Same first answer |')
print('| --- | ---: | ---: | ---: | ---: | ---: | ---: |')
for case in [':repeat',':nearby',':shift',':impossible',':chain']:
    old,new=([samples[case,a,i] for i in [*range(3,8),*range(103,108)]] for a in [':stock',':rank'])
    def fmt(x,i):
        return f'{median(r[i] for r in x):.2f}'
    print('|',case[1:],'|',' | '.join(fmt(old,i)+' → '+fmt(new,i) for i in range(5)),'|',str(sum(a[-1]==b[-1] for a,b in zip(old,new)))+'/10 |')
print()
print('Full exhaustive report differed in the separate seed-123 check for ' + ', '.join(k[1:] for k,v in checks.items() if any(x[0]=='false' for x in v))+'.')
