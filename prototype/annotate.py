"""Images to annotate a video by hand: OUT_bg.jpg (empty wall with a 0.1 grid) and OUT_time.jpg (time-stamped frames).

Usage: python annotate.py VIDEO OUT [--fps 1] [--from S] [--to S] [--cols 25] [--width 100]
"""
import argparse
import cv2
import numpy as np

ap = argparse.ArgumentParser()
ap.add_argument("video"); ap.add_argument("out")
ap.add_argument("--fps", type=float, default=1); ap.add_argument("--cols", type=int, default=25)
ap.add_argument("--from", dest="t0", type=float, default=0); ap.add_argument("--to", dest="t1", type=float, default=1e9)
ap.add_argument("--width", type=int, default=100)
a = ap.parse_args()

cap = cv2.VideoCapture(a.video)
tiles, big, due, bg_due = [], [], a.t0, 0
while cap.grab():
    t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
    if t > a.t1: break
    want, want_bg = t >= due, t >= bg_due
    if not (want or want_bg): continue
    _, im = cap.retrieve(); h, w = im.shape[:2]
    if want_bg:
        bg_due = t + 3; big.append(cv2.resize(im, (400, round(400 * h / w)), interpolation=cv2.INTER_AREA))
    if want:
        due += 1 / a.fps
        s = cv2.resize(im, (a.width, round(a.width * h / w)), interpolation=cv2.INTER_AREA)
        cv2.putText(s, f"{t:.1f}", (2, 14), 0, .45, (0, 0, 0), 3); cv2.putText(s, f"{t:.1f}", (2, 14), 0, .45, (0, 255, 255), 1)
        tiles.append(s)
while len(tiles) % a.cols: tiles.append(np.zeros_like(tiles[0]))
cv2.imwrite(a.out + "_time.jpg", np.vstack([np.hstack(tiles[i:i + a.cols]) for i in range(0, len(tiles), a.cols)]))
bg = np.median(np.array(big), axis=0).astype(np.uint8); H, W = bg.shape[:2]
for i in range(1, 10):
    cv2.line(bg, (W * i // 10, 0), (W * i // 10, H), (255, 255, 255), 1); cv2.line(bg, (0, H * i // 10), (W, H * i // 10), (255, 255, 255), 1)
    cv2.putText(bg, f".{i}", (W * i // 10 + 1, 10), 0, .4, (0, 255, 255), 1); cv2.putText(bg, f".{i}", (1, H * i // 10 - 2), 0, .4, (0, 255, 255), 1)
cv2.imwrite(a.out + "_bg.jpg", bg)
