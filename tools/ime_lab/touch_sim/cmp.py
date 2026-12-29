import sys
W=[1,.5,.25,.125]
def load(p):
    d={}
    for l in open(p):
        f=l.rstrip("\n").split("\t")
        if len(f)>=11: d[f[0]]=f
    return d
def rank(f,target):
    top=f[10].split("|")
    return top.index(target) if target in top else (int(f[3]) if int(f[3])>=0 else -1)
cases={l.split("\t")[0]:l.rstrip("\n").split("\t") for l in open(sys.argv[1])}
a,b=load(sys.argv[2]),load(sys.argv[3])
ids=[k for k in a if k in b]
st={"n":0,"a1":0,"b1":0,"aw":0,"bw":0,"first_changed":0,"better":0,"worse":0}
worse=[]
for k in ids:
    t=cases[k][2]; ra,rb=rank(a[k],t),rank(b[k],t)
    st["n"]+=1; st["a1"]+=ra==0; st["b1"]+=rb==0
    st["aw"]+=W[ra] if 0<=ra<4 else 0; st["bw"]+=W[rb] if 0<=rb<4 else 0
    st["first_changed"]+=a[k][10].split("|")[0]!=b[k][10].split("|")[0]
    if ra!=rb:
        if (rb>=0 and (ra<0 or rb<ra)): st["better"]+=1
        else: st["worse"]+=1; worse.append((k,cases[k][1],t,ra,rb,a[k][10].split("|")[0],b[k][10].split("|")[0]))
print(sys.argv[2],"vs",sys.argv[3],st)
for w in worse[:int(sys.argv[4]) if len(sys.argv)>4 else 8]: print("  worse:",w)
