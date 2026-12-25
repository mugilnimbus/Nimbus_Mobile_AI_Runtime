import csv,re,collections
R=[r for r in csv.reader(open('prof/cl_profiling.csv'))][1:]
# split into graphs: a graph starts at the scaled-input op; class = output width of first layer op
G=[];cur=None
for r in R:
    if r[0].startswith('inp_scaled') or r[0]=='inp_scaled': cur=[];G.append(cur)
    if cur is None: cur=[];G.append(cur)
    cur.append(r)
def shp(g): return g[0][0]+' '+g[0][5]
c=collections.OrderedDict()
for g in G: c.setdefault((shp(g),len(g)),[]).append(g)
for k,gs in c.items(): print(k,'graphs',len(gs),'gpu ms',round(sum(float(r[2]) for g in gs for r in g)/len(gs),2))
import sys
want=sorted(c.items(),key=lambda x:-sum(float(r[2]) for g in x[1] for r in g))[:int(sys.argv[1]) if len(sys.argv)>1 else 2]
for k,gs in want:
    d=collections.defaultdict(lambda:[0,0.])
    for g in gs:
        for r in g:
            q=re.sub(r'-?\d+$','',r[0])+' | '+r[1]; d[q][0]+=1; d[q][1]+=float(r[2])
    print('\n==',k)
    for q,(n,t) in sorted(d.items(),key=lambda x:-x[1][1])[:16]: print(f'{t/len(gs):7.3f} ms x{n/len(gs):5.1f} {q}')
