"""Decide when a climb starts and ends, one pose frame at a time.

Pure logic with no video or model dependency, so it can be ported to Kotlin as is.
Coordinates are fractions of the frame (x right, y down). Distances are in frame
heights, so `aspect` (width / height) corrects the x axis.
"""
from dataclasses import dataclass, field
from math import hypot, isfinite

# MediaPipe landmark indices
HANDS = ((15, 17, 19), (16, 18, 20))  # wrist, little finger, index finger
FEET = (27, 28, 29, 30, 31, 32)  # ankles, heels, toes
HIPS = (23, 24)


@dataclass
class Route:
    """What the user taps before climbing."""
    start: list  # [(x, y), ...] one or two start holds
    finish: list  # [(x, y), ...]
    mat_y: float  # feet lower than this are on the mat
    aspect: float = 0.75


@dataclass
class Config:
    reach: float = 0.10  # hand to hold distance, in frame heights
    start_hold_memory: float = 1.5  # hands were on the start hold at most this long ago
    off_mat: float = 0.5  # feet off the mat for this long = started
    on_mat: float = 0.5  # feet back on the mat for this long = attempt over
    finish_hold: float = 1.0  # both hands on the finish for this long = send
    margin: float = 0.01  # raises the mat line: feet right at the wall look slightly above it
    max_jump: float = 0.25  # the climber cannot move further than this between two sightings
    lost: float = 8.0  # give up only after this long without seeing the climber
    gap: float = 0.35  # a missed detection shorter than this does not reset a timer
    pre_roll: float = 5.0
    post_roll: float = 3.0


@dataclass
class Climb:
    start: float
    end: float = None
    result: str = None  # "send", "attempt" or "lost"


@dataclass
class _Timer:
    """How long a condition has held, tolerating short detection gaps."""
    gap: float
    since: float = None
    last: float = None

    def update(self, t, ok):
        if ok:
            if self.since is None or t - self.last > self.gap + 1e-6:
                self.since = t
            self.last = t
        elif self.since is not None and t - self.last > self.gap:
            self.since = None
        return self.since is not None and ok and t - self.since

    def reset(self):
        self.since = self.last = None


@dataclass
class Detector:
    route: Route
    cfg: Config = field(default_factory=Config)

    def __post_init__(self):
        self.climb = None
        self.at_start = []  # [(t, hip)] people recently seen holding the start
        self.hip = None
        self.seen = None
        self.off = _Timer(self.cfg.gap)
        self.on = _Timer(self.cfg.gap)
        self.top = _Timer(self.cfg.gap)

    def _dist(self, a, b):
        return hypot((a[0] - b[0]) * self.route.aspect, a[1] - b[1])

    def _hands_on(self, person, holds):
        return all(
            min(self._dist(person[i], h) for i in hand for h in holds) < self.cfg.reach for hand in HANDS
        )

    def _on_mat(self, person):
        return max(person[i][1] for i in FEET) > self.route.mat_y - self.cfg.margin

    @staticmethod
    def _hip(person):
        return tuple(sum(person[i][k] for i in HIPS) / 2 for k in (0, 1))

    def _nearest(self, people, hip):
        best = min(people, key=lambda p: self._dist(self._hip(p), hip), default=None)
        if best is not None and self._dist(self._hip(best), hip) < self.cfg.max_jump:
            return best
        return None

    def step(self, t, people):
        """Feed one frame. Returns "start", "end" or None."""
        people = [p for p in people if isfinite(p[0][0])]
        return self._waiting(t, people) if self.climb is None else self._climbing(t, people)

    def _waiting(self, t, people):
        c = self.cfg
        for p in people:
            if self._hands_on(p, self.route.start):
                self.at_start.append((t, self._hip(p)))
        self.at_start = [s for s in self.at_start if t - s[0] <= c.start_hold_memory]
        climber = self._nearest(people, self.at_start[-1][1]) if self.at_start else None
        if climber is None:
            self.off.update(t, False)
            return None
        held = self.off.update(t, not self._on_mat(climber))
        if held is not False and held >= c.off_mat - 1e-6:
            self.climb = Climb(start=self.off.since)
            self.hip, self.seen = self._hip(climber), t
            self.on.reset()
            self.top.reset()
            return "start"
        return None

    def _climbing(self, t, people):
        c = self.cfg
        p = self._nearest(people, self.hip)
        if p is None:
            return self._end(self.seen, "lost") if t - self.seen > c.lost else None
        self.hip, self.seen = self._hip(p), t
        topped = self.top.update(t, self._hands_on(p, self.route.finish))
        if topped is not False and topped >= c.finish_hold - 1e-6:
            return self._end(self.top.since, "send")
        down = self.on.update(t, self._on_mat(p))
        if down is not False and down >= c.on_mat - 1e-6:
            return self._end(self.on.since, "attempt")
        return None

    def _end(self, t, result):
        self.climb.end, self.climb.result = t, result
        return "end"

    def stop(self):
        """The recording stops: a climb in progress ends when the climber was last seen."""
        if self.climb and self.climb.end is None:
            self._end(self.seen, "lost")

    def next_climb(self):
        """Return the finished climb and wait for the next one."""
        done = self.climb
        self.__post_init__()
        return done

    def clip(self, climb):
        """Part of the recording to keep, in seconds."""
        return max(0.0, climb.start - self.cfg.pre_roll), climb.end + self.cfg.post_roll


def run(route, times, frames, cfg=None):
    """All climbs in a recording."""
    d = Detector(route, cfg or Config())
    climbs = []
    for t, people in zip(times, frames):
        if d.step(float(t), people) == "end":
            climbs.append(d.next_climb())
    d.stop()
    if d.climb:
        climbs.append(d.climb)
    return climbs
