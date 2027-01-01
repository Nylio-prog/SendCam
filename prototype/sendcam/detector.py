"""Decide when a climb starts and ends, one pose frame at a time, without knowing the route.

The ground is learned from the climber: before each climb they stand still on straight legs in
front of the wall. The climb starts when the feet leave that level and ends when they are back.
Somebody who walks to the wall can look the same at first, so the start is looked for again once
more is known: it is the moment that looks most like a first step onto the wall (STEP).
A send is what a judge looks for: a stable position at the top. Two hands or feet stay at the highest
place, where boulders end, and the climber does not leave it while reaching for something higher.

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
    larger: float = 2.0  # somebody this much larger than the one followed, for
    closer: float = 1.5  # this long, is the climber: the others are far behind
    # start
    rise: float = 0.28  # feet this many torsos above the ground are off it
    off: float = 0.4  # off the ground for this long = started
    unseen: float = 1.5  # the climber may be hidden this long while starting
    before: float = 8.0  # the first step onto the wall is at most this long before that,
    after: float = 8.0  # or this long after it
    wait: float = 2.0  # look for it from this long after the start
    sure: float = 10.0  # until this long after the start
    # not a climb: walking to the wall also raises the feet in the picture, but hardly the hips
    settle: float = 1.0
    together: float = 0.3  # hips rise less than this share of the feet = walked
    tuck: float = 1.0  # legs shorter than this, in torsos, or
    up: float = 0.5  # hips this many torsos higher: really climbing
    tucked: int = 3  # after this many such pictures
    reached: int = 5  # both hands were up at the shoulders in fewer pictures: walked around
    short: float = 1.0  # shorter than this: only tried a hold
    # end
    land: float = 0.2  # feet less than this many torsos above the ground are back on it
    on: float = 0.5  # for this long
    fallen: float = 0.5  # out of sight for this long: look for the climber on the ground
    lost: float = 4.0  # give up only after this long without seeing the climber
    sunk: float = 0.3  # hips this many torsos lower than when standing: sits or lies on the mat
    # send: two hands or feet (somebody can also finish hanging from the feet) stay at the highest place
    hold: float = 0.4  # for this long (some top out and drop at once, but a hand that only slaps the hold is gone sooner),
    tall: float = 5.0  # this many torsos above the hips of the climber standing on the ground,
    top: float = 0.22  # or near the top of the picture, for low walls,
    reach: float = 0.5  # and none goes this many torsos higher in the last second there: that is a fall on the way up
    leave: float = 0.35  # all are this many torsos below the top: let go
    # tracking
    gap: float = 0.35  # a contradiction shorter than this does not reset a timer
    other: float = 0.5  # people this much smaller than the climber are somebody else, far behind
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
    top_at: float = None  # when two hands or feet came to the highest place where they stayed
    top_y: float = 1.0  # that place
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
    high: float  # the highest hand or foot
    held: float  # the second highest: two are at least this high
    shoulder: float
    x: float  # the hips, in the same unit as the heights
    size: float  # torso and the longer leg

    @property
    def leg(self):
        return (self.foot - self.hip[1]) / max(self.torso, 1e-3)


def _middle(values):
    return sorted(values)[len(values) // 2]


# What the moment before the first step onto the wall looks like, and how much each sign counts. Learned by learn_start.py.
# Few and plain on purpose: with more of them, it was wrong more often for climbers and days it had not learned from.
SIGNS = ("length of the legs", "how much they are bent", "movement of the feet", "height of the hands", "height of the hips")
STEP = (3.0, -8.3, -4.6, 3.8, -3.9)


def _signs(past, i, end):
    """The signs at moment i, in torsos. None when the lower foot does not go up then."""
    t, _ = past[i]
    before = [b for u, b in past[:i + 1] if t - u <= 0.5]
    after = [b for u, b in past[i + 1:] if 0.15 < u - t <= 0.7 and u < end]
    if len(before) < 2 or len(after) < 2:
        return None
    foot, torso, hip = (_middle([f(b) for b in before]) for f in (lambda b: b.foot, lambda b: b.torso, lambda b: b.hip[1]))
    if foot - _middle([b.foot for b in after]) < 0.4 * torso or past[i + 1][1].foot > foot - 0.1 * torso:
        return None
    feet = [b.foot for u, b in past[:i + 1] if t - u <= 0.7]
    hips = sorted(b.hip[1] for u, b in past[:i + 1] if 0.8 * torso < b.torso < 1.25 * torso or u == t)
    leg = (foot - hip) / torso
    return (
        leg,
        max(0.0, 1.3 - leg),
        min((max(feet) - min(feet)) / torso, 1.0),
        min(max((_middle([b.shoulder - b.hand for b in before])) / torso, -1.5), 1.5),
        min((hips[len(hips) * 9 // 10] - hip) / torso, 1.5),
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
        limbs = sorted([p[i][1] for i in WRISTS] + [min(p[i][1] for i in FEET[side::2]) for side in (0, 1)])
        return _Body(hip, torso, max(p[i][1] for i in FEET), max(p[i][1] for i in WRISTS), *limbs[:2], mid(SHOULDERS, 1), hip[0] * self.cfg.aspect, size)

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
        if self.ground:
            foot, torso = self.ground[:2]
            lifted = b.foot < foot - c.rise * torso
            if self.off.update(t, lifted) >= c.off - 1e-6:
                start = self.off.since if self.low is None else self.low
                self.climb = Climb(start, ground_y=foot)
                self.look = t + c.wait
                self.since, self.came = start, self.ground  # as it was known then
                self.still, self.climbed, self.reached = [], 0, 0
                self.on = _Timer(c.gap)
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
        return hip - s[2] < c.together * max(foot - s[0], 0.0)

    def _grounded(self, b):
        c, (foot, torso) = self.cfg, self.ground[:2]
        return b.foot > foot - c.land * torso

    def _climbing(self, t, bodies):
        c = self.cfg
        foot, torso, hip = self.ground[:3]
        bodies = [b for b in bodies if b.size > c.other * self.size]
        b = self._nearest(bodies)
        if b is None and t - self.seen > c.fallen:
            # a fast fall can hide the climber: whoever of that size stands on the ground now is the climber
            b = max((b for b in bodies if self._grounded(b) and b.size < c.larger * self.size), key=lambda b: b.torso, default=None)
        if b is None:
            return self._end(self.seen, "lost") if t - self.seen > c.lost else None
        self._follow(t, b)
        self.past.append((t, b))
        if b.leg < c.tuck or b.hip[1] < hip - c.up * torso:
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
        if self.on.update(t, self._grounded(b)) >= c.on - 1e-6:
            return self._end(self.on.since, "attempt")
        return None

    def _end(self, t, result):
        if not self._climbed(t, result):
            self._wait(None if result == "lost" else (*self.ground[:3], t))
            return "cancel"
        k = self.climb
        self._find_top()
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
        return k.end - k.start >= c.short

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
        c, start = self.cfg, self.since
        best = at = None
        for i, (t, _) in enumerate(self.past[:-1]):
            if start - c.before <= t <= min(start + c.after, end - 0.3):
                signs = _signs(self.past, i, end)
                score = signs and sum(w * v for w, v in zip(STEP, signs))
                if signs and (at is None or score > best):
                    if self.came[2] - self._stood(t)[2] < c.up * self.came[1]:  # higher than that, it stands on holds
                        best, at = score, t
        return at

    def _find_top(self):
        """Looks back for the highest place where two hands or feet stayed, and when they came there."""
        c, k = self.cfg, self.climb
        on = [(t, b) for t, b in self.past if k.start <= t <= k.end]
        for i, (t, _) in enumerate(on):
            last = next((j for j in range(i + 2, len(on)) if on[j][0] - t >= c.hold - 0.05), None)
            if last is None or on[last][0] - t > c.hold + c.gap:
                continue
            y = max(b.held for _, b in on[i:last + 1])
            if k.top_at is None or y < k.top_y:
                k.top_at, k.top_y = t, y
        for t, b in reversed(on):
            if k.top_at is not None and k.top_at - c.gap <= t < k.top_at and b.held <= k.top_y + c.leave * b.torso:
                k.top_at = t

    def _topped(self):
        """Was the climber stable at the top of the route?"""
        c, k = self.cfg, self.climb
        on = [(t, b) for t, b in self.past if k.start <= t <= k.end]
        torso = _middle([b.torso for _, b in on])
        if k.top_at is None or (k.top_y >= c.top and self.ground[2] - k.top_y <= c.tall * torso):
            return False
        last = max(t for t, b in on if b.held <= k.top_y + c.leave * torso)
        return k.top_y - min(b.high for t, b in on if last - c.settle <= t <= last) < c.reach * torso

    def _let_go(self, landed):
        """The last moment with a hand or foot still at the top, or None if the climber was not seen leaving it."""
        k, last = self.climb, None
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
