"""Writes real pictures and the bodies found in them to data/parity/tracker/, for the Kotlin unit test that compares both trackers."""
import itertools, os
import numpy as np
from sendcam import rtm
from sendcam.pose import pictures

os.makedirs(out := "../data/parity/tracker", exist_ok=True)
for name, start, end in (("20261230_125406", 3.5, 7), ("20261230_131222", 13.5, 17)):
    asked = []
    people = rtm.People("../models/pose_landmarker_full.task")
    tracker = rtm.Tracker(rtm.Pose("../models/rtmpose_m_feet.onnx"), lambda p: asked.append(people(p)) or asked[-1])
    with open(f"{out}/{name[9:]}.rgb", "wb") as rgb, open(f"{out}/{name[9:]}.txt", "w") as txt:
        for t, picture in itertools.takewhile(lambda x: x[0] < end, pictures(f"../data/raw/{name}.mp4")):
            if t < start:
                continue
            asked.clear()
            found = tracker.find(picture)
            rgb.write(picture.tobytes())
            numbers = lambda rows: ";".join(" ".join(f"{v:.3f}" for v in np.ravel(r)) for r in rows)
            txt.write(f"{picture.shape[1]} {picture.shape[0]}|{numbers(asked[0]) if asked else 'none'}|{numbers(found)}\n")
