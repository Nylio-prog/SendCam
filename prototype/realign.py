"""Can hold markers follow the wall when the phone was moved? Transfers the taps of one recording to another
one of the same route and compares them with the taps made there by hand."""
import itertools, json, time
import cv2
import numpy as np

C = json.load(open("../data/raw.json"))
SETS = [["124911", "130009", "130230", "130310"], ["130957", "131222", "131601", "131713"]]
W, H = 540, 960

def frame(n, t):
    cap = cv2.VideoCapture(f"../data/raw/20261230_{n}.mp4"); cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000)
    return cv2.cvtColor(cv2.resize(cap.read()[1], (W, H), interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)

def features(im, kind):
    f = cv2.SIFT_create(2000) if kind == "sift" else cv2.ORB_create(3000)
    return f.detectAndCompute(im, None)

def transfer(a, b, pts, kind):
    (ka, da), (kb, db) = a, b
    m = cv2.BFMatcher(cv2.NORM_L2 if kind == "sift" else cv2.NORM_HAMMING).knnMatch(da, db, k=2)
    m = [x for x, y in (p for p in m if len(p) == 2) if x.distance < .75 * y.distance]
    if len(m) < 12: return None, len(m)
    A = np.float32([ka[x.queryIdx].pt for x in m]); B = np.float32([kb[x.trainIdx].pt for x in m])
    G, mask = cv2.findHomography(A, B, cv2.RANSAC, 12)
    if G is None: return None, 0
    ok = mask.ravel() > 0; A, B = A[ok], B[ok]
    out = []
    for x, y in pts:
        p = np.float32([x * W, y * H]); g = cv2.perspectiveTransform(p[None, None], G)[0, 0]
        near = np.argsort(np.hypot(*(A - p).T))[:12]  # the wall is not flat: correct with the closest matches
        pred = cv2.perspectiveTransform(A[near][None], G)[0]
        out.append((g + np.median(B[near] - pred, axis=0)) / (W, H))
    return np.array(out), int(ok.sum())

im = {n: frame(n, 1.0) for s in SETS for n in s}
for kind in ("orb", "sift"):
    t0 = time.time(); F = {n: features(i, kind) for n, i in im.items()}; ft = (time.time() - t0) / len(F) * 1000
    errs = []
    for s in SETS:
        for a, b in itertools.permutations(s, 2):
            ca, cb = C["20261230_" + a], C["20261230_" + b]
            got, n = transfer(F[a], F[b], ca["start"] + ca["finish"], kind)
            want = np.array(cb["start"] + cb["finish"])
            e = np.hypot(*((got - want) * (9 / 16, 1)).T) if got is not None else np.array([9, 9])
            errs.append(e)
            if kind == "sift" or e.max() > .05: print(kind, a, "->", b, "matches", n, "error start %.3f finish %.3f" % tuple(e))
    errs = np.array(errs); print(f"{kind}: {ft:.0f} ms per image, all markers within 0.05 in {np.mean(errs.max(1) < .05):.0%} of moves, median {np.median(errs):.3f}")
