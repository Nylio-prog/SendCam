"""Safety margin above the mat line: starts right within 1.5 s / early / late / missed, extra clips. Mat line off by -1..+1 %."""
import glob, json, sys
import numpy as np
from sendcam.detector import *
C = json.load(open("../data/raw.json")); K = json.load(open("clips.json"))
def load(f):
    d = np.load(f); return d["t"], [[p for p in x if np.isfinite(p[0, 0])] for x in d["poses"]]
D = {(n, m): load(f"../data/poses/{n}_{m}.npz") for n in C for m in ("full", "lite")}
I = {(n, m): load(glob.glob(f"../data/poses/{n}_*_{m}.npz")[0]) for n in K for m in ("full", "lite")}
def score(m, off, cfg):
    r = np.zeros(6, int); worst = 0
    for n, c in C.items():
        t, P = D[n, m]; got = run(Route(c["start"], c["finish"], c["mat_y"] + off, aspect=9/16), t, P, cfg)
        for s, e, *_ in c["climbs"]:
            g = next((g for g in got if g.start < e and g.end > s), None)
            if g is None: r[3] += 1; continue
            got.remove(g); x = g.start - s; worst = max(worst, x); r[0 if abs(x) <= 1.5 else 1 if x < 0 else 2] += 1
            r[5] += g.end + 2 >= e
        r[4] += len(got)
    return r, worst
def insta(cfg, off):
    ok = 0
    for (n, m), (t, P) in I.items():
        c = K[n]; g = run(Route(c["start"], c["finish"], c["mat_y"] + off, aspect=.75), t, P, cfg)
        ok += len(g) == 1 and abs(g[0].start - c["true_start"]) < 1.5 and (c["true_finish"] is None or g[0].result == "send")
    return ok
if __name__ == "__main__":
    print("margin model | right early late missed extra | end ok | latest start | trimmed clips /8")
    for mg in (0, .005, .01, .015, .02, .025, .03):
        for m in ("full", "lite"):
            rs = [score(m, -mg + o, Config()) for o in (-.01, 0, .01)]
            r = np.mean([x[0] for x in rs], 0).round(1)
            print(f"{mg:.3f} {m} |", *r[:5], "|", r[5], "| +%.1f s |" % max(x[1] for x in rs), insta(Config(), -mg))
