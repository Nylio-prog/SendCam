"""Raw recordings with imprecise taps. A climb counts if the saved clip holds all of it."""
import json, sys
import numpy as np
from sendcam.detector import Config, Route, run

model = sys.argv[1] if len(sys.argv) > 1 else "full"
C = json.load(open("../data/raw.json"))
D = {n: np.load(f"../data/poses/{n}_{model}.npz") for n in C}
D = {n: (d["t"], [[p for p in f if np.isfinite(p[0, 0])] for f in d["poses"]]) for n, d in D.items()}
rng = np.random.default_rng(0)

def score(tap, mat, bias=0.0, trials=8, cfg=None):
    n = ok = extra = late = 0
    for _ in range(trials):
        for name, c in C.items():
            t, p = D[name]; last = float(t[-1])
            j = lambda h: [(x + rng.uniform(-tap, tap), y + rng.uniform(-tap, tap)) for x, y in h]
            got = run(Route(j(c["start"]), j(c["finish"]), c["mat_y"] + bias + rng.uniform(-mat, mat), aspect=9/16), t, p, cfg)
            for s, e, *_ in c["climbs"]:
                n += 1
                hit = next((g for g in got if g.start - 5 <= s and (g.end or last) + 3 >= e and g.start < e and (g.end or last) > s), None)
                if hit: got.remove(hit); ok += 1; late += abs(hit.start - s) > 1.5
            extra += len(got)
    return f"complete {ok/n:4.0%}  start off by >1.5 s {late/n:4.0%}  extra clips per session {extra/trials:.1f}"

if __name__ == "__main__":
    for label, a in [("as annotated", (0, 0, 0, 1)), ("hold taps +-3%", (.03, 0)), ("hold taps +-5%", (.05, 0)), ("mat line +-2%", (0, .02)),
                     ("mat line 2% higher", (0, 0, -.02, 1)), ("mat line 1% higher", (0, 0, -.01, 1)), ("mat line 2% lower", (0, 0, .02, 1))]:
        print(f"{model} {label:20} {score(*a)}")
