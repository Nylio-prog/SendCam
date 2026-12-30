"""Detector against recordings annotated by eye. Usage: python evaluate.py [full|lite|phone]
"phone" uses the poses found by the phone itself: run ReplayTest, then tools/pull_poses.sh.

Raw recordings (data/raw.json) were annotated on frames 1 s apart, so times are +-0.5 s.
Clips trimmed for posting (clips.json) start just before the climb and end at the top.
"""
import glob, json, os, sys
import numpy as np
from sendcam.detector import run


def read_csv(path):
    rows = {}
    for line in open(path):
        t, *v = line.strip().split(",")
        rows.setdefault(float(t), []).extend([np.array(v, float).reshape(33, 2)] if len(v) == 66 else [])
    poses = np.full((len(rows), 3, 33, 2), np.nan)
    for i, people in enumerate(rows.values()):
        for k, p in enumerate(people):
            poses[i, k] = p
    return np.array(list(rows)), poses


def load(model):
    """(name, times, poses, [(start, end, result)]) of every recording"""
    if model == "phone":
        for name, c in json.load(open("../data/raw.json")).items():
            if os.path.exists(path := f"../data/phone/{name[9:]}.csv"):
                yield name[9:], *read_csv(path), [(*x, "attempt")[:3] for x in c["climbs"]]
        return
    out = []
    for name, c in json.load(open("../data/raw.json")).items():
        out.append((name[9:], f"../data/poses/{name}_{model}.npz", [(*x, "attempt")[:3] for x in c["climbs"]]))
    for name, c in json.load(open("clips.json")).items():
        out.append((name, glob.glob(f"../data/poses/{name}_*_{model}.npz")[0], [(c["true_start"], c["true_finish"], "send" if c["true_finish"] else "cut")]))
    for name, path, climbs in out:
        d = np.load(path)
        yield name, d["t"], d["poses"], climbs


def main(model):
    total = found = false = wrong = early = late = 0
    for name, t, poses, climbs in load(model):
        left = run(t, poses)
        print(name)
        for s, e, want in climbs:
            total += 1
            e = e or float(t[-1])
            g = next((g for g in left if g.start < e and g.end > s), None)
            if g is None:
                print(f"   {s:5.1f}-{e:5.1f} {want:7s}  MISSED"); continue
            left.remove(g); found += 1
            bad = want != "cut" and (g.result == "send") != (want == "send")
            wrong += bad; early += g.start < s - 1.5; late += g.start > s + 1
            top = f", top at {g.top_at:.1f}" if g.result == "send" else ""
            print(f"   {s:5.1f}-{e:5.1f} {want:7s}  {g.start:5.1f}-{g.end:5.1f} {g.result}{top}{'  WRONG' if bad else ''}{f'  start {g.start - s:+.1f}' if abs(g.start - s) > 1 else ''}")
        false += len(left)
        for g in left:
            print(f"      extra: {g.start:.1f}-{g.end:.1f} {g.result}")
    print(f"\n{model}: {found}/{total} climbs found, {false} extra, {wrong} wrong send/attempt, start >1.5 s early {early}, >1 s late {late}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "full")
