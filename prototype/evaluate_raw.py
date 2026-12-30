"""Detector against raw, untrimmed recordings. Annotated by eye on frames 1 s apart, so times are +-0.5 s."""
import json, sys
import numpy as np
from sendcam.detector import Route, run

model = sys.argv[1] if len(sys.argv) > 1 else "full"
total = found = covered = false = 0
for name, c in json.load(open("../data/raw.json")).items():
    d = np.load(f"../data/poses/{name}_{model}.npz")
    got = run(Route(c["start"], c["finish"], c["mat_y"], aspect=9 / 16), d["t"], d["poses"])
    last = float(d["t"][-1])
    left = list(got)
    print(name[9:])
    for s, e, *res in c["climbs"]:
        total += 1
        hit = next((g for g in left if g.start < e and (g.end or last) > s), None)
        if hit is None:
            print(f"   {s:5.1f}-{e:5.1f}  MISSED"); continue
        left.remove(hit); found += 1
        end = hit.end if hit.end is not None else last
        ok = max(0, hit.start - 5) <= s + .5 and min(last, end + 2) >= min(last, e)  # does the saved clip hold the whole climb?
        covered += ok
        want = res[0] if res else "attempt"
        print(f"   {s:5.1f}-{e:5.1f}  {hit.start:5.1f}-{end:5.1f} {hit.result}{'' if hit.result == want else f' (should be {want})'}{'' if ok else '  CUT'}")
    false += len(left)
    for g in left: print(f"      false: {g.start:.1f}-{g.end} {g.result}")
print(f"\n{model}: {found}/{total} climbs found, {covered}/{total} complete in the saved clip, {false} false")
