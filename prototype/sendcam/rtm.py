"""Follow people with RTMPose, which also places hands and feet that are partly hidden.

RTMPose needs to know where somebody is. YOLOX says so now and then. In between, the
pose is looked for where the body was heading in the picture before.
Tracker.kt and BodyFinder.kt are the same code in Kotlin. Positions are pixels of the picture.
"""
import cv2
import numpy as np
import onnxruntime as ort

W, H = 192, 256
MEAN, STD = np.array([123.675, 116.28, 103.53], np.float32), np.array([58.395, 57.12, 57.375], np.float32)
# the 26 points of RTMPose at their place among the 33 the detector knows, numbered like in MediaPipe
POINTS = {0: 0, 7: 3, 8: 4, 11: 5, 12: 6, 13: 7, 14: 8, 15: 9, 16: 10, 23: 11, 24: 12, 25: 13, 26: 14, 27: 15, 28: 16, 29: 24, 30: 25, 31: 20, 32: 21}
BODY = [5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 20, 21, 24, 25]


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


def session(path, threads=2):
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    return ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])


class Pose:
    def __init__(self, path):
        self.net = session(path)
        self.runs = 0

    def __call__(self, picture, box, pad=1.25):
        """26 points (x, y, score) of the person in this box (left, top, right, bottom). picture: RGB."""
        self.runs += 1
        x, y = (box[0] + box[2]) / 2, (box[1] + box[3]) / 2
        k = min(W / max(box[2] - box[0], 1), H / max(box[3] - box[1], 1)) / pad  # model pixels per picture pixel
        part = cv2.warpAffine(picture, np.array([[k, 0, W / 2 - k * x], [0, k, H / 2 - k * y]]), (W, H), flags=cv2.INTER_LINEAR)
        data = ((part - MEAN) / STD).transpose(2, 0, 1)[None].astype(np.float32)
        px, py = (a[0] for a in self.net.run(None, {self.net.get_inputs()[0].name: data}))
        score = np.minimum(px.max(1), py.max(1))
        return np.stack([(px.argmax(1) / 2 - W / 2) / k + x, (py.argmax(1) / 2 - H / 2) / k + y, score], 1)


class People:
    """Finds people in the whole picture."""
    def __init__(self, path, size=416, least=0.3):
        self.net, self.size, self.least, self.runs = session(path), size, least, 0

    def __call__(self, picture):
        self.runs += 1
        h, w = picture.shape[:2]
        k = min(self.size / h, self.size / w)
        full = np.full((self.size, self.size, 3), 114, np.uint8)
        full[:int(h * k), :int(w * k)] = cv2.resize(picture, (int(w * k), int(h * k)), interpolation=cv2.INTER_LINEAR)
        data = full[:, :, ::-1].transpose(2, 0, 1)[None].astype(np.float32)  # this one wants BGR
        found = self.net.run(None, {self.net.get_inputs()[0].name: data})[0].reshape(-1, 5)
        return [b[:4] / k for b in found if b[4] > self.least]


def _overlap(a, b):
    i = max(min(a[2], b[2]) - max(a[0], b[0]), 0) * max(min(a[3], b[3]) - max(a[1], b[1]), 0)
    area = lambda c: (c[2] - c[0]) * (c[3] - c[1])
    return i / max(area(a) + area(b) - i, 1e-6)


class _Someone:
    def __init__(self, points, box):
        self.points, self.box, self.move, self.lost = points, box, np.zeros(2), 0


class Tracker:
    def __init__(self, pose, people, every=10, sure=0.4, good=0.6, most=3, patience=5, speed=0.8):
        self.pose, self.people = pose, people
        self.every, self.sure, self.good, self.most, self.patience, self.speed = every, sure, good, most, patience, speed
        self.known, self.count = [], 0

    @staticmethod
    def _score(p):
        return p[BODY, 2].mean()

    @staticmethod
    def _box(p):
        p = p[p[:, 2] > 0.3]
        return np.array([*p[:, :2].min(0), *p[:, :2].max(0)]) if len(p) >= 6 else None

    def _look(self, picture, box):
        """The pose around here, looked at again when the box was not well placed. None if nobody is there."""
        p = self.pose(picture, box)
        if self._score(p) < self.good and (b := self._box(p)) is not None:
            q = self.pose(picture, b)
            p = max(p, q, key=self._score)
        b = self._box(p)
        return (p, b) if b is not None and self._score(p) > self.sure else None

    def find(self, picture, only=None):
        """Points of everybody (26 x 3), the ones followed the longest first. only: points found in the picture
        before. Nobody else is looked for as long as this person is seen."""
        now = []
        if only is not None:
            self.known = [s for s in self.known if s.points is only]
        for s in self.known:
            shift = s.move * self.speed
            seen = self._look(picture, s.box + np.tile(shift, 2))
            if seen and all(_overlap(seen[1], o.box) < 0.5 for o in now if not o.lost):
                n = _Someone(*seen)
                both = (n.points[BODY, 2] > 0.3) & (s.points[BODY, 2] > 0.3)
                if both.any() and not s.lost:
                    n.move = np.median((n.points - s.points)[BODY][both, :2], 0)
                now.append(n)
            elif not seen and s.lost < self.patience:
                s.box, s.lost = s.box + np.tile(shift, 2), s.lost + 1
                now.append(s)
        if (only is None and self.count % self.every == 0) or not any(not s.lost for s in now):
            for b in self.people(picture):
                there = [s for s in now if not s.lost]
                if len(there) < self.most and all(_overlap(b, s.box) < 0.3 for s in there) and (seen := self._look(picture, b)):
                    if all(_overlap(seen[1], s.box) < 0.5 for s in there):
                        now = [s for s in now if not (s.lost and _overlap(seen[1], s.box) > 0.1)] + [_Someone(*seen)]
        self.count += 1
        self.known = now
        return [s.points for s in now if not s.lost]


def light(picture, cells=(20, 36)):
    """How bright each part of the picture is, 0 to 255."""
    return cv2.resize(cv2.cvtColor(picture, cv2.COLOR_RGB2GRAY), cells, interpolation=cv2.INTER_AREA).astype(np.float32)


class Pace:
    """Which pictures the models look at, as they use most of the battery: all of them during a climb, few while nobody is
    there, and hardly any while nothing moves."""
    def __init__(self, climbing=0.0, waiting=0.2, empty=0.5, moved=4.0, same=1.0, same_empty=3.0):
        self.climbing, self.waiting, self.empty, self.moved, self.same, self.same_empty = climbing, waiting, empty, moved, same, same_empty
        self.t, self.light = None, None

    def __call__(self, t, light, climbing, anyone):
        """"look", "same" (as in the last picture that was looked at) or "skip"."""
        if self.t is not None:
            since, change = t - self.t + 0.02, light - self.light
            if since < (self.same if anyone else self.same_empty) and np.abs(change - np.median(change)).max() < self.moved:
                return "same"
            if since < (self.climbing if climbing else self.waiting if anyone else self.empty):
                return "skip"
        self.t, self.light = t, light
        return "look"


def for_detector(points, width, height):
    """The 33 points the detector knows, in fractions of the picture. The ones RTMPose does not have are at the left hip."""
    out = np.tile(points[11, :3] / [width, height, 1], (33, 1))
    for to, at in POINTS.items():
        out[to] = points[at] / [width, height, 1]
    return out


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser(description="Extract poses from a video to .npz")
    ap.add_argument("video"), ap.add_argument("rtmpose"), ap.add_argument("yolox"), ap.add_argument("out")
    a = ap.parse_args()
    tracker, times, poses = Tracker(Pose(a.rtmpose), People(a.yolox)), [], []
    for t, picture in pictures(a.video):
        row = np.full((3, 33, 3), np.nan, np.float32)
        for i, p in enumerate(tracker.find(picture)):
            row[i] = for_detector(p, picture.shape[1], picture.shape[0])
        times.append(t), poses.append(row)
    np.savez_compressed(a.out, t=times, poses=poses)
    print(f"{a.out}: frames={len(times)} found={np.mean(np.isfinite(np.array(poses)[:, 0, 0, 0])):.0%}")
