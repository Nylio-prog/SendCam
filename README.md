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

MediaPipe Pose, one climber, compared with times annotated by eye.

**10 raw recordings** (7.4 minutes, 19 climbs: 18 falls and 1 send, with waiting and walking in and out of frame). The detector was not tuned on them:

| Model | Climbs found | Whole climb in the saved clip | Extra clips |
|---|---|---|---|
| full | 19 of 19 | 19 of 19 | 1 (a jump to a hold) |
| lite | 18 of 19 | 18 of 19 | 4 |

With hold taps off by up to 5% of the frame, `full` still saves 98% of the climbs completely.

**4 clips trimmed for posting** (used to choose the settings): start 4 of 4 within 0.8 s, finish 3 of 3 within 0.9 s.

Known limits:

- About 1 climb in 5 starts more than 1.5 s early (up to 9 s): standing against the wall with one foot on a hold can look like being off the mat. Nothing is cut, the clip is just longer.
- A climber who falls out of frame counts as "lost" and not as an attempt, and the app would wait 15 s before it saves the clip.
- Only 1 send in the raw recordings, so the finish is barely tested.
- Nobody else climbs in these recordings. Other people are only covered by unit tests.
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

Videos, poses and models are git-ignored. `clips.json` holds the taps and annotated times per clip. `evaluate_raw.py` and `stress_raw.py` do the same for raw recordings, with annotations in `data/raw.json` (local). `annotate.py` makes the images used to annotate.

## Next steps

1. Learn the height of the standing foot instead of relying only on the mat line, and test with other climbers in frame.
2. Make the finish robust, for example by recording until the climber is back on the mat and then cutting after the last hold.
3. Android app in Kotlin: camera with a rolling buffer, MediaPipe, the ported detector.
