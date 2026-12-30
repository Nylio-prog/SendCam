"""How much do the results depend on the settings and on how precisely the user taps? Uses cached poses."""
import glob, itertools, json
import numpy as np
from sendcam.detector import Config, Route, run

clips = json.load(open("clips.json"))
data = {(k, m): np.load(glob.glob(f"../data/poses/{k}_*_{m}.npz")[0]) for k in clips for m in ("lite", "full")}
data = {k: (d["t"], d["poses"]) for k, d in data.items()}
rng = np.random.default_rng(0)

def score(reach, tap, mat, trials):
    ok = starts = ends = n = 0
    for (k, m), (t, p) in data.items():
        c = clips[k]
        for _ in range(trials):
            j = lambda h: [(x + rng.uniform(-tap, tap), y + rng.uniform(-tap, tap)) for x, y in h]
            got = run(Route(j(c["start"]), j(c["finish"]), c["mat_y"] + rng.uniform(-mat, mat)), t, p, Config(reach=reach))
            n += 1
            s = len(got) == 1 and abs(got[0].start - c["true_start"]) <= 1.5
            e = s and got[0].result == "send" and abs(got[0].end - (c["true_finish"] or 26.6)) <= 1.5
            starts += s; ends += e
    return f"start {starts/n:4.0%}  start+finish {ends/n:4.0%}"

print("within 1.5 s of the annotation (clip 4 finish taken as 26.6)")
for reach in (0.06, 0.08, 0.10, 0.12, 0.15):
    print(f"reach {reach:.2f} | exact taps {score(reach, 0, 0, 1)} | taps +-3% {score(reach, .03, 0, 25)} | mat +-2% {score(reach, 0, .02, 25)}")

print("simulated fall: climb to T, then the same poses backwards at 4x speed down to the mat")
for (k, m), (t, p) in data.items():
    c = clips[k]
    for T in (8, 16):
        i = int(T * 10)
        q = np.concatenate([p[:i], p[i:0:-4], np.repeat(p[:1], 15, 0)])
        got = run(Route(c["start"], c["finish"], c["mat_y"]), np.arange(len(q)) / 10, q)
        print(k, m, f"back on the mat by {(i + i // 4) / 10:.1f}:", [(round(g.start, 1), g.end and round(g.end, 1), g.result) for g in got])
