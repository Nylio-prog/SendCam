"""Decide when a climb starts and ends, one pose frame at a time, without knowing the route.

The ground is learned from the climber: before each climb they stand still on straight legs in
front of the wall. The climb starts when the feet leave that level and ends when they are back.
Somebody who walks to the wall can look the same at first, so the start is looked for again once
more is known: it is the moment that looks most like a first step onto the wall (STEP).
Both hands at the highest point, high above the ground for the size of the climber, are a send.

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
    memory: float = 10.0  # the ground is forgotten after this long
    larger: float = 2.0  # somebody this much larger than the one followed, for
    closer: float = 1.5  # this long, is the climber: the others are far behind
    # start
    rise: float = 0.28  # feet this many torsos above the ground are off it
    off: float = 0.4  # off the ground for this long = started
    unseen: float = 1.5  # the climber may be hidden this long while starting
    back: float = 3.0  # the start is at most this long before the feet were seen off the ground
    before: float = 8.0  # the first step onto the wall is at most this long before that,
    after: float = 8.0  # or this long after it
    wait: float = 2.0  # look for it from this long after the start
    sure: float = 10.0  # until this long after the start
    # not a climb: walking to the wall also raises the feet in the picture, but hardly the hips
    settle: float = 1.0
    together: float = 0.3  # hips rise less than this share of the feet,
    lift: float = 0.2  # and less than this many torsos,
    never: float = 0.4  # nobody walks who gets more than this many torsos,
    shrink: float = 0.64  # and this much more for a torso that gets smaller,
    bent: float = 0.25  # and the legs are not this many torsos shorter = walked
    tuck: float = 1.0  # legs shorter than this, in torsos, or
    up: float = 0.5  # hips this many torsos higher: really climbing
    tucked: int = 3  # after this many such pictures
    reached: int = 5  # both hands were up at the shoulders in fewer pictures: walked around
    short: float = 1.0  # shorter than this, or
    raised: float = 0.5  # feet never this many torsos above the ground: only tried a hold
    # end
    land: float = 0.2  # feet less than this many torsos above the ground are back on it
    on: float = 0.5  # for this long
    fallen: float = 0.5  # out of sight for this long: look for the climber on the ground
    lost: float = 4.0  # give up only after this long without seeing the climber,
    hidden: float = 8.0  # or this long when somebody else is there, who may stand in front,
    left: float = 2.0  # or this long when nobody is there and the climber was last seen
    side: float = 0.1  # this close to the side of the picture
    sunk: float = 0.3  # hips this many torsos lower than when standing: sits or lies on the mat
    # send: both hands stay at the highest point
    hold: float = 0.7  # for this long,
    tall: float = 5.0  # this many torsos above the hips of the climber standing on the ground,
    top: float = 0.22  # or near the top of the picture, because the whole route is framed
    beyond: float = 0.5  # and no hand went this many torsos higher: there was a hold above
    leave: float = 0.35  # the higher hand is this many torsos below where it was at the top: let go
    # tracking
    gap: float = 0.35  # a contradiction shorter than this does not reset a timer
    other: float = 0.5  # people this much smaller than the climber are somebody else, far behind
    beside: float = 0.06  # unless they are this close to where the climber was
    slow: float = 4.0  # seconds for somebody to get that much smaller
    jump: float = 0.25  # the climber cannot move further than this between two sightings
    away: float = 1.0  # out of sight this long while waiting: could be anyone, start over
    near: float = 0.08  # unless they are back this close to where they were, at the same size
    edge: float = 0.02  # people cut by the side of the picture are ignored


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
    x: float  # the hips, in the same unit as the heights
    size: float  # torso and the longer leg

    @property
    def leg(self):
        return (self.foot - self.hip[1]) / max(self.torso, 1e-3)


def _middle(values):
    return sorted(values)[len(values) // 2]


# How much each sign says that the climber steps from the ground onto the wall (see _signs). Learned from labelled climbs.
STEP = (1.14, 1.00, 8.88, 3.90, -0.81, -4.82, -3.27, -1.80, -2.89, -2.94, -2.44, 0.01, -8.88, 0.50, -4.14)


_PARTS = (lambda b: b.foot, lambda b: b.torso, lambda b: b.hip[1], lambda b: b.hand - b.shoulder)


def _signs(past, i, end):
    """What is seen when the lower foot goes up after moment i, in torsos. None when it does not go up."""
    t, now = past[i]
    first = i
    while first > 0 and t - past[first - 1][0] <= 0.7:
        first -= 1
    walk = [b for _, b in past[first:i + 1]]
    before = [b for u, b in past[first:i + 1] if t - u <= 0.5]
    later = [(u - t, b) for u, b in past[i + 1:] if u - t > 0.15 and u < end]
    after = [b for d, b in later if d <= 0.7]
    if len(before) < 2 or len(after) < 2:
        return None
    foot, torso, hip, hand = (_middle([f(b) for b in before]) for f in _PARTS)
    foot2, torso2, hip2, hand2 = (_middle([f(b) for b in after]) for f in _PARTS)
    if foot - foot2 < 0.25 * torso or past[i + 1][1].foot > foot - 0.1 * torso:
        return None
    soon = [b for d, b in later if d < 3]
    down = [b.foot > foot - 0.2 * torso for d, b in later if d + t < end - 0.1]
    down3 = [b.foot > foot - 0.2 * torso for d, b in later if d + t < end - 0.1 and d < 3]
    same = [b for _, b in past[:i + 1] if 0.8 * torso < b.torso < 1.25 * torso] or [now]
    leg = (foot - hip) / torso
    return (
        min((foot - foot2) / torso, 1.2),
        min(max((hip - hip2) / torso, -0.5), 1),
        1 - torso2 / torso,
        leg,
        (foot2 - hip2) / torso2,
        min(torso / _middle([b.torso for b in soon]), 2.5),
        min((max(b.foot for b in walk) - min(b.foot for b in walk)) / torso, 1),
        min((max(b.x for b in walk) - min(b.x for b in walk)) / torso, 1.5),
        sum(down3) / max(len(down3), 1),
        sum(down) / max(len(down), 1),
        min(max(hand / torso, -1.5), 1.5),
        min(max(hand2 / torso, -1.5), 1.5),
        max(0.0, 1.3 - leg),
        min((max(b.foot for b in same) - foot) / torso, 1.5),
        min((sorted(b.hip[1] for b in same)[len(same) * 9 // 10] - hip) / torso, 1.5),
    )


@dataclass
class Detector:
    cfg: Config = field(default_factory=Config)

    def __post_init__(self):
        self.hip, self.seen, self.size = None, -99.0, 0.0
        self.past = []  # (time, body) during the climb and the seconds before it
        self._wait(None)

    def _wait(self, ground):
        c = self.cfg
        self.climb = None
        self.ground = ground  # (feet y, torso, hips y, time)
        self.still = []  # (time, feet y, torso, hips y) while on straight legs
        self.low = None  # last time seen on the ground
        self.off = _Timer(c.gap, c.unseen)
        self.front = _Timer(c.gap)  # somebody much larger is there

    def _body(self, p):
        def mid(pair, k):
            return (p[pair[0]][k] + p[pair[1]][k]) / 2
        hip = (mid(HIPS, 0), mid(HIPS, 1))
        torso = hypot((hip[0] - mid(SHOULDERS, 0)) * self.cfg.aspect, hip[1] - mid(SHOULDERS, 1))
        size = torso + max(hypot((p[i][0] - hip[0]) * self.cfg.aspect, p[i][1] - hip[1]) for i in FEET)
        return _Body(hip, torso, max(p[i][1] for i in FEET), max(p[i][1] for i in WRISTS), min(p[i][1] for i in WRISTS), mid(SHOULDERS, 1), hip[0] * self.cfg.aspect, size)

    def _far(self, b):
        return hypot((b.hip[0] - self.hip[0]) * self.cfg.aspect, b.hip[1] - self.hip[1])

    def _nearest(self, bodies):
        best = min(bodies, key=self._far, default=None)
        return best if best is not None and self._far(best) < self.cfg.jump else None

    def _follow(self, t, b):
        passed = (t - self.seen) / self.cfg.slow
        self.size = max(b.size, self.size * (1 - passed)) if passed < 1 else b.size
        self.hip, self.seen = b.hip, t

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
            first = max(bodies, key=lambda b: b.size, default=None)
            if b is not None and self.front.update(t, first.size > c.larger * b.size) >= c.closer:
                b = first
                self._wait(None)
        if b is None:
            return None
        self._follow(t, b)
        self.past = [p for p in self.past if t - p[0] <= c.before] + [(t, b)]
        if self.ground and t - self.ground[3] > c.memory:
            self.ground = None
        if self.ground:
            foot, torso = self.ground[:2]
            lifted = b.foot < foot - c.rise * torso
            if self.off.update(t, lifted) >= c.off - 1e-6:
                start = self.off.since if self.low is None else max(self.low, self.off.since - c.back)
                self.climb = Climb(start, ground_y=foot)
                self.look = t + c.wait
                self.since, self.came = start, self.ground  # as it was known then
                self.still, self.climbed, self.reached = [], 0, 0
                self.on, self.best = _Timer(c.gap), _Timer(c.gap)
                return "start"
            if not lifted:
                self.low = t
        s = self._standing(t, b, c.steady)
        if s and self.off.since is None:
            self.ground = (*s[:3], t)
        return None

    def _walked(self, s):
        """Does the climber who stands still do so on the ground, and not on holds? Further away the feet are higher in the picture too."""
        c, (foot, torso, hip) = self.cfg, self.ground[:3]
        rise = hip - s[2]
        return rise < c.together * max(foot - s[0], 0.0) and rise / torso < c.lift + c.shrink * (1 - s[1] / torso) and (s[0] - s[2]) / s[1] > (foot - hip) / torso - c.bent

    def _grounded(self, b):
        c, (foot, torso) = self.cfg, self.ground[:2]
        return b.foot > foot - c.land * torso

    def _climbing(self, t, bodies):
        c = self.cfg
        foot, torso, hip = self.ground[:3]
        bodies = [b for b in bodies if b.size > c.other * self.size or self._far(b) < c.beside]
        b = self._nearest(bodies)
        if b is None and t - self.seen > c.fallen:
            # a fast fall can hide the climber: whoever of that size stands on the ground now is the climber
            b = max((b for b in bodies if self._grounded(b) and b.size < c.larger * self.size), key=lambda b: b.torso, default=None)
        if b is None:
            away = c.hidden if bodies else c.lost if c.side < self.hip[0] < 1 - c.side else c.left
            return self._end(self.seen, "lost") if t - self.seen > away else None
        self._follow(t, b)
        self.past.append((t, b))
        if b.leg < c.tuck or (hip - b.hip[1]) / torso > c.up + c.shrink * max(1 - b.torso / torso, 0):
            self.climbed += 1
        if b.hand < b.shoulder + 0.5 * b.torso:
            self.reached += 1
        s = self._standing(t, b, c.settle)
        if s and self._walked(s):
            if self.climbed < c.tucked:
                self._wait((*s[:3], t))
                return "cancel"
            self.ground = (*s[:3], t)
        if t >= self.look and t - self.climb.start < c.sure:
            self.look = t + 1
            at = self._first_step(t)
            if at is not None:  # the ground at the wall, which is higher in the picture than where the climber came from
                self.ground = (*self._stood(at), t)
        # both hands clearly higher than before, for a moment
        if self.best.update(t, b.hand < self.climb.top_y - 0.03) >= 0.3 - 1e-6:
            self.climb.top_at, self.climb.top_y = self.best.since, b.hand
            self.best = _Timer(c.gap)
        if self.on.update(t, self._grounded(b)) >= c.on - 1e-6:
            return self._end(self.on.since, "attempt")
        return None

    def _end(self, t, result):
        if not self._climbed(t, result):
            self._wait(None if result == "lost" else (*self.ground[:3], t))
            return "cancel"
        k = self.climb
        if self._topped():
            k.result, k.let_go = "send", self._let_go(result != "lost")
        return "end"

    def _climbed(self, t, result):
        """Was it a climb? Also finds out when it really started and ended."""
        c, k = self.cfg, self.climb
        if self.reached < c.reached or (result == "lost" and self.climbed < c.tucked):
            return False
        k.end, k.result = self._landed(t), result
        step = self._first_step(k.end)
        if step is not None:
            k.start = step
        highest = min((b.foot for u, b in self.past if k.start <= u <= k.end), default=1.0)
        return k.end - k.start >= c.short and self.ground[0] - highest >= c.raised * self.ground[1]

    def _landed(self, end):
        """The first moment on the mat, looking back from the end: a climber who rolls over has the feet in the air again."""
        c, (_, torso, hip) = self.cfg, self.ground[:3]
        first = end
        for t, b in reversed(self.past):
            if t > end or t < self.climb.start:
                continue
            if self._grounded(b) or b.hip[1] > hip + c.sunk * torso:
                first = t
            elif first - t > c.gap:
                break
        if first <= self.climb.start + c.settle:
            first = end
        before = max((t for t, _ in self.past if t < first), default=first)
        return first if first - before <= c.away else before + c.fallen  # out of the picture when landing

    def _stood(self, at):
        """(feet y, torso, hips y) in the moments before."""
        bodies = [b for t, b in self.past if 0 <= at - t <= 0.5]
        return _middle([b.foot for b in bodies]), _middle([b.torso for b in bodies]), _middle([b.hip[1] for b in bodies])

    def _first_step(self, end):
        """Looks back for the first step onto the wall. None if there is no moment like that."""
        c, start, (_, torso, hip, _) = self.cfg, self.since, self.came
        best = at = None
        for i, (t, _) in enumerate(self.past[:-1]):
            if start - c.before <= t <= min(start + c.after, end - 0.3):
                signs = _signs(self.past, i, end)
                score = signs and sum(w * v for w, v in zip(STEP, signs))
                if signs and (at is None or score > best):
                    foot2, torso2, hip2 = self._stood(t)
                    back = _Timer(c.gap)  # came down again: that was another try
                    if hip - hip2 < torso * (c.never + c.shrink * (1 - torso2 / torso)) and not any(
                            back.update(u, b.foot > foot2 - c.land * torso2) >= c.on for u, b in self.past[i + 1:] if t + 0.15 < u < end - 0.1):
                        best, at = score, t
        return at

    def _topped(self):
        """Did both hands stay at the top of the route? It is high up, and nothing was reached for above it."""
        c, k = self.cfg, self.climb
        on = [(t, b) for t, b in self.past if k.start <= t <= k.end]
        best = None
        for i, (t, _) in enumerate(on):
            held = [(u, b.hand) for u, b in on[i:i + 60] if u <= t + c.hold + 1e-6]
            if len(held) < 3 or held[-1][0] - t < c.hold - 0.2 or k.end - t < c.hold:
                continue
            best = min(best or 1.0, max(y for _, y in held))
        if best is None:
            return False
        torso = _middle([b.torso for _, b in on])
        high = sorted(b.high for _, b in on)[len(on) // 50]
        return (best < c.top or self.ground[2] - best > c.tall * torso) and best - high < c.beyond * torso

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
        self.past = []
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
