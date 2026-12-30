from sendcam.detector import FEET, run


def person(hips, feet, hands, x=0.4, size=1.0):
    """Torso of 0.1. feet: distance below the hips."""
    p = [(x, hips, 1.0)] * 33
    for i in (11, 12): p[i] = (x, hips - 0.1 * size, 1.0)
    for i in range(15, 21): p[i] = (x, hands, 1.0)
    for i in FEET: p[i] = (x, hips + feet * size, 1.0)
    return p


STANDING, PULLED_ON, MIDDLE = person(0.67, 0.16, 0.62), person(0.68, 0.05, 0.6), person(0.5, 0.1, 0.38)
TOP, FALLEN = person(0.32, 0.12, 0.18), person(0.68, 0.16, 0.75, size=1.4)
UP = (3, STANDING), (2, PULLED_ON), (3, MIDDLE)


def play(*parts):
    """parts: (seconds, person or None) at 10 frames per second."""
    frames = [[p] if p else [] for s, p in parts for _ in range(round(s * 10))]
    return run([i / 10 for i in range(len(frames))], frames)


def test_send_ends_on_the_ground_and_knows_the_top():
    (c,) = play(*UP, (2, TOP), (3, MIDDLE), (3, STANDING))
    assert c.result == "send" and abs(c.start - 3) < 0.11 and abs(c.top_at - 8) < 0.01 and abs(c.end - 13) < 0.01


def test_several_tries():
    climbs = play(*UP, (2, FALLEN), *UP, (2, FALLEN), *UP, (2, TOP), (2, FALLEN))
    assert [c.result for c in climbs] == ["attempt", "attempt", "send"]


def test_touching_the_top_is_no_send():
    assert play(*UP, (0.3, TOP), (2, FALLEN))[0].result == "attempt"


def test_standing_does_not_start():
    assert play((20, STANDING)) == []


def test_walking_to_the_wall_does_not_start():
    walk = [(0.1, person(0.67, 0.16, 0.7, size=1.5 - i / 40)) for i in range(21)]
    assert play((2, walk[0][1]), *walk, (5, STANDING)) == []


def test_hidden_climber_keeps_filming():
    assert [c.result for c in play(*UP, (6, None), (1, MIDDLE), (2, TOP), (2, FALLEN))] == ["send"]


def test_someone_else_on_the_wall_does_not_start():
    assert play((10, MIDDLE), (5, TOP), (5, MIDDLE)) == []
