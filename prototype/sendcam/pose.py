"""Extract body poses from a video at a low rate, as the phone app would.

Usage: python -m sendcam.pose VIDEO MODEL.task OUT.npz [--fps 10] [--height 640]
"""
import argparse
import time

import cv2
import mediapipe as mp
import numpy as np
from mediapipe.tasks.python import BaseOptions, vision

from sendcam.detector import Detector


def _landmarker(model, mode, people):
    return vision.PoseLandmarker.create_from_options(vision.PoseLandmarkerOptions(
        base_options=BaseOptions(model_asset_path=model),
        running_mode=mode,
        num_poses=people,
        min_pose_detection_confidence=0.4,
        min_pose_presence_confidence=0.4,
        min_tracking_confidence=0.4,
    ))


def _look(landmarker, picture, box, t=None):
    """People (n, 33, 3) in one part (x, y, width, height in pixels) of the picture, in fractions of the whole picture."""
    x, y, w, h = box
    part = np.ascontiguousarray(picture[y:y + h, x:x + w])
    image = mp.Image(mp.ImageFormat.SRGB, part)
    result = landmarker.detect(image) if t is None else landmarker.detect_for_video(image, int(t * 1000))
    H, W = picture.shape[:2]
    return [np.array([((m.x * w + x) / W, (m.y * h + y) / H, m.visibility) for m in marks]) for marks in result.pose_landmarks]


def pictures(video, fps=10.0, height=640):
    """(time, RGB picture) of a video, upright and as small as the app sees them."""
    cap = cv2.VideoCapture(video)
    next_t = 0.0
    while cap.grab():
        t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000  # phone videos have a variable frame rate
        if t + 1e-6 < next_t:
            continue
        next_t += 1.0 / fps
        frame = cap.retrieve()[1]
        h, w = frame.shape[:2]
        frame = cv2.resize(frame, (round(w * height / h), height), interpolation=cv2.INTER_AREA)
        yield t, cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
    cap.release()


def extract(video, model, fps=10.0, height=640, people=3, follow=True):
    """Return times (T,), poses (T, people, 33, 3 = x, y, visibility; NaN if absent), ms per frame.

    follow: when nobody is found in the whole picture, look closely where the climber was a moment ago.
    """
    times, poses, cost = [], [], []
    detector = Detector()
    mode = vision.RunningMode
    with _landmarker(model, mode.VIDEO, people) as wide, _landmarker(model, mode.IMAGE, 1) as close:
        for t, picture in pictures(video, fps, height):
            t0 = time.perf_counter()
            found = _look(wide, picture, (0, 0, picture.shape[1], height), t)
            if follow and (box := detector.focus(t, bool(found), picture.shape[1], height)):
                found = _look(close, picture, box)
            cost.append((time.perf_counter() - t0) * 1000)
            if detector.step(t, found) == "end":
                detector.next_climb()
            row = np.full((people, 33, 3), np.nan, np.float32)
            for p, marks in enumerate(found[:people]):
                row[p] = marks
            times.append(t)
            poses.append(row)
    return np.array(times), np.array(poses), np.array(cost)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("model")
    ap.add_argument("out")
    ap.add_argument("--fps", type=float, default=10.0)
    ap.add_argument("--height", type=int, default=640)
    ap.add_argument("--whole", action="store_true", help="always look at the whole picture")
    a = ap.parse_args()
    t, p, c = extract(a.video, a.model, a.fps, a.height, follow=not a.whole)
    np.savez_compressed(a.out, t=t, poses=p, ms=c)
    n = np.isfinite(p[:, :, 0, 0]).sum(axis=1)
    print(f"{a.out}: frames={len(t)} found={np.mean(n > 0):.0%} several={np.mean(n > 1):.0%} ms={np.median(c):.0f}")
