"""Learns detector.STEP: how much each sign says that the climber steps from the ground onto the wall.

Usage: python learn_start.py. Prints the weights, and how often the chosen moment is wrong for recordings that were not
learned from. The line that counts is "first days -> session": another day, framing and climber than the ones learned from.
A new sign must make that one better, not only the others. Copy the weights into detector.py and ClimbDetector.kt by hand, then run evaluate.py and export_parity.py.
"""
import numpy as np
from evaluate import load
from sendcam.detector import SIGNS, Detector, _signs


def climbs():
    """(recording, signs of every moment where the feet go up, seconds from the real start) per climb"""
    body = Detector()._body
    for source in ("session", "session-phone", "rtm"):
        for name, times, poses, labels in load(source):
            seen = []
            for t, people in zip(times, poses):
                found = [b for b in (body(p[:, :2].astype(float)) for p in people if np.isfinite(p[0, 0])) if 0.02 < b.hip[0] < 0.98]
                if found:
                    seen.append((float(t), max(found, key=lambda b: b.size)))
            before = -99
            for start, end, _ in labels:
                end = float(end or times[-1])
                if start > 1:
                    past = [p for p in seen if p[0] >= max(start - 8, before + 0.5)]
                    rows = [(t - start, s) for i, (t, _) in enumerate(past[:-1]) if t < min(end - 0.3, start + 12) and (s := _signs(past, i, end))]
                    if rows and min(abs(d) for d, _ in rows) <= 0.5:
                        yield name, np.array([s for _, s in rows]), np.array([d for d, _ in rows]), source != "rtm"
                before = end


def learn(data, rounds=300):
    """Makes the real start the likeliest of all moments of its climb."""
    every = np.concatenate([x for _, x, *_ in data])
    mean, spread = every.mean(0), every.std(0) + 1e-6
    w, speed = np.zeros(len(mean)), np.zeros(len(mean))
    sets = [((x - mean) / spread, np.abs(d) <= max(0.35, np.abs(d).min())) for _, x, d, _ in data]
    for _ in range(rounds):
        slope = -0.01 * w * len(sets)
        for z, right in sets:
            p = np.exp(z @ w - (z @ w).max()); p /= p.sum()
            slope += z.T @ (p * right / (p * right).sum() - p)
        speed = 0.9 * speed + slope / len(sets)
        w = w + 0.3 * speed
    return w / spread


def off(w, data):
    """The climbs for which another moment was chosen, and by how many seconds"""
    return [(c[0], round(float(d), 1)) for c in data if abs(d := c[2][np.argmax(c[1] @ w)]) > 0.5]


if __name__ == "__main__":
    data = list(climbs())
    session, first = [c for c in data if c[3]], [c for c in data if not c[3]]
    print(f"learned -> tested, more than 0.5 s off: first days -> session {len(off(learn(first), session))} of {len(session)}, "
          f"session -> first days {len(off(learn(session), first))} of {len(first)}")
    names = sorted({c[0] for c in data})
    wrong = []
    for k in range(6):
        test = set(names[k::6])
        wrong += off(learn([c for c in data if c[0] not in test]), [c for c in data if c[0] in test])
    print(f"other recordings: {len(wrong)} of {len(data)}", wrong)
    w = learn(data)
    print(*(f"  {v:5.1f}  {name}" for v, name in zip(w, SIGNS)), sep="\n")
    print("STEP = (" + ", ".join(f"{v:.1f}" for v in w) + ")")
