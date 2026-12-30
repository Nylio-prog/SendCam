"""Extract body poses from a video at a low rate, as the phone app would.

Usage: python -m sendcam.pose VIDEO MODEL.task OUT.npz [--fps 10] [--height 640]
"""
import argparse
import time

import cv2
import mediapipe as mp
import numpy as np
from mediapipe.tasks.python import BaseOptions, vision


def extract(video, model, fps=10.0, height=640, people=3):
    """Return times (T,), poses (T, people, 33, 3 = x, y, visibility; NaN if absent), ms per frame."""
    options = vision.PoseLandmarkerOptions(
        base_options=BaseOptions(model_asset_path=model),
        running_mode=vision.RunningMode.VIDEO,
        num_poses=people,
        min_pose_detection_confidence=0.4,
        min_pose_presence_confidence=0.4,
        min_tracking_confidence=0.4,
    )
    cap = cv2.VideoCapture(video)
    times, poses, cost = [], [], []
    next_t = 0.0
    with vision.PoseLandmarker.create_from_options(options) as landmarker:
        while cap.grab():
            t = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000  # phone videos have a variable frame rate
            if t + 1e-6 < next_t:
                continue
            next_t += 1.0 / fps
            _, frame = cap.retrieve()
            h, w = frame.shape[:2]
            frame = cv2.resize(frame, (round(w * height / h), height), interpolation=cv2.INTER_AREA)
            image = mp.Image(mp.ImageFormat.SRGB, cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
            t0 = time.perf_counter()
            result = landmarker.detect_for_video(image, int(t * 1000))
            cost.append((time.perf_counter() - t0) * 1000)
            row = np.full((people, 33, 3), np.nan, np.float32)
            for p, marks in enumerate(result.pose_landmarks[:people]):
                row[p] = [(m.x, m.y, m.visibility) for m in marks]
            times.append(t)
            poses.append(row)
    cap.release()
    return np.array(times), np.array(poses), np.array(cost)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("model")
    ap.add_argument("out")
    ap.add_argument("--fps", type=float, default=10.0)
    ap.add_argument("--height", type=int, default=640)
    a = ap.parse_args()
    t, p, c = extract(a.video, a.model, a.fps, a.height)
    np.savez_compressed(a.out, t=t, poses=p, ms=c)
    n = np.isfinite(p[:, :, 0, 0]).sum(axis=1)
    print(f"{a.out}: frames={len(t)} found={np.mean(n > 0):.0%} several={np.mean(n > 1):.0%} ms={np.median(c):.0f}")
