"""Writes poses and expected results to data/parity/, for the Kotlin unit test that compares both detectors."""
import os
import numpy as np
from evaluate import load
from sendcam.detector import run

os.makedirs("../data/parity", exist_ok=True)
for m in ("rtm", "full", "fill", "lite", "phone", "session", "session-phone"):
    for name, times, poses, _ in load(m):
        # rounded like the file, so that both sides see the same numbers
        t = [float(f"{x:.4f}") for x in times]
        P = np.round(poses.astype(float), 5)
        with open(f"../data/parity/{name}_{m}.csv", "w") as f:
            f.write(";".join(f"{g.start:.1f} {g.end:.1f} {g.result.upper()} {g.top_y:.2f} {-1 if g.let_go is None else g.let_go:.1f}" for g in run(t, P)) + "\n")
            for x, people in zip(t, P):
                rows = [p for p in people if np.isfinite(p[0, 0])]
                for p in rows:
                    f.write(f"{x:.4f}," + ",".join(f"{v:.5f}" for v in p[:, :2].ravel()) + "\n")
                if not rows:
                    f.write(f"{x:.4f},\n")
