"""How much work the models have while the camera is on, and whether climbs are still found as well: every picture, or only
some (rtm.Pace). Needs the videos. Usage: python saving.py [now] [10/s] [5/s]. "now": every picture, as before version 0.16."""
import sys, json, glob, numpy as np
from concurrent.futures import ProcessPoolExecutor
from sendcam import rtm
from sendcam.detector import Detector, Config
MODES={"now":None,"10/s":dict(),"5/s":dict(climbing=.2),"5/s no still":dict(climbing=.2,moved=0)}
def work(a):
    name,path,mode=a; k=MODES[mode]; tr=rtm.Tracker(rtm.Pose("../models/rtmpose_m_feet.onnx"),rtm.People("../models/yolox_nano.onnx"))
    pace=rtm.Pace(**k) if k is not None else None; d=Detector(Config()); climbs=[]; last=[]; rows=[]; only=None; runs=[]; diffs=[]; pl=None
    for t,pic in rtm.pictures(path):
        what="look"; busy=d.climb is not None
        if pace:
            l=rtm.light(pic)
            if pl is not None: c=l-pl; diffs.append(float(np.abs(c-np.median(c)).max()))
            pl=l; what=pace(t,l,busy,bool(last))
        p0,y0=tr.pose.runs,tr.people.runs
        if what=="look":
            pts=tr.find(pic,only) if pace else tr.find(pic); last=[(p,rtm.for_detector(p,pic.shape[1],pic.shape[0])) for p in pts]
        runs.append((busy,what,tr.pose.runs-p0,tr.people.runs-y0,len(last)))
        if what=="skip": continue
        e=d.step(float(t),[x[1] for x in last])
        # who the climber is: the body at d.hip
        only=None
        if last and d.seen==float(t): only=min(last,key=lambda x:np.hypot((x[1][23][0]+x[1][24][0])/2-d.hip[0],(x[1][23][1]+x[1][24][1])/2-d.hip[1]))[0]
        if e=="end": climbs.append(d.next_climb())
    d.stop()
    if d.climb: climbs.append(d.climb)
    return name,mode,float(t),[(c.start,c.end,c.result,c.top_at,c.let_go) for c in climbs],runs,diffs
if __name__=="__main__":
    todo=[]
    for n,c in json.load(open("../data/raw.json")).items(): todo.append((n[9:],f"../data/raw/{n}.mp4",[(*x,"attempt")[:3] for x in c["climbs"]]))
    for n,c in json.load(open("clips.json")).items(): todo.append((n,glob.glob(f"../data/videos/{n}_*.mp4")[0],[(c["true_start"],c["true_finish"],"send" if c["true_finish"] else "cut")]))
    modes=sys.argv[1:] or list(MODES); truth={n:c for n,_,c in todo}
    with ProcessPoolExecutor(4) as ex: R=list(ex.map(work,[(n,p,m) for m in modes for n,p,_ in sorted(todo)]))
    import pickle; pickle.dump(R,open("../data/out/sim_%s.pkl"%modes[0].replace("/",""),"wb"))
    for m in modes:
        found=extra=wrong=0; so=[];eo=[]; U=[[0,0,0,0],[0,0,0,0]]
        for n,mm,end,cl,runs,df in R:
            if mm!=m: continue
            left=list(cl)
            for s,e,w in truth[n]:
                e=e or end; g=next((g for g in left if g[0]<e and g[1]>s),None)
                if g is None: print("   missed",n,s); continue
                left.remove(g); found+=1; wrong+=w!="cut" and (g[2]=="send")!=(w=="send"); so.append(g[0]-s)
                if len(n)>2: eo.append(g[1]-e)
            extra+=len(left)
            for b,wh,p,y,k in runs: u=U[b]; u[0]+=1; u[1]+=p; u[2]+=y; u[3]+=wh=="same"
        so,eo=np.array(so),np.array(eo)
        print(f"{m:13s} found {found} extra {extra} wrong {wrong} | start off: median {np.median(abs(so)):.2f} max {abs(so).max():.2f} >.5: {(abs(so)>.5).sum()} | end: {np.median(abs(eo)):.2f} max {abs(eo).max():.2f} >.5: {(abs(eo)>.5).sum()} | waiting: pose {U[0][1]/U[0][0]*10:.1f}/s yolox {U[0][2]/U[0][0]*10:.2f}/s same {U[0][3]/U[0][0]:.0%} | climbing: pose {U[1][1]/U[1][0]*10:.1f}/s yolox {U[1][2]/U[1][0]*10:.2f}/s same {U[1][3]/U[1][0]:.0%}")
