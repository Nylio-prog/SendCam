"""Video of what the pose model and the detector see, on the analysed frames only (10 per second).

Usage: python render.py RAW_NAME FROM TO OUT.mp4 [MODEL]
"""
import json, subprocess, sys
import cv2
import numpy as np
from sendcam.detector import Config, Detector, Route

name, t0, t1, out = sys.argv[1], float(sys.argv[2]), float(sys.argv[3]), sys.argv[4]
model = sys.argv[5] if len(sys.argv) > 5 else "full"
c = json.load(open("../data/raw.json"))[name]
d = np.load(f"../data/poses/{name}_{model}.npz")
W, H = 540, 960
BONES = [(11,12),(11,13),(13,15),(12,14),(14,16),(11,23),(12,24),(23,24),(23,25),(25,27),(24,26),(26,28),
         (27,29),(29,31),(27,31),(28,30),(30,32),(28,32),(15,17),(15,19),(16,18),(16,20)]
det = Detector(Route(c["start"], c["finish"], c["mat_y"], aspect=9 / 16), Config())
state, last = {}, "waiting"
for i, t in enumerate(d["t"]):
    if det.step(float(t), d["poses"][i]) == "end":
        last = det.next_climb().result.upper()
    state[i] = "CLIMBING" if det.climb else last
enc = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{W}x{H}", "-r", "10", "-i", "-",
                        "-c:v", "libx264", "-crf", "24", "-preset", "veryfast", "-pix_fmt", "yuv420p", out], stdin=subprocess.PIPE)
def text(im, s, y, col, k=.8):
    cv2.putText(im, s, (12, y), 0, k, (0, 0, 0), 5, cv2.LINE_AA); cv2.putText(im, s, (12, y), 0, k, col, 2, cv2.LINE_AA)
cap = cv2.VideoCapture(f"../data/raw/{name}.mp4"); i = 0; n = found = 0
while i < len(d["t"]) and cap.grab():
    t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
    if t < d["t"][i] - 1e-4: continue
    if t0 <= t <= t1:
        im = cv2.resize(cap.retrieve()[1], (W, H), interpolation=cv2.INTER_AREA)
        for holds, col in ((c["start"], (255, 200, 0)), (c["finish"], (0, 215, 255))):
            for x, y in holds: cv2.circle(im, (int(x * W), int(y * H)), int(det.cfg.reach * H), col, 2, cv2.LINE_AA)
        cv2.line(im, (0, int(c["mat_y"] * H)), (W, int(c["mat_y"] * H)), (80, 80, 255), 2)
        people = [p for p in d["poses"][i] if np.isfinite(p[0, 0])]
        for p in people:
            q = [(int(x * W), int(y * H)) for x, y, _ in p]
            for a, b in BONES: cv2.line(im, q[a], q[b], (80, 255, 80), 3, cv2.LINE_AA)
            for k in range(33): cv2.circle(im, q[k], 4, (255, 255, 255) if p[k, 2] > .5 else (0, 140, 255), -1, cv2.LINE_AA)
        n += 1; found += bool(people)
        text(im, f"{t:.1f} s   {state[i]}", 36, (255, 255, 255))
        if not people: text(im, "no body found", 72, (80, 80, 255))
        enc.stdin.write(im.tobytes())
    i += 1
    if t > t1: break
enc.stdin.close(); enc.wait()
print(f"{name} {t0:.0f}-{t1:.0f}s: body found in {found}/{n} frames")
