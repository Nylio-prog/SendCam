# SendCam

An Android app (in progress) that films your boulder attempts by itself: put the phone on a tripod, tap the start and finish holds, climb. It keeps a few seconds before you leave the mat and stops a few seconds after the last hold.

**Status:** detection prototype in Python, run on a PC. There is no Android app yet.

## How it works

1. The user taps the start hold, the finish hold and the edge of the mat.
2. The camera records all the time but only keeps the last seconds (not built yet).
3. A pose model finds everyone's hands, hips and feet 10 times per second.
4. **Start:** someone has both hands on the start hold and their feet off the mat for 0.5 s. From then on, only that person is followed.
5. **End:** both hands on the finish hold for 1 s (*send*), or feet back on the mat (*attempt*). If the climber is hidden, recording continues.

The logic is in [`detector.py`](prototype/sendcam/detector.py). It has no video or model dependency, so that it can be ported to Kotlin.

## Results so far

Four clips, one climber, MediaPipe Pose, compared with times annotated by eye:

| | Result |
|---|---|
| Someone found | 93 to 100% of frames, depending on clip and model |
| Start | 4 of 4, within 0.8 s |
| Finish | 3 of 3, within 0.9 s (the 4th clip ends as the finish is reached) |

What this does **not** show yet:

- The clips were already trimmed for posting, and the hold positions and `reach` were set on these same clips.
- No real fall, no other people in frame, no long waiting time. Falls are only simulated (`stress.py`), other people only in unit tests.
- The finish is the weak spot: it depends on how precisely the hold is tapped, because a hand on a neighbouring hold can count.
- Nothing was measured on a phone.

## Run it

Needs [uv](https://docs.astral.sh/uv/). From `prototype/`:

```sh
uv sync
mkdir -p ../models ../data/videos ../data/poses
curl -L -o ../models/pose_landmarker_full.task https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task
uv run python -m sendcam.pose ../data/videos/01_name.mp4 ../models/pose_landmarker_full.task ../data/poses/01_name_full.npz
uv run python evaluate.py full   # compare with clips.json (all clips listed there need poses)
uv run pytest
```

Videos, poses and models are git-ignored. `clips.json` holds the taps and annotated times per clip.

## Next steps

1. Test on raw, untrimmed gym videos: falls, other climbers, waiting time.
2. Make the finish robust, for example by recording until the climber is back on the mat and then cutting after the last hold.
3. Android app in Kotlin: camera with a rolling buffer, MediaPipe, the ported detector.
