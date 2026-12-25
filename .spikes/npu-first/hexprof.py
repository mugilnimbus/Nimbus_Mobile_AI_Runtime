import re,collections,sys
B=[];cur=None
for l in open(sys.argv[1],errors='replace'):
    if 'profile-op' not in l: continue
    f=l.split('profile-op ',1)[1].rstrip('\n').split('|')
    us=int(re.search(r'usec (\d+)',f[-1]).group(1))
    if f[0]=='OPBATCH': cur=dict(us=us,ops=[]);B.append(cur);continue
    out=f[2].split('-> ')[-1].split(' x ')[0]; n=int(out.split(':')[1]) if ':' in out else 1
    w=re.sub(r'blk\.\d+\.','',' '.join(x for x in re.split(r' x | -> ',f[1]) if x.endswith('.weight') and 'norm' not in x))
    cur['ops'].append((f[0],w,f[5].split(' nhvx')[0] if len(f)>6 else '',us,n))
G=collections.defaultdict(list)
for b in B:
    if b['ops']: G[(b['ops'][0][4],len(b['ops']))].append(b)
for k,bs in sorted(G.items()):
    if len(bs)<4: continue
    bs=bs[2:]
    print(f"\n== first-op batch {k[0]}, {k[1]} ops: {len(bs)} runs, {sum(b['us'] for b in bs)/len(bs)/1000:.1f} ms total, ops sum {sum(o[3] for b in bs for o in b['ops'])/len(bs)/1000:.1f}")
    d=collections.defaultdict(lambda:[0,0])
    for b in bs:
        for o in b['ops']: d[o[:3]][0]+=1; d[o[:3]][1]+=o[3]
    for q,(c,t) in sorted(d.items(),key=lambda x:-x[1][1])[:int(sys.argv[2])]: print(f"{t/len(bs)/1000:7.2f} ms x{c/len(bs):5.1f}  {q[0]} {q[1]} [{q[2]}]")
