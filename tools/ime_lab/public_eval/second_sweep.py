"""Offline choice of the second model's span, most and share (T9ChooseWithSecond) from one host run.

    POOL=1 run.sh with CYIME_SECOND_DUMP=<dir>/snd-TAG-<shard>.tsv beside CYIME_SENTENCE_DUMP=<dir>/pool-TAG-<shard>.tsv
    python3 -I second_sweep.py DIR KEYS.tsv TAG [SHARDS]

Only the cases where the second model was asked count differently; the others keep the engine's first choice.
"""
import sys,glob,collections
W,keys,tag=sys.argv[1].rstrip('/')+'/',sys.argv[2],sys.argv[3]
SHARDS=int(sys.argv[4]) if len(sys.argv)>4 else 2
text={};grp={}
for l in open(keys if '/' in keys else W+keys,encoding='utf-8').read().split('\n')[1:]:
    f=l.split('\t')
    if len(f)>4: text[f[0]]=f[1]; grp[f[0]]=f[4]
res={}
for shard in range(SHARDS):
    out=[l.rstrip('\n').split('\t') for l in open(W+f'out-{tag}-{shard}.tsv',encoding='utf-8')]
    pools=[]  # (input, set of texts)
    cur=None
    for l in open(W+f'pool-{tag}-{shard}.tsv',encoding='utf-8',errors='replace'):
        f=l.rstrip('\n').split('\t')
        if len(f)!=7: continue
        if f[1]=='0': cur=[f[0],set()]; pools.append(cur)
        cur[1].add(f[5])
    blocks=[];b=None
    for l in open(W+f'snd-{tag}-{shard}.tsv',encoding='utf-8',errors='replace'):
        f=l.rstrip('\n').split('\t')
        if f[0]=='#': b=[];blocks.append(b);continue
        if len(f)==4 and b is not None: b.append((f[0],float(f[1]),float(f[2]),f[3]=='1'))
    # align
    last={}; i=0
    for b in blocks:
        ts={r[0] for r in b}
        while i<len(pools) and not ts<=pools[i][1]: i+=1
        if i==len(pools): break
        last[pools[i][0]]=b  # the last refinement of these keys counts
    for f in out:
        sch,cid,k,rank,first=f[0],f[1],f[2],int(f[4]),f[5]
        res[(sch,cid)]=(rank==1,last.get(k),text[cid],grp[cid])
def choose(b,span,most,share):
    today=next((r for r in b if r[3]),None)
    if today is None: return None
    near=sorted([r for r in b if r[1]>=today[1]-span],key=lambda r:-r[1])[:most]
    if len(near)<2: return today[0]
    return max(near,key=lambda r:r[1]+share*r[2])[0]
for sch in sorted({k[0] for k in res}):
    items=[v for k,v in res.items() if k[0]==sch]
    base=sum(v[0] for v in items)
    print(sch,len(items),'now',base,'with snd block',sum(v[1] is not None for v in items))
    rows=[]
    for span in (3,6,9,12,16):
        for most in (2,4,6,8,12):
            for share in (0,1.0,1.5,2.0,2.5,3.0,4.0):
                n=0
                for ok,b,t,g in items:
                    if b is None: n+=ok; continue
                    c=choose(b,span,most,share); n+= (c==t) if c is not None else ok
                rows.append((n,span,most,share))
    d={(s,m,h):n for n,s,m,h in rows}
    print(' share0', d[(6,4,0)],' current(6,4,1.5)',d[(6,4,1.5)])
    for n,s,m,h in sorted(rows,reverse=True)[:8]: print('  ',n,'span',s,'most',m,'share',h)
