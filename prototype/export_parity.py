"""Writes poses and expected results to data/parity/, for the Kotlin unit test that compares both detectors."""
import json, os
import numpy as np
from sendcam.detector import Route, run
os.makedirs("../data/parity", exist_ok=True)
for n, c in json.load(open("../data/raw.json")).items():
    for m in ("full", "lite"):
        d = np.load(f"../data/poses/{n}_{m}.npz")
        # rounded like the file, so that both sides see the same numbers
        t = [float(f"{x:.4f}") for x in d["t"]]; P = np.round(d["poses"].astype(float), 5)
        got = run(Route(c["start"], c["finish"], c["mat_y"], aspect=9 / 16), t, P)
        with open(f"../data/parity/{n}_{m}.csv", "w") as f:
            f.write(",".join(map(str, [*c["finish"][0], c["mat_y"], 9 / 16, *np.ravel(c["start"])])) + "\n")
            f.write(";".join(f"{g.start:.1f} {g.end:.1f} {g.result.upper()}" for g in got) + "\n")
            for x, people in zip(t, P):
                rows = [p for p in people if np.isfinite(p[0, 0])]
                for p in rows: f.write(f"{x:.4f}," + ",".join(f"{v:.5f}" for v in p[:, :2].ravel()) + "\n")
                if not rows: f.write(f"{x:.4f},\n")
