import csv,re,sys,collections,json
R=list(csv.reader(open('prof/cl_profiling.csv')))[1:]
n=sum(r[0]=='inp_scaled' for r in R); print('tokens',n,'gpu ops per token',len(R)/n)
def g(i,m=30):
    d=collections.defaultdict(lambda:[0,0.])
    for r in R:
        k=re.sub(r'-\d+','',r[0])+' | '+r[1] if i else r[1]
        d[k][0]+=1; d[k][1]+=float(r[2])
    for k,(c,t) in sorted(d.items(),key=lambda x:-x[1][1])[:m]: print(f'{t/n:7.3f} ms/token  x{c/n:5.1f}  {k}')
print('sum',sum(float(r[2]) for r in R)/n); g(0,18); print(); g(1,20)
t=json.load(open('prof/cl_trace.json')) if len(sys.argv)>1 else None
if t:
    t=t if isinstance(t,list) else t['traceEvents']; print(t[:4])
