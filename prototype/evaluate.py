"""Detector against recordings annotated by eye. Usage: python evaluate.py [rtm|phone|session|session-phone|mine]
"phone" uses the poses found by the phone itself: run ReplayTest, then tools/pull_poses.sh.
"session": a whole session with two climbers, labelled by eye (data/session.pkl). "session-phone": the same, poses of the phone.
"mine": climbs filmed with the app (tools/pull_moves.sh), compared with what it decided then and the user's send or attempt.

Raw recordings (data/raw.json) were annotated on frames 0.2 s apart: the last foot leaves the ground, the first
contact with it.
Clips trimmed for posting (clips.json) start just before the climb and end at the top.
"""
import csv, glob, gzip, json, os, pickle, sys
import numpy as np
from sendcam.detector import run


OFF = 0.5  # seconds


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


USED = [11, 12, 15, 16, 23, 24, 27, 28, 29, 30, 31, 32]  # the landmarks in the app's files, see Habits.kt


def read_moves(path):
    rows = {}
    for line in gzip.open(path, "rt"):
        ms, *v = line.strip().split(",")
        people = rows.setdefault(int(ms) / 1000, [])
        if v:
            people.append(np.zeros((33, 2)))
            people[-1][USED] = np.array(v, float).reshape(-1, 2) / 10_000
    poses = np.full((len(rows), 3, 33, 2), np.nan)
    for i, people in enumerate(rows.values()):
        poses[i, :len(people)] = np.reshape(people, (-1, 33, 2))
    return np.array(list(rows)), poses


def load(model):
    """(name, times, poses, [(start, end, result)]) of every recording"""
    if model == "phone":
        for name, c in json.load(open("../data/raw.json")).items():
            if os.path.exists(path := f"../data/phone/{name[9:]}.csv"):
                yield name[9:], *read_csv(path), [(*x, "attempt")[:3] for x in c["climbs"]]
        return
    if model.startswith("session"):  # a whole session, labelled by hand: poses found by the PC ("session") or the phone ("session-phone")
        for name, _, pc, phone, climbs in pickle.load(open("../data/session.pkl", "rb"))["recs"]:
            if found := phone if model == "session-phone" else pc:
                yield name, *found, [(start or 0.0, end, result) for start, end, result, _ in climbs]
        return
    if model == "mine":
        for c in csv.DictReader(open("../data/moves/climbs.csv")):
            if os.path.exists(path := f"../data/moves/{c['climb']}.csv.gz"):
                yield f"climb {c['climb']}", *read_moves(path), [(int(c["start"]) / 1000, int(c["end"]) / 1000, "send" if c["is_send"] == "1" else "attempt")]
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
    total = found = false = wrong = early = late = ends = 0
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
            wrong += bad; early += g.start < s - OFF; late += g.start > s + OFF
            fell = len(name) > 2 or model.startswith("session")  # the clips stop at the top
            ends += fell and abs(g.end - e) > OFF
            top = f", top at {g.top_at:.1f}, let go {g.let_go and round(g.let_go, 1)}" if g.result == "send" else ""
            print(f"   {s:5.1f}-{e:5.1f} {want:7s}  {g.start:5.1f}-{g.end:5.1f} {g.result}{top}{'  WRONG' if bad else ''}{f'  start {g.start - s:+.1f}' if abs(g.start - s) > OFF else ''}{f'  end {g.end - e:+.1f}' if fell and abs(g.end - e) > OFF else ''}")
        false += len(left)
        for g in left:
            print(f"      extra: {g.start:.1f}-{g.end:.1f} {g.result}")
    print(f"\n{model}: {found}/{total} climbs found, {false} extra, {wrong} wrong send/attempt, more than {OFF} s off: {early} starts early, {late} late, {ends} ends")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "rtm")
