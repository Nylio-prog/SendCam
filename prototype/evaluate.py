"""Compare detected start/finish with hand-annotated times, on cached poses."""
import glob, json, sys
import numpy as np
from sendcam.detector import Route, run

clips = json.load(open("clips.json"))
f = lambda v: "  -  " if v is None else f"{v:5.1f}"
for model in sys.argv[1:] or ["lite", "full", "heavy"]:
    for k, c in clips.items():
        d = np.load(glob.glob(f"../data/poses/{k}_*_{model}.npz")[0])
        got = run(Route(c["start"], c["finish"], c["mat_y"]), d["t"], d["poses"])
        print(model, k, f"truth {f(c['true_start'])} {f(c['true_finish'])} |",
              "; ".join(f"{f(g.start)} {f(g.end)} {g.result}" for g in got) or "nothing", f"| video ends {d['t'][-1]:.1f}")
