import pytest

from sendcam.detector import FEET, HANDS, HIPS, Config, Detector, Route, run

ROUTE = Route(start=[(0.3, 0.6)], finish=[(0.6, 0.1)], mat_y=0.9)


def person(hands, hip, feet):
    p = [(*hip, 1.0)] * 33
    for hand in HANDS:
        for i in hand:
            p[i] = (*hands, 1.0)
    for i in FEET:
        p[i] = (*feet, 1.0)
    for i in HIPS:
        p[i] = (*hip, 1.0)
    return p


READY = person((0.3, 0.6), (0.3, 0.75), (0.3, 0.95))
ON_WALL = person((0.3, 0.6), (0.3, 0.7), (0.3, 0.85))
MIDDLE = person((0.45, 0.35), (0.45, 0.5), (0.45, 0.65))
TOP = person((0.6, 0.1), (0.6, 0.3), (0.6, 0.45))
FALLEN = person((0.45, 0.6), (0.45, 0.7), (0.45, 0.95))
PASSER_BY = person((0.8, 0.75), (0.8, 0.75), (0.8, 0.95))


def play(*parts):
    """parts: (seconds, [people]) at 10 frames per second."""
    frames = [people for seconds, people in parts for _ in range(round(seconds * 10))]
    return run(ROUTE, [i / 10 for i in range(len(frames))], frames)


def test_send():
    (climb,) = play((3, [READY]), (2, [ON_WALL]), (5, [MIDDLE]), (3, [TOP]))
    assert climb.start == pytest.approx(3)
    assert climb.end == pytest.approx(10)
    assert climb.result == "send"


def test_fall_is_an_attempt():
    (climb,) = play((3, [READY]), (2, [ON_WALL]), (5, [MIDDLE]), (3, [FALLEN]))
    assert climb.end == pytest.approx(10)
    assert climb.result == "attempt"


def test_holding_the_start_without_leaving_the_mat_does_not_start():
    assert play((20, [READY])) == []


def test_someone_walking_past_does_not_start():
    assert play((20, [PASSER_BY])) == []


def test_passer_by_does_not_end_the_climb():
    (climb,) = play((1, [READY]), (2, [ON_WALL]), (5, [PASSER_BY, MIDDLE]), (3, [PASSER_BY, TOP]))
    assert climb.result == "send"


def test_climber_hidden_by_passer_by_keeps_recording():
    (climb,) = play((1, [READY]), (2, [ON_WALL]), (1, [MIDDLE]), (8, [PASSER_BY]), (2, [MIDDLE]), (3, [TOP]))
    assert climb.result == "send"


def test_gives_up_when_the_climber_is_gone():
    (climb,) = play((1, [READY]), (2, [ON_WALL]), (1, [MIDDLE]), (20, []))
    assert climb.result == "lost"


def test_several_attempts_in_one_session():
    one = [(3, [READY]), (2, [ON_WALL]), (3, [MIDDLE]), (3, [FALLEN])]
    climbs = play(*one, *one, (3, [READY]), (2, [ON_WALL]), (3, [MIDDLE]), (3, [TOP]))
    assert [c.result for c in climbs] == ["attempt", "attempt", "send"]


def test_clip_adds_seconds_before_and_after():
    d = Detector(ROUTE, Config(pre_roll=5, post_roll=3))
    (climb,) = play((10, [READY]), (2, [ON_WALL]), (3, [MIDDLE]), (3, [TOP]))
    assert d.clip(climb) == pytest.approx((5, 18))


def test_fall_out_of_frame_ends_when_last_seen():
    (climb,) = play((1, [READY]), (2, [ON_WALL]), (1, [MIDDLE]), (5, []))
    assert climb.end == pytest.approx(3.9)
    assert climb.result == "lost"
