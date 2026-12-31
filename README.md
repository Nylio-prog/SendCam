# SendCam

An Android app that films your boulder attempts by itself. Prop up the phone and climb. Each try is saved as its own clip, sorted into **sends** and **attempts**, and the sends of a session can be saved ready for an Instagram post.

## What it does

- **Films by itself**, with nothing to set up. Clips begin 1.5 seconds before the climb. A send ends 1 second after you let go of the top hold or start to climb down, an attempt 1.5 seconds after you land. The file keeps some spare seconds on both sides, so the trim can be corrected.
- **Learns how you like your clips.** After five clips that you trimmed, or saved for Instagram as they were, new clips begin and end where you usually put the handles. Only the last 20 count.
- **Nothing is lost if the app misses a climb.** The last 2 minutes are always kept (1 to 5 in the settings). *Missed a climb?* freezes them and saves them as a send or an attempt, to be trimmed by hand. This also works for a while after the phone was locked or another app was opened.
- **Zoom with chalky hands:** tap one big button for wide or 1×, hold it and slide sideways for anything up to 3×.
- **Guesses sends:** both hands near the top of the picture. After each climb, one tap corrects a wrong guess.
- **Sessions by date**, each with a tab for sends and one for attempts. Clips can be moved, trimmed again or deleted.
- **Saves space, if you want.** Everything is kept by default. A setting deletes the videos of attempts after 24 hours; the session keeps their number, and sends are never deleted. Copies in the gallery stay.
- **Player:** drag along a strip of pictures to move the time, drag its ends to trim. *Delete the rest* makes the trim final and frees the space. Slow motion, and sound on or off for playing and saving.
- **Gallery albums.** Every climb filmed is also copied to the album *SendCam*, trimmed and in full 9:16, so that it can be backed up. Sends and attempts can each go to another album, or not be copied. The copy follows when a clip is trimmed again or moved. Copies are made while the camera is off.
- **Safe to leave.** When another app is opened, the clip being filmed is saved and the camera is freed. It continues when you come back.
- **Instagram.** Films in 9:16 (Full HD, or 4K if chosen in the settings), shows the 4:5 area, and saves trimmed 4:5 copies to the album *SendCam*, or another one.
- **15 languages.** English, French, Korean, Japanese, Spanish, German, Italian, Brazilian Portuguese, Simplified and Traditional Chinese, Russian, Polish, Dutch, Turkish and Indonesian. The app follows the phone, or the language chosen in the settings. The translations have not been checked by native speakers yet: corrections are welcome in `app/src/main/res/values-*/strings.xml`.
- **Import** videos: they go to the session of the day they were filmed. The day can be changed, before the import and later.

Everything runs on the phone. Nothing is uploaded, clips are kept in the app's own storage, and Google Photos and Drive only see the copies in the gallery.

## How it works

1. The camera is encoded all the time, but only the last 11 seconds are kept in memory ([`Recorder.kt`](app/src/main/java/com/nylio/sendcam/camera/Recorder.kt)). The last 2 minutes go round in a temporary file of 128 MB per minute (384 MB in 4K) ([`Rewind.kt`](app/src/main/java/com/nylio/sendcam/camera/Rewind.kt)), which is deleted 10 minutes after the camera stops, or at the next start of the app.
2. [RTMPose](https://github.com/open-mmlab/mmpose/tree/main/projects/rtmpose) (size m, 26 points) finds shoulders, hands, hips and feet 10 times per second, also when they are partly hidden. It needs to know where you are: MediaPipe Pose finds that once per second, and in between the app follows your movement ([`Tracker.kt`](app/src/main/java/com/nylio/sendcam/detect/Tracker.kt)). On a phone where RTMPose is too slow or does not run, MediaPipe does it all ([`RtmFinder.kt`](app/src/main/java/com/nylio/sendcam/detect/RtmFinder.kt)).
3. **Ground:** before each climb you stand still on straight legs in front of the wall. That shows where the ground is ([`ClimbDetector.kt`](app/src/main/java/com/nylio/sendcam/detect/ClimbDetector.kt)).
4. **Start:** the feet leave that level. **End:** they are back on it. Then the app looks back at the whole climb for the first moment on the mat, because somebody who rolls over has the feet in the air again. If the hips never rose, or the hands never went up, it was only walking and the clip is dropped.
5. **Send:** both hands in the top quarter of the picture for 0.7 s. This works because the whole route is framed. If the picture shows a lot of wall above the last hold, sends are saved as attempts. The moment you let go is the last one with a hand still at the top.
6. **Learning:** for each climb it films, the app keeps what it decided, what you changed, and the movements as numbers (at most 500 climbs, well under 100 KB for a minute, no pictures) ([`Habits.kt`](app/src/main/java/com/nylio/sendcam/data/Habits.kt)). They never leave the phone, unless you copy them to a computer to improve the detector (`tools/pull_moves.sh`, then `evaluate.py mine`). When you delete a clip, its movements are deleted too.

It assumes that you are the only one climbing in the picture.

## Build

Needs JDK 17 and the Android SDK 35 (`sdk.dir` in `local.properties`). The two pose models (65 MB) are downloaded by the first build.

```sh
./gradlew :app:assembleRelease        # signed with the local debug key
./gradlew :app:testDebugUnitTest
```

The detector is developed in Python on recorded poses (`prototype/`) and ported to Kotlin. A unit test compares both on local recordings.

## Results so far

One climber, compared with times annotated by eye on pictures 0.2 s apart: 10 raw recordings (7.4 minutes, 18 falls and 1 send, with waiting and walking around) and 4 clips trimmed for posting (3 of them full sends). The detector was developed on these recordings, so expect somewhat worse results elsewhere.

| Poses found by | Climbs found | Extra clips | Wrong send or attempt |
|---|---|---|---|
| RTMPose on the PC, all recordings | 23 of 23 | 1 | 0 |
| MediaPipe on the Galaxy S23, raw recordings | 19 of 19 | 2 | 0 |

One of the extra clips is a real try that was not annotated.

How far the start and the landing are from the annotated times:

| Poses found by | Starts more than 0.5 s off | Landings more than 0.5 s off |
|---|---|---|
| RTMPose on the PC | 1 of 23 (0.7 s late) | 1 of 19 (1.2 s late) |
| MediaPipe on the PC | 1 of 23 (3 s late) | 0 of 19 |
| MediaPipe on the Galaxy S23 | 0 of 19 | 0 of 19 |

RTMPose replaced MediaPipe because it sees the body better, not because of these numbers. While climbing, it finds the climber in 99% of the pictures (MediaPipe 94%). Compared with the largest RTMPose model, the hands are in the right place in 88% of them (58%) and the ankles in 93% (58%). In a blind comparison of 24 pictures, RTMPose was better in 9, MediaPipe in 1.

`stress.py` makes the recordings worse. With RTMPose and 40% of the pictures lost, nearly all climbs are still found. With the wall 20% smaller in the picture, 22 of 23 are found and 2 sends become attempts, because the top hold is then too far below the top of the picture: frame the route tightly.

With MediaPipe, finding the pose takes 27 to 46 ms per picture on the S23 (medians per recording), with 100 ms available. RTMPose has not been measured on it yet.

Known limits:

- RTMPose has only run on the PC so far.
- Other climbers passing in front of you have not been tested.
- Only one recording shows a climber letting go of the top, so that moment is hardly tested.
- Standing on a low foothold with straight legs before climbing can look like standing on the ground: 1 of 23 clips starts late. The missing seconds are in the file, and the trim handles bring them back.
- Only 4 sends were tested.
- Not used in a real session yet. The recordings were played through the detector on the phone, and filming was tested with the real camera and a scripted climber (`AutoFilmTest`).

## Run the prototype

Needs [uv](https://docs.astral.sh/uv/). From `prototype/`:

```sh
uv sync
mkdir -p ../models ../data/videos ../data/poses
curl -L -o ../models/pose_landmarker_full.task https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task
cp ../app/src/main/assets/rtmpose_m_feet.onnx ../models/    # downloaded by the first build of the app
uv run python -m sendcam.rtm ../data/videos/01_name.mp4 ../models/rtmpose_m_feet.onnx ../models/pose_landmarker_full.task ../data/poses/01_name_rtm.npz
uv run python evaluate.py rtm    # compare with the annotated times
uv run python stress.py rtm      # the same in worse conditions
uv run python -m pytest
```

Videos, poses and models are git-ignored. `clips.json` and `data/raw.json` (local) hold the annotated times. `annotate.py` makes the images used to annotate. To use the poses found by the phone, run `tools/push_replay.sh`, `ReplayTest` and `tools/pull_poses.sh`, then `evaluate.py phone`.

## Next steps

1. Use it in a real session, and see how it copes with other climbers in the picture.
2. Find the climbs in imported videos, instead of importing them as one clip. Now possible, as no holds need to be marked.
3. Follow the climber with the crop.

RTMPose is under the Apache license 2.0 (see `licenses/`).

The font is [Bricolage Grotesque](https://github.com/ateliertriay/bricolage) (OFL, see `licenses/`).
