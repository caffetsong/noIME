import onnxruntime as ort,numpy as np,time,sys,json,collections
def sess(f,threads=2,prof=False):
    o=ort.SessionOptions(); o.intra_op_num_threads=threads; o.inter_op_num_threads=1
    o.add_session_config_entry("session.intra_op.allow_spinning","0"); o.enable_cpu_mem_arena=False
    o.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_EXTENDED; o.enable_profiling=prof
    return ort.InferenceSession(f,o,providers=['CPUExecutionProvider'])
if __name__=='__main__':
    for f in sys.argv[1:]:
        s=sess(f,prof=True); L,H=[i.shape for i in s.get_inputs() if i.name=='past_k'][0][:2]
        for n in (40,80,120,160,200):
            ids=np.random.randint(4,7000,n); pos=np.arange(n)%14
            m=np.full((n,n+1),-np.inf,np.float32)
            for u in range(n):
                for a in range(u-u%14,u+1): m[u,a+1]=0
            z=np.zeros((L,H,1,64),np.float32); t=[]
            for _ in range(8):
                a=time.time(); s.run(['logp'],dict(ids=ids,pos=pos,tgt=ids,past_k=z,past_v=z,mask=m)); t.append(time.time()-a)
            print(f[-14:],n,round(1000*sorted(t)[3],1),'ms')
        p=json.load(open(s.end_profiling())); c=collections.Counter()
        for e in p:
            if e.get('cat')=='Node' and 'kernel' in e['name']: c[e['args']['op_name']]+=e['dur']
        T=sum(c.values()); print({k:round(100*v/T,1) for k,v in c.most_common(10)})
