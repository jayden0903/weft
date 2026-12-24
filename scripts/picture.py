import sys,struct,collections,statistics as st
import numpy as np
# picture.py <file> [skip ticks]: reads what -Dweft.picture has written. See weft.Picture. As a module: load(file) gives ticks
class Tick:
    __slots__=('n','threads','start','end','cpu','ev')   # ev[slot] = list of (kind name, number, start, end) in ns since the start of the tick, by start
def load(path):
    f=open(path,'rb')
    def text(): return f.read(struct.unpack('>H',f.read(2))[0]).decode()
    kinds=text().split(','); phases=text().split(','); types=text().split(','); slots=struct.unpack('>i',f.read(4))[0]; D=[]
    for _ in range(slots):
        n=struct.unpack('>i',f.read(4))[0]; D.append(np.frombuffer(f.read(8*n),dtype='>i8').astype(np.int64).reshape(-1,3))
    K={k:i for i,k in enumerate(kinds)}; T=[]
    m=D[0]; k=m[:,0]&255
    for r in m[k==K['TICK']]:
        t=Tick(); a=int(r[0])>>8; t.n=a>>8; t.threads=a&255; t.start=int(r[1]); t.end=int(r[2]); t.cpu=[0]*slots; t.ev=[]; T.append(t)
    starts=np.array([t.start for t in T]); ends=np.array([t.end for t in T])
    for r in m[k==K['CPU']]: T[int(np.searchsorted(starts,r[1],'right'))-1].cpu[int(r[0])>>8]=int(r[2]-r[1])
    for s in range(slots):
        d=D[s]; kk=d[:,0]&255; keep=(kk!=K['TICK'])&(kk!=K['CPU']); d=d[keep]; o=np.argsort(d[:,1],kind='stable'); d=d[o]
        lo=np.searchsorted(starts,d[:,2],'right')-1   # the tick in which it ends
        by=collections.defaultdict(list)
        for i in range(len(d)):
            j=int(lo[i])
            if j<0 : continue
            t=T[j]; a=int(d[i,1]); b=int(d[i,2])
            if a>=t.end or b<=t.start: continue
            c=int(d[i,0]); by[j].append((kinds[c&255],c>>8,max(a,t.start)-t.start,min(b,t.end)-t.start))
        for j,t in enumerate(T): t.ev.append(by.get(j,[]))
    # what lasts beyond the end of a tick was left out above for the tick it began in: only threads that sleep or look for work do that
    return T,phases,types

CELL=100.0 # ns
WORKS={1:'tracker',2:'chunks to players',3:'team',4:'loop ahead',5:'areas',6:'loop'}
DO=('TRACK','SENDS','AHEAD','JOB','ENTER','USE','LINK','TURN','ASIDE','AREA')                 # pieces of work
CAUSE={'LAST':'end of the pass: the last piece','PLAN_WAIT':'one thread makes the plan','STOP':'the lane','REST':'the lane','RIGHT':'lock: the write right','HOLDER':'lock: an entity','CHUNK':'a chunk that another writes'}
WAITS=('PLAN_WAIT','IDLE','RIGHT','HOLDER','REST','STOP','LAST','CHUNK')
def paint(ev,n,names,code):
    a=np.full(n,-1,dtype=np.int16)
    for k,c,s,e in sorted(ev,key=lambda x:x[2]-x[3]):    # the longest first, so the inner ones stay
        a[int(s/CELL):max(int(s/CELL)+1,int(round(e/CELL)))]=code(k,c)
    return a
def analyse(T,phases,types,want=None):
    """per number of threads: sums in ns over ticks"""
    names=[]; idx={}
    def code(x):
        if x not in idx: idx[x]=len(names); names.append(x)
        return idx[x]
    R={}
    for t in T:
        if want and t.threads not in want: continue
        N=t.threads; L=t.end-t.start; n=int(L/CELL)+1
        r=R.setdefault(N,dict(ticks=0,len=[],idle=collections.Counter(),work=collections.Counter(),alone=collections.Counter(),path=collections.Counter(),cpu=[0]*len(t.cpu),turns=collections.Counter(),count=collections.Counter(),passes=collections.Counter(),passlen=collections.Counter(),wake=[],longest=collections.Counter(),frame=collections.Counter(),mainwork=collections.Counter()))
        r['ticks']+=1; r['len'].append(L)
        for i,c in enumerate(t.cpu): r['cpu'][i]+=c
        main=[e for e in t.ev[0]]; ph=[e for e in main if e[0]=='PHASE' and phases[e[1]] not in('AREAS','CROWDED','AREA_WORK')]; leaf=[e for e in main if e[0] not in('PHASE','WORK','PUBLISH_','AREA','IN')]
        P=paint(ph,n,names,lambda k,c:code('phase '+phases[c])); M=paint(leaf,n,names,lambda k,c:code(k)); M2=np.where(M>=0,M,P); M2[M2<0]=code('unnamed')
        works=[e for e in main if e[0]=='WORK']
        W=paint(works,n,names,lambda k,c:c)
        do=[idx.get(k,-9) for k in DO]
        A=[M2]
        for s in range(1,N):
            A.append(paint([e for e in t.ev[s] if e[0]!='IN' and e[0]!='WAKE'],n,names,lambda k,c:code(k)))
        waits=[code(k) for k in WAITS]; do=[code(k) for k in DO]
        for k,c,s,e in main:
            if k=='WORK': r['passes'][WORKS[c]]+=1; r['passlen'][WORKS[c]]+=e-s
        for s in range(N):
            for e in t.ev[s]:
                if e[0]=='TURN': y=types[e[1]&255]; r['turns'][y]+=e[3]-e[2]; r['count'][y]+=1
                if e[0] in DO: r['longest'][e[0]]=max(r['longest'][e[0]],e[3]-e[2])
        # each other thread
        lastturn={}
        for w in works:
            if w[1]==3: lastturn[w[2]]=max([e[2] for s in range(N) for e in t.ev[s] if e[0]=='TURN' and w[2]<=e[2]<=w[3]],default=w[2])
        # the main thread. If it waits in a team before the last turn has begun, the rest is held up by the order
        x=np.bincount(M2,minlength=len(names)+8)
        for i in np.nonzero(x)[0]:
            k=names[i]
            if k not in WAITS: r['mainwork'][k]+=x[i]*CELL
        for w in works:
            b,e=int(w[2]/CELL),int(w[3]/CELL)
            for k in WAITS:
                z=M2[b:e]==code(k); q=int(z.sum())*CELL
                if k=='IDLE': y=int(z[:max(0,int(lastturn.get(w[2],0)/CELL)-b)].sum())*CELL; r['idle'][('order: the free turns are gone',WORKS[w[1]]+' (main)')]+=y; r['idle'][('end of the pass: the last piece',WORKS[w[1]]+' (main)')]+=q-y
                elif q: r['idle'][(CAUSE[k],WORKS[w[1]]+' (main)')]+=q
        for s in range(1,N):
            a=A[s]; left=np.ones(n,bool); x=np.isin(a,do)
            for k in DO: r['work'][k]+=int((a==code(k)).sum())*CELL
            left&=~x
            ins=[e for e in t.ev[s] if e[0]=='IN']
            for w in works:
                b,e=int(w[2]/CELL),int(w[3]/CELL); mine=[i for i in ins if i[1]==w[1] and i[2]>=w[2]-200 and i[2]<w[3]]; kind=WORKS[w[1]]
                seg=np.zeros(n,bool); seg[b:e]=True; seg&=left
                if not mine:
                    # was he awake?
                    r['idle'][('never in the pass',kind)]+=int(seg.sum())*CELL; left&=~seg; continue
                f=int(mine[0][2]/CELL); g=int(mine[-1][3]/CELL); r['wake'].append(mine[0][2]-w[2])
                q=seg.copy(); q[f:]=False; r['idle'][('waking up',kind)]+=int(q.sum())*CELL
                q=seg.copy(); q[:f]=False; q[g:]=False
                for k in WAITS:
                    z=q&(a==code(k))
                    if k=='IDLE':
                        c=int(lastturn.get(w[2],0)/CELL); y=z.copy(); y[c:]=False; r['idle'][('order: the free turns are gone',kind)]+=int(y.sum())*CELL
                        y=z.copy(); y[:c]=False; r['idle'][('end of the pass: the last piece',kind)]+=int(y.sum())*CELL
                    else: r['idle'][(CAUSE[k],kind)]+=int(z.sum())*CELL
                    q&=~z
                r['idle'][('taking pieces',kind)]+=int(q.sum())*CELL
                q=seg.copy(); q[:g]=False
                same=np.isin(M2,[code(k) for k in ('TRACK','SENDS','TURN','LAST','JOB')])
                r['idle'][('end of the pass: the last piece',kind)]+=int((q&same).sum())*CELL
                y=q&~same; r['idle'][('not divided, beside a pass',kind)]+=int(y.sum())*CELL
                z=np.bincount(M2[y],minlength=1)
                for i in np.nonzero(z)[0]: r['alone'][names[i]]+=z[i]*CELL
                left&=~seg
            z=np.bincount(M2[left],minlength=1) if left.any() else []
            for i in np.nonzero(z)[0]:
                k=names[i]; c='frame of a pass' if k in('PREPARE','FINISH') else 'the main thread wakes others' if k in('PUBLISH','WAKE') else 'not divided'
                r['idle'][(c,'')]+=z[i]*CELL; r['alone'][k]+=z[i]*CELL
        # critical path, from the end of the tick to its front
        ends=[]
        for s in range(N): q=sorted((e[3],e[2],e[0]) for e in t.ev[s] if e[0] in DO and (s or e[0]!='AREA')); ends.append(([x[0] for x in q],q))
        import bisect
        s=0; c=L; guard=0
        while c>150 and guard<20000:
            guard+=1; i=min(n-1,max(0,int((c-1)/CELL))); k=A[s][i]; nm=names[k] if k>=0 else None
            if s==0 and nm not in WAITS or nm in DO:
                j=i; a=A[s]
                if nm in DO:   # one piece
                    h=bisect.bisect_left(ends[s][0],c-150); q=ends[s][1][h] if h<len(ends[s][1]) else None
                    b=q[1] if q and q[1]<c else c-CELL
                    # holes in it, as waiting for the write right, are part of the path as well
                else:
                    while j>0 and a[j-1]==k: j-=1
                    b=min(j*CELL,c-CELL)
                r['path'][nm]+=c-b; c=b
            elif s!=0 and (nm in(None,'PARK','AWAIT')):
                w=[w for w in works if w[2]<c]; b=max(w,key=lambda w:w[2])[2] if w else 0
                ins=[e for e in t.ev[s] if e[0]=='IN' and e[2]<=c+100 and e[3]>=c-100]
                r['path']['waking up' if not ins else 'taking pieces']+=c-min(b,c-CELL) if not ins else CELL
                if ins: c-=CELL
                else: s=0; c=min(b,c-CELL)
            else:   # it waits: for whoever ended last
                best=None
                for o in range(N):
                    h=bisect.bisect_right(ends[o][0],c+300)-1
                    if h>=0 and (best is None or ends[o][0][h]>best[0]): best=(ends[o][0][h],o)
                w=[w for w in works if w[2]<c]; b=max(w,key=lambda w:w[2])[2] if w else 0
                if best is None or best[0]<b: r['path']['hand-over']+=CELL; c-=CELL; continue
                r['path']['hand-over']+=max(0,c-best[0]); c=min(c-1,best[0]); s=best[1]
    return R
def show(R,phases):
    for N in sorted(R):
        r=R[N]; t=r['ticks']; L=st.mean(r['len']); f=1e-3/t
        print(f"\n=== {N} threads, {t} ticks, tick {L/1e3:.0f} us (median {st.median(r['len'])/1e3:.0f}), thread time {N*L/1e3:.0f} us")
        print('  processor time in the tick, us: main %.0f, others %s'%(r['cpu'][0]*f,' '.join(f'{c*f:.0f}' for c in r['cpu'][1:N])))
        print('  main thread at work, us: '+', '.join(f"{k.replace('phase ','').lower() if k.startswith('phase') else k} {v*f:.0f}" for k,v in r['mainwork'].most_common(30) if v*f>=3))
        if N==1: continue
        print('  others at work, us: '+', '.join(f"{k} {v*f:.0f}" for k,v in r['work'].most_common() if v*f>=1))
        print('  passes per tick: '+', '.join(f"{k} {v/t:.2f} x {r['passlen'][k]/v/1e3:.0f} us" for k,v in r['passes'].most_common()))
        z=sum(r['idle'].values()); print(f"  idle {z*f:.0f} us of thread time = {100*z*f/(N*L/1e3):.0f} %")
        C=collections.Counter()
        for (c,k),v in r['idle'].items():
            C[c]+=v
        for c,v in C.most_common():
            if v*f>=1: print(f"    {v*f:7.0f} us {100*v/z:5.1f} %  {c}: "+', '.join(f"{k} {x*f:.0f}" for (d,k),x in r['idle'].most_common() if d==c and x*f>=1))
        print('  not divided, by what the main thread does (us of idle time of the others): '+', '.join(f"{k.replace('phase ','').lower() if k.startswith('phase') else k} {v*f:.0f}" for k,v in r['alone'].most_common(24) if v*f>=5))
        w=sorted(r['wake']); print(f"  from the publication to the first look: median {w[len(w)//2]/1e3:.1f} us, 90 % {w[len(w)*9//10]/1e3:.1f}" if w else '')
        p=sum(r['path'].values()); print(f"  critical path {p*f:.0f} us: "+', '.join(f"{k.replace('phase ','').lower() if k.startswith('phase') else k} {v*f:.0f}" for k,v in r['path'].most_common(30) if v*f>=3))
        print('  longest pieces, us: '+', '.join(f"{k} {v/1e3:.0f}" for k,v in r['longest'].items()))
    if 1 in R:
        a=R[1]
        for N in sorted(R):
            if N==1: continue
            b=R[N]; print(f'\n  price of the turns, {N} threads against 1 (us per turn, turns per tick): '+', '.join(f"{y} {a['turns'][y]/a['count'][y]/1e3:.1f}->{b['turns'][y]/b['count'][y]/1e3:.1f} ({b['count'][y]/b['ticks']:.0f})" for y,_ in b['turns'].most_common(14) if a['count'][y]))
if __name__=='__main__':
    T,phases,types=load(sys.argv[1]); skip=int(sys.argv[2]) if len(sys.argv)>2 else 0; T=T[skip:]
    print(sys.argv[1],len(T),'ticks'); show(analyse(T,phases,types),phases)
