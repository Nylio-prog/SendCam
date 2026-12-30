"""Contact sheet with the skeleton drawn, to check by eye that tracking is right."""
import glob, json, sys
import cv2, numpy as np
k, model, out = sys.argv[1:4]
c = json.load(open("clips.json"))[k]
d = np.load(glob.glob(f"../data/poses/{k}_*_{model}.npz")[0])
cap = cv2.VideoCapture(glob.glob(f"../data/videos/{k}_*.mp4")[0]); fps = cap.get(5)
L = [(11,12),(11,13),(13,15),(12,14),(14,16),(11,23),(12,24),(23,24),(23,25),(25,27),(24,26),(26,28)]
tiles = []
for i in np.linspace(0, len(d["t"]) - 1, 20).astype(int):
    cap.set(1, round(d["t"][i] * fps)); ok, im = cap.read()
    if not ok: continue
    im = cv2.resize(im, (300, 400)); s = np.array([300, 400])
    for p in d["poses"][i]:
        if np.isfinite(p[0, 0]):
            q = (p[:, :2] * s).astype(int)
            for a, b in L: cv2.line(im, tuple(map(int, q[a])), tuple(map(int, q[b])), (0, 255, 0), 2)
    for h, col in [(c["start"], (255, 255, 0)), (c["finish"], (0, 255, 255))]:
        for x, y in h: cv2.circle(im, (int(x * 300), int(y * 400)), 40, col, 1)
    cv2.line(im, (0, int(c["mat_y"] * 400)), (300, int(c["mat_y"] * 400)), (0, 0, 255), 1)
    cv2.putText(im, f"{d['t'][i]:.1f}", (4, 390), 0, .6, (0, 0, 255), 2); tiles.append(im)
while len(tiles) < 20: tiles.append(np.zeros((400, 300, 3), np.uint8))
cv2.imwrite(out, np.vstack([np.hstack(tiles[r:r+10]) for r in (0, 10)]))
