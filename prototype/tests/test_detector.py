from sendcam.detector import FEET, Detector, run


def person(hips, feet, hands, x=0.4, size=1.0):
    """Torso of 0.1. feet: distance below the hips."""
    p = [(x, hips, 1.0)] * 33
    for i in (11, 12): p[i] = (x, hips - 0.1 * size, 1.0)
    for i in range(15, 21): p[i] = (x, hands, 1.0)
    for i in FEET: p[i] = (x, hips + feet * size, 1.0)
    return p


STANDING, PULLED_ON, MIDDLE = person(0.67, 0.16, 0.62), person(0.68, 0.05, 0.6), person(0.5, 0.1, 0.38)
TOP, FALLEN = person(0.32, 0.12, 0.18), person(0.68, 0.16, 0.75, size=1.4)
ROLLING = person(0.76, -0.12, 0.7)  # on the back, feet in the air
UP = (3, STANDING), (2, PULLED_ON), (3, MIDDLE)


def play(*parts):
    """parts: (seconds, person or None) at 10 frames per second."""
    frames = [[p] if p else [] for s, p in parts for _ in range(round(s * 10))]
    return run([i / 10 for i in range(len(frames))], frames)


def test_send_ends_on_the_ground_and_knows_the_top():
    (c,) = play(*UP, (2, TOP), (3, MIDDLE), (3, STANDING))
    assert c.result == "send" and abs(c.start - 3) < 0.11 and abs(c.top_at - 8) < 0.01 and abs(c.end - 13) < 0.01


def test_send_knows_when_the_climber_lets_go():
    down = play(*UP, (4, TOP), (3, MIDDLE), (3, STANDING))[0]
    drop = play(*UP, (4, TOP), (2, FALLEN))[0]
    unseen = play(*UP, (4, TOP), (0.6, None), (2, FALLEN))[0]
    assert all(abs(c.let_go - 11.9) < 0.01 for c in (down, drop, unseen))
    assert play(*UP, (4, TOP))[0].let_go is None  # the recording stops at the top
    assert play(*UP, (2, FALLEN))[0].let_go is None


def test_fall_ends_at_the_first_contact():
    (c,) = play(*UP, (0.4, FALLEN), (2, ROLLING), (3, STANDING))
    assert c.result == "attempt" and abs(c.end - 8) < 0.01
    (c,) = play(*UP, (0.4, FALLEN), (0.1, person(0.6, 0.1, 0.5)), (1, ROLLING), (0.8, None), (3, STANDING))  # one wrong pose, then hidden
    assert abs(c.end - 8) < 0.01


def test_fall_then_out_of_the_picture_ends_at_the_landing():
    (c,) = play(*UP, (0.4, FALLEN), (12, None))
    assert c.result == "lost" and abs(c.end - 8) < 0.01


def test_a_foot_near_the_mat_is_not_the_end():
    (c,) = play((3, STANDING), (2, PULLED_ON), (0.3, STANDING), (3, MIDDLE), (2, FALLEN))
    assert abs(c.start - 3) < 0.11 and abs(c.end - 8.3) < 0.01


def test_several_tries():
    climbs = play(*UP, (2, FALLEN), *UP, (2, FALLEN), *UP, (2, TOP), (2, FALLEN))
    assert [c.result for c in climbs] == ["attempt", "attempt", "send"]


def test_touching_the_top_is_no_send():
    assert play(*UP, (0.3, TOP), (2, FALLEN))[0].result == "attempt"


def test_a_quick_top_is_a_send():
    """Tops out and drops at once. Also when the phone is slow."""
    (c,) = play(*UP, (0.5, TOP), (2, FALLEN))
    assert c.result == "send" and abs(c.top_at - 8) < 0.01 and abs(c.end - 9) < 0.01  # the fall is not seen
    frames = [[p] for s, p in (*UP, (0.6, TOP), (2, FALLEN)) for _ in range(round(s * 5))]
    assert run([i / 5 for i in range(len(frames))], frames)[0].result == "send"


def test_falling_while_reaching_for_the_last_hold_is_no_send():
    """Stable high up, but one hand was on the way to something higher."""
    reaching = person(0.3, 0.12, 0.18)
    for i in (15, 17, 19): reaching[i] = (0.4, 0.1, 1.0)
    assert play(*UP, (2, TOP), (0.3, reaching), (2, FALLEN))[0].result == "attempt"
    assert play(*UP, (1, TOP), (0.3, reaching), (2, TOP), (2, FALLEN))[0].result == "send"  # waved, or the top was one move further


def test_finish_hanging_from_the_feet():
    """Head and hands down, both feet on the last hold."""
    bat = person(0.3, -0.12, 0.5)
    for i in (11, 12): bat[i] = (0.4, 0.4, 1.0)
    (c,) = play(*UP, (2, bat), (2, FALLEN))
    assert c.result == "send" and abs(c.top_at - 8) < 0.01 and abs(c.let_go - 9.9) < 0.01


def test_standing_does_not_start():
    assert play((20, STANDING)) == []


def test_walking_to_the_wall_does_not_start():
    walk = [(0.1, person(0.67, 0.16, 0.7, size=1.5 - i / 40)) for i in range(21)]
    assert play((2, walk[0][1]), *walk, (5, STANDING)) == []


def test_hidden_climber_keeps_filming():
    rest = (1, MIDDLE), (2, TOP), (2, FALLEN)
    assert [c.result for c in play(*UP, (3, None), *rest)] == ["send"]
    in_front = person(0.8, 0.3, 0.7, x=0.9, size=3)
    assert [c.result for c in play(*UP, (3, in_front), *rest)] == ["send"]


def test_nobody_there_is_not_filmed():
    """Somebody far behind, where the climber was last seen, is not the climber."""
    behind = person(0.66, 0.16, 0.65, x=0.5, size=0.35)
    gone = [(0.5, None), (6, behind)] * 3
    frames = [[p] if p else [] for s, p in (*UP, *gone) for _ in range(round(s * 10))]
    d, end = Detector(), None
    for i, people in enumerate(frames):
        if d.step(i / 10, people) == "end": end = i / 10; break
    assert end is not None and end < 8 + 4.2


def test_send_of_a_small_climber_far_from_the_phone():
    """The top is not near the top of the picture, but it is high for somebody of that size."""
    s = 0.5
    def at(hips, feet, hands): return person(hips, feet, hands, size=s)
    (c,) = play((3, at(0.67, 0.16, 0.64)), (3, at(0.58, 0.1, 0.52)), (2, at(0.44, 0.12, 0.37)), (2, at(0.68, 0.16, 0.7)))
    assert c.result == "send" and abs(c.start - 3) < 0.15
    (c,) = play((3, at(0.67, 0.16, 0.64)), (3, at(0.58, 0.1, 0.52)), (2, at(0.52, 0.12, 0.45)), (2, at(0.68, 0.16, 0.7)))
    assert c.result == "attempt"


def test_someone_else_on_the_wall_does_not_start():
    assert play((10, MIDDLE), (5, TOP), (5, MIDDLE)) == []


def test_slow_walk_to_the_wall_is_dropped_and_the_climb_found():
    """The ground is learned too early, close to the phone. Whoever then stands still much further away had not arrived yet."""
    far = [person(0.655, 0.16, 0.7, size=2 - i / 16) for i in range(17)]  # the feet rise, the hips a little too
    for i, p in enumerate(far):
        far[i] = person(0.72 - i / 250, 0.16, 0.7, size=2 - i / 16)
    (c,) = play((1, far[0]), *((0.1, p) for p in far), (3, STANDING), *UP[1:], (2, FALLEN))
    assert c.result == "attempt" and abs(c.start - 5.7) < 0.2
