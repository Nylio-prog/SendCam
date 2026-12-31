"""How the detector copes with worse conditions than the recordings: other framing, noise, missed people.

Usage: python stress.py [rtm|fill|full|lite|phone]
"""
import sys
import numpy as np
from evaluate import OFF, load
from sendcam.detector import run

DATA = list(load(sys.argv[1] if len(sys.argv) > 1 else "full"))
rng = np.random.default_rng(0)


def score(change):
    n = found = extra = wrong = early = late = ends = 0
    for name, t, P, climbs in DATA:
        t2, P2 = change(t, P.copy())
        left = run(t2, P2)
        for s, e, want in climbs:
            n += 1; e = e or float(t[-1])
            g = next((g for g in left if g.start < e and g.end > s), None)
            if g is None: continue
            left.remove(g); found += 1
            wrong += want != "cut" and (g.result == "send") != (want == "send")
            early += g.start < s - OFF; late += g.start > s + OFF
            ends += len(name) > 2 and abs(g.end - e) > OFF  # the clips stop at the top
        extra += len(left)
    return np.array([found, extra, wrong, early, late, ends]), n


def zoom(k, dy=0.0):
    """The same scene filmed from further away: everything shrinks around the middle of the picture."""
    def f(t, P):
        P[..., 0] = .5 + (P[..., 0] - .5) * k; P[..., 1] = .5 + (P[..., 1] - .5) * k + dy
        return t, P
    return f


def noise(sd):
    def f(t, P): P[..., :2] += rng.normal(0, sd, P[..., :2].shape); return t, P
    return f


def drop(share):
    def f(t, P): P[rng.random(len(t)) < share] = np.nan; return t, P
    return f


print("changed            climbs found  extra  wrong send/attempt  start early  late  end off")
for label, change, times in (("nothing", lambda t, P: (t, P), 1), ("noise 0.3%", noise(.003), 5), ("noise 0.6%", noise(.006), 5),
                             ("20% missed", drop(.2), 5), ("40% missed", drop(.4), 5), ("5 per second", lambda t, P: (t[::2], P[::2]), 1),
                             ("10% smaller", zoom(.9), 1), ("20% smaller", zoom(.8), 1), ("30% smaller", zoom(.7), 1),
                             ("5% lower", zoom(1, .05), 1), ("5% higher", zoom(1, -.05), 1)):
    r = [score(change) for _ in range(times)]
    m = np.mean([x[0] for x in r], axis=0)
    print(f"{label:18s} {m[0]:5.1f} of {r[0][1]}   {m[1]:4.1f}   {m[2]:4.1f}               {m[3]:4.1f}         {m[4]:4.1f}  {m[5]:4.1f}")
