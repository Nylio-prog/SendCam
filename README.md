# SendCam

An Android app that films your boulder attempts by itself. Prop up the phone, tap the start and finish holds, put a line on the edge of the mat, and climb. Each try is saved as its own clip, sorted into **sends** and **attempts**, and the sends of a session can be saved ready for an Instagram post.

## What it does

- **Films by itself.** Clips are trimmed to 1.5 seconds before the climb, 3 seconds after a send and 1.5 seconds after a fall. The file keeps up to 6 seconds before the climb, so the trim can be corrected.
- **Sessions by date**, each with a tab for sends and one for attempts. Clips can be moved, trimmed again or deleted.
- **The marks follow the wall.** Use the phone while you rest and prop it up again: the app recognises the wall and moves the marks.
- **Safe to leave.** When another app is opened, the clip being filmed is saved and the camera is freed. It continues when you come back.
- **Instagram.** Films in 9:16, shows the 4:5 area, warns when the route does not fit it, and saves trimmed 4:5 copies to the album *SendCam*.
- **Import** videos: they go to the session of the day they were filmed. The day can be changed, before the import and later.

Everything runs on the phone. Nothing is uploaded.

## How it works

1. The camera is encoded all the time, but only the last 8 seconds are kept in memory ([`Recorder.kt`](app/src/main/java/com/nylio/sendcam/camera/Recorder.kt)).
2. MediaPipe Pose finds hands, hips and feet 10 times per second.
3. **Start:** both hands on the start hold, then feet off the mat for 0.5 s. **Send:** both hands on the finish hold for 1 s. **Attempt:** feet back on the mat ([`ClimbDetector.kt`](app/src/main/java/com/nylio/sendcam/detect/ClimbDetector.kt)).
4. Between climbs, the picture is matched with the one on which the holds were marked, to move the marks ([`WallMatcher.kt`](app/src/main/java/com/nylio/sendcam/detect/WallMatcher.kt)).

## Build

Needs JDK 17 and the Android SDK 35 (`sdk.dir` in `local.properties`). The pose model is downloaded by the first build.

```sh
./gradlew :app:assembleRelease        # signed with the local debug key
./gradlew :app:testDebugUnitTest
```

The detector is developed in Python on recorded poses (`prototype/`) and ported to Kotlin. A unit test compares both on local recordings.

## Results so far

MediaPipe Pose, one climber, compared with times annotated by eye.

**10 raw recordings** (7.4 minutes, 19 climbs: 18 falls and 1 send, with waiting and walking in and out of frame). One setting, the margin around the mat line, was chosen on these recordings, so expect somewhat worse results elsewhere:

| Where | Model | Climbs found | Whole climb in the saved file | Extra clips |
|---|---|---|---|---|
| PC | full | 19 of 19 | 19 of 19 | 2 |
| PC | lite | 18 of 19 | 18 of 19 | 5 |
| Galaxy S23 (used by the app) | full | 19 of 19 | not measured | 0 |

With hold taps off by up to 5% of the frame, `full` still saves 98% of the climbs completely (on the PC).

On the Galaxy S23, finding the pose takes 13 to 55 ms per picture (medians per recording), with 100 ms available.

**4 clips trimmed for posting** (used to choose the settings): start 4 of 4 within 1 s, finish 3 of 3 within 0.8 s.

The marks were moved from one recording to another of the same wall in 24 of 24 cases (within 5% of the picture height, `realign.py`).

Known limits:

- On the phone, 4 of 19 clips start 2.5 to 8 s too early: standing against the wall with one foot on a hold can look like being off the mat. The trim handles fix it.
- A climber who falls out of frame is saved under attempts with "Check end", after 8 s.
- Only 1 send in the raw recordings, so the finish is barely tested.
- Nobody else climbs in these recordings. Other people are only covered by unit tests.
- Not used in a real session yet. The recordings were played through the detector on the phone, and the camera was tested separately.

## Run the prototype

Needs [uv](https://docs.astral.sh/uv/). From `prototype/`:

```sh
uv sync
mkdir -p ../models ../data/videos ../data/poses
curl -L -o ../models/pose_landmarker_full.task https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task
uv run python -m sendcam.pose ../data/videos/01_name.mp4 ../models/pose_landmarker_full.task ../data/poses/01_name_full.npz
uv run python evaluate.py full   # compare with clips.json (all clips listed there need poses)
uv run python -m pytest
```

Videos, poses and models are git-ignored. `clips.json` holds the taps and annotated times per clip. `evaluate_raw.py` and `stress_raw.py` do the same for raw recordings, with annotations in `data/raw.json` (local). `annotate.py` makes the images used to annotate.

## Next steps

1. Use it in a real session, and test it with other climbers in the picture.
2. Find the climbs in imported videos, instead of importing them as one clip.
3. Follow the climber with the crop.

The font is [Bricolage Grotesque](https://github.com/ateliertriay/bricolage) (OFL, see `licenses/`).
