"""Decide when a climb starts and ends, one pose frame at a time, without knowing the route.

The ground is learned from the climber: before each climb they stand still on straight legs in
front of the wall. The climb starts when the feet leave that level and ends when they are back.

Pure logic with no video or model dependency. ClimbDetector.kt is the same code in Kotlin.
Coordinates are fractions of the frame (x right, y down). Distances are in frame heights,
so `aspect` (width / height) corrects the x axis. Sizes of the body are in torso lengths.
"""
from dataclasses import dataclass, field
from math import hypot, isfinite

# MediaPipe landmark indices
SHOULDERS, WRISTS, HIPS = (11, 12), (15, 16), (23, 24)
FEET = (27, 28, 29, 30, 31, 32)  # ankles, heels, toes


@dataclass
class Config:
    aspect: float = 9 / 16
    # standing on the ground
    straight: float = 1.3  # hips to feet, in torsos: more than this is a straight leg
    steady: float = 0.8  # stood still for this long = the feet show where the ground is
    band: float = 0.018  # feet move less than this when standing still
    smaller: float = 1.5  # stands still with a torso this much smaller than where the ground was learned: had not arrived yet
    memory: float = 10.0  # the ground is forgotten after this long
    # start
    rise: float = 0.28  # feet this many torsos above the ground are off it
    off: float = 0.4  # off the ground for this long = started
    unseen: float = 1.5  # the climber may be hidden this long while starting
    back: float = 3.0  # the start is at most this long before the feet were seen off the ground
    # not a climb: walking to the wall also raises the feet in the picture, but not the hips
    settle: float = 1.0
    together: float = 0.3  # hips rise less than this share of the feet = walked
    tuck: float = 1.0  # legs shorter than this, in torsos, or
    up: float = 0.5  # hips this many torsos higher: really climbing
    tucked: int = 3  # after this many such pictures
    reached: int = 5  # both hands were up at the shoulders in fewer pictures: walked around
    # end
    land: float = 0.2  # feet less than this many torsos above the ground are back on it
    on: float = 0.5  # for this long
    fallen: float = 0.5  # out of sight for this long: look for the climber on the ground
    lost: float = 8.0  # give up only after this long without seeing the climber
    sunk: float = 0.3  # hips this many torsos lower than when standing: sits or lies on the mat
    # send: both hands near the top of the picture, because the whole route is framed
    top: float = 0.25
    hold: float = 0.7
    leave: float = 0.35  # the higher hand is this many torsos below where it was at the top: let go
    # tracking
    gap: float = 0.35  # a contradiction shorter than this does not reset a timer
    jump: float = 0.25  # the climber cannot move further than this between two sightings
    away: float = 1.0  # out of sight this long while waiting: could be anyone, start over
    near: float = 0.08  # unless they are back this close to where they were, at the same size
    edge: float = 0.02  # people cut by the side of the picture are ignored
    # looking closely: the model finds a small climber far more often in a part of the picture
    around: float = 6.0  # torsos, the size of that part
    least: float = 0.4  # but not less than this share of the height
    follow: float = 1.0  # for this long after the climber was last found in the whole picture


@dataclass
class Climb:
    start: float
    end: float = None
    result: str = None  # "send", "attempt" or "lost"
    top_at: float = None  # when both hands reached their highest point
    top_y: float = 1.0  # that point
    ground_y: float = 1.0
    let_go: float = None  # when the climber left the top of a send, None if that was not seen


class _Timer:
    """How long a condition has held, tolerating short contradictions and gaps."""

    def __init__(self, gap, unseen=None):
        self.gap, self.unseen = gap, unseen or gap
        self.since = self.last = None

    def update(self, t, ok):
        """Seconds the condition has held, or -1 when it does not hold now."""
        if ok:
            if self.since is None or t - self.last > self.unseen + 1e-6:
                self.since = t
            self.last = t
            return t - self.since
        if self.since is not None and t - self.last > self.gap:
            self.since = None
        return -1


@dataclass
class _Body:
    hip: tuple
    torso: float
    foot: float  # the lower one
    hand: float  # the lower one
    high: float  # the higher hand
    shoulder: float

    @property
    def leg(self):
        return (self.foot - self.hip[1]) / max(self.torso, 1e-3)


def _middle(values):
    return sorted(values)[len(values) // 2]


@dataclass
class Detector:
    cfg: Config = field(default_factory=Config)

    def __post_init__(self):
        self.hip, self.torso, self.seen = None, 0.0, -99.0
        self.whole = -99.0  # last time someone was found in the whole picture
        self._wait(None)

    def _wait(self, ground):
        c = self.cfg
        self.climb = None
        self.ground = ground  # (feet y, torso, hips y, time)
        self.still = []  # (time, feet y, torso, hips y) while on straight legs
        self.low = None  # last time seen on the ground
        self.off = _Timer(c.gap, c.unseen)

    def focus(self, t, found, width, height):
        """Nobody was found in the whole picture: the square (x, y, side, side in pixels) in which to look again, or None.

        Only for a moment: in a part of the picture without a climber, the model sees people in the holds.
        """
        if found:
            self.whole = t
            return None
        if self.hip is None or t - self.whole > self.cfg.follow:
            return None
        side = int(min(max(self.cfg.around * self.torso, self.cfg.least) * height, width, height))
        x = int(min(max(self.hip[0] * width - side / 2, 0), width - side))
        y = int(min(max(self.hip[1] * height - side / 2, 0), height - side))
        return x, y, side, side

    def _body(self, p):
        def mid(pair, k):
            return (p[pair[0]][k] + p[pair[1]][k]) / 2
        hip = (mid(HIPS, 0), mid(HIPS, 1))
        torso = hypot((hip[0] - mid(SHOULDERS, 0)) * self.cfg.aspect, hip[1] - mid(SHOULDERS, 1))
        return _Body(hip, torso, max(p[i][1] for i in FEET), max(p[i][1] for i in WRISTS), min(p[i][1] for i in WRISTS), mid(SHOULDERS, 1))

    def _far(self, b):
        return hypot((b.hip[0] - self.hip[0]) * self.cfg.aspect, b.hip[1] - self.hip[1])

    def _nearest(self, bodies):
        best = min(bodies, key=self._far, default=None)
        return best if best is not None and self._far(best) < self.cfg.jump else None

    def _same(self, b):
        """Is this the climber who was hidden for a while in front of the wall?"""
        return self.ground is not None and self._far(b) < self.cfg.near and 0.75 < b.torso / self.ground[1] < 1.33

    def _standing(self, t, b, length):
        """(feet y, torso, hips y, since) when the climber has stood still on straight legs."""
        if b.leg > self.cfg.straight:
            self.still.append((t, b.foot, b.torso, b.hip[1]))
        self.still = [s for s in self.still if t - s[0] <= length]
        n = len(self.still)
        if n < 4 or self.still[-1][0] - self.still[0][0] < length * 0.6:
            return None
        feet = sorted(s[1] for s in self.still)
        odd = (n + 4) // 10  # wrong poses to ignore at both ends
        if feet[n - 1 - odd] - feet[odd] >= self.cfg.band:
            return None
        return feet[n // 2], _middle([s[2] for s in self.still]), _middle([s[3] for s in self.still]), self.still[0][0]

    def step(self, t, people):
        """Feed one frame. Returns "start", "end", "cancel" (it was not a climb) or None."""
        e = self.cfg.edge
        bodies = [b for b in (self._body(p) for p in people if isfinite(p[0][0])) if e < b.hip[0] < 1 - e]
        return self._waiting(t, bodies) if self.climb is None else self._climbing(t, bodies)

    def _waiting(self, t, bodies):
        c = self.cfg
        if t - self.seen > c.away:
            b = max(bodies, key=lambda b: b.torso, default=None)  # the climber is alone, or the closest
            if b is not None and not self._same(b):
                self._wait(None)
        else:
            b = self._nearest(bodies)
        if b is None:
            return None
        self.hip, self.torso, self.seen = b.hip, b.torso, t
        if self.ground and t - self.ground[3] > c.memory:
            self.ground = None
        if self.ground:
            foot, torso = self.ground[:2]
            lifted = b.foot < foot - c.rise * torso
            if self.off.update(t, lifted) >= c.off - 1e-6:
                start = self.off.since if self.low is None else max(self.low, self.off.since - c.back)
                self.climb = Climb(start, ground_y=foot)
                self.still, self.climbed, self.reached, self.sent = [], 0, 0, False
                self.past = []  # (time, body) since the start, to look back at the end
                self.on, self.high, self.best = _Timer(c.gap), _Timer(c.gap), _Timer(c.gap)
                return "start"
            if not lifted:
                self.low = t
        s = self._standing(t, b, c.steady)
        if s and self.off.since is None:
            self.ground = (*s[:3], t)
        return None

    def _grounded(self, b):
        c, (foot, torso) = self.cfg, self.ground[:2]
        return b.foot > foot - c.land * torso

    def _climbing(self, t, bodies):
        c = self.cfg
        foot, torso, hip = self.ground[:3]
        b = self._nearest(bodies)
        if b is None and t - self.seen > c.fallen:
            # a fast fall can hide the climber: whoever stands on the ground now is the climber
            b = max((b for b in bodies if self._grounded(b)), key=lambda b: b.torso, default=None)
        if b is None:
            return self._end(self.seen, "lost") if t - self.seen > c.lost else None
        self.hip, self.torso, self.seen = b.hip, b.torso, t
        self.past.append((t, b))
        if b.leg < c.tuck or b.hip[1] < hip - c.up * torso:
            self.climbed += 1
        if b.hand < b.shoulder + 0.5 * b.torso:
            self.reached += 1
        if self.climbed < c.tucked:
            s = self._standing(t, b, c.settle)
            if s and (hip - s[2] < c.together * max(foot - s[0], 0.0) or s[1] * c.smaller < torso):
                self._wait((*s[:3], t))
                return "cancel"
        if self.high.update(t, b.hand < c.top) >= c.hold - 1e-6:
            self.sent = True
        # both hands clearly higher than before, for a moment
        if self.best.update(t, b.hand < self.climb.top_y - 0.03) >= 0.3 - 1e-6:
            self.climb.top_at, self.climb.top_y = self.best.since, b.hand
            self.best = _Timer(c.gap)
        if self.on.update(t, self._grounded(b)) >= c.on - 1e-6:
            return self._end(self.on.since, "attempt")
        return None

    def _end(self, t, result):
        if self.reached < self.cfg.reached or (result == "lost" and self.climbed < self.cfg.tucked):
            self._wait(None if result == "lost" else (*self.ground[:3], t))
            return "cancel"
        self.climb.end, self.climb.result = self._landed(t), "send" if self.sent else result
        if self.sent:
            self.climb.let_go = self._let_go(result != "lost")
        return "end"

    def _landed(self, end):
        """The first moment on the mat, looking back from the end: a climber who rolls over has the feet in the air again."""
        c, (_, torso, hip) = self.cfg, self.ground[:3]
        first = end
        for t, b in reversed(self.past):
            if t > end:
                continue
            if self._grounded(b) or b.hip[1] > hip + c.sunk * torso:
                first = t
            elif first - t > c.gap:
                break
        return first if first > self.climb.start + c.settle else end

    def _let_go(self, landed):
        """The last moment with a hand still at the top, or None if the climber was not seen leaving it."""
        k, last = self.climb, None
        if k.top_at is None:
            return None
        for t, b in self.past:
            if k.top_at <= t <= k.end:
                if b.high < k.top_y + self.cfg.leave * b.torso:
                    last = t
                elif last is not None and t - last > self.cfg.gap:
                    return last
        return last if landed else None  # a fast drop is often not seen, only the landing

    def stop(self):
        """The recording stops: a climb in progress ends when the climber was last seen."""
        if self.climb and self.climb.end is None:
            self._end(self.seen, "lost")

    def next_climb(self):
        """Return the finished climb and wait for the next one."""
        done = self.climb
        self._wait((*self.ground[:3], self.seen))  # the next try is likely at the same place
        return done


def run(times, frames, cfg=None):
    """All climbs in a recording."""
    d = Detector(cfg or Config())
    climbs = []
    for t, people in zip(times, frames):
        if d.step(float(t), people) == "end":
            climbs.append(d.next_climb())
    d.stop()
    if d.climb:
        climbs.append(d.climb)
    return climbs
