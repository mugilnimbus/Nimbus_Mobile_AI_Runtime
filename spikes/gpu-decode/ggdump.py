import struct,sys,collections,math
b=open(sys.argv[1],'rb').read(); p=0
def u(f):
    global p; s=struct.calcsize('<'+f); v=struct.unpack_from('<'+f,b,p)[0]; p+=s; return v
def st():
    global p; n=u('Q'); s=b[p:p+n]; p+=n; return s.decode('utf8','replace')
T={0:'B',1:'b',2:'H',3:'h',4:'I',5:'i',6:'f',7:'?',10:'Q',11:'q',12:'d'}
def val(t):
    if t==8: return st()
    if t==9:
        e=u('I'); n=u('Q'); return [val(e) for _ in range(n)]
    return u(T[t])
u('I');u('I');nt=u('Q');nk=u('Q')
for _ in range(nk):
    k=st(); v=val(u('I'))
    if not isinstance(v,list) or len(v)<40:
        if 'token' not in k and 'chat' not in k: print(k,'=',str(v)[:150])
Q={0:4,1:2,2:18/32,8:34/32,30:2}
c=collections.OrderedDict(); 
for _ in range(nt):
    n=st(); d=[u('Q') for _ in range(u('I'))]; t=u('I'); u('Q')
    s=math.prod(d)*Q.get(t,0); k=n.split('.',2)[2] if n.startswith('blk') else n
    a=c.setdefault((k,t),[0,0,d]); a[0]+=1; a[1]+=s
for (k,t),(n,s,d) in c.items():
    if s>2e6: print(f'{k:34} type {t:2} x{n:3} {s/2**20:8.1f} MiB {d}')
