import sys,time,numpy as np
from ort_ops import sess
V={l:i for i,l in enumerate(open('t9_rerank-v1.vocab',encoding='utf8',newline='\n').read().split('\n')[:8000])}
def tree(g,dedupe=False):
    ids=[];pos=[];tgt=[];par=[];ch={};ways=[]
    for t in g:
        n=-1;p=1;w=[]
        for d,c in enumerate(t):
            k=V.get(c,3)
            u=ch.get((n,k))
            if u is None: u=len(ids);ch[(n,k)]=u;ids.append(p);pos.append(d);tgt.append(k);par.append(n)
            w.append(u);n=u;p=k
        ways.append(w)
    N=len(ids);m=np.full((N,N+1),-np.inf,np.float32)
    for u in range(N):
        a=u
        while a>=0: m[u,a+1]=0;a=par[a]
    return ids,pos,tgt,m,ways
def score(s,g):
    ids,pos,tgt,m,ways=tree(g);L,H=[i.shape for i in s.get_inputs() if i.name=='past_k'][0][:2];z=np.zeros((L,H,1,64),np.float32)
    o=s.run(['logp'],dict(ids=np.array(ids),pos=np.array(pos),tgt=np.array(tgt),past_k=z,past_v=z,mask=m))[0]
    return [float(sum(o[u] for u in w)) for w in ways],len(ids)
if __name__=='__main__':
    s=sess(sys.argv[1]); G=[x.split('\n') for x in open(sys.argv[2],encoding='utf8').read().strip().split('\n\n')]
    t=[];N=[];out=[]
    for g in G: a=time.time();r,n=score(s,g);t.append(1000*(time.time()-a));N.append(n);out+=list(zip(r,g))
    t.sort();print('ort',sys.argv[1][-14:],'median %.1f p95 %.1f nodes %.0f'%(t[len(t)//2],t[len(t)*95//100],sum(N)/len(N)),file=sys.stderr)
    if len(sys.argv)>3: open(sys.argv[3],'w').write(''.join('%.6f\t%s\n'%x for x in out))
