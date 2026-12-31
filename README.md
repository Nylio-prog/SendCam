# SendCam

An Android app that films your boulder attempts by itself. Prop up the phone and climb. Each try is saved as its own clip, sorted into **sends** and **attempts**, and the sends of a session can be saved ready for an Instagram post.

## What it does

- **Films by itself**, with nothing to set up. Clips are trimmed to 1.5 seconds before the climb, a few seconds after the top of a send, and 1.5 seconds after a fall. The file keeps up to 6 seconds before the climb, so the trim can be corrected.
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
2. MediaPipe Pose finds shoulders, hands, hips and feet 10 times per second.
3. **Ground:** before each climb you stand still on straight legs in front of the wall. That shows where the ground is ([`ClimbDetector.kt`](app/src/main/java/com/nylio/sendcam/detect/ClimbDetector.kt)).
4. **Start:** the feet leave that level. **End:** they are back on it. If the hips never rose, or the hands never went up, it was only walking and the clip is dropped.
5. **Send:** both hands in the top quarter of the picture for 0.7 s. This works because the whole route is framed. If the picture shows a lot of wall above the last hold, sends are saved as attempts.

It assumes that you are the only one climbing in the picture.

## Build

Needs JDK 17 and the Android SDK 35 (`sdk.dir` in `local.properties`). The pose model is downloaded by the first build.

```sh
./gradlew :app:assembleRelease        # signed with the local debug key
./gradlew :app:testDebugUnitTest
```

The detector is developed in Python on recorded poses (`prototype/`) and ported to Kotlin. A unit test compares both on local recordings.

## Results so far

One climber, compared with times annotated by eye: 10 raw recordings (7.4 minutes, 18 falls and 1 send, with waiting and walking around) and 4 clips trimmed for posting (3 of them full sends). The detector was developed on these recordings, so expect somewhat worse results elsewhere.

| Poses found by | Climbs found | Extra clips | Wrong send or attempt |
|---|---|---|---|
| Galaxy S23, raw recordings | 19 of 19 | 2 | 0 |
| PC, all recordings | 23 of 23 | 1 | 0 |

One of the extra clips is a real try that was not annotated.

`stress.py` makes the recordings worse. With 40% of the pictures lost, 18 of 19 climbs are still found; with the wall 20% smaller in the picture, all are found and all sends are recognised. At 30% smaller, one send becomes an attempt.

Finding the pose takes 27 to 46 ms per picture on the S23 (medians per recording), with 100 ms available.

Known limits:

- On the phone, 2 of 19 clips start 3 to 4 s early. In both, the climber was hidden from the model while pulling on.
- Standing on a low foothold with straight legs before climbing can look like standing on the ground: 1 of 23 clips starts 3 s late. The missing seconds are in the file, and the trim handles bring them back.
- Only 4 sends were tested.
- Not used in a real session yet. The recordings were played through the detector on the phone, and filming was tested with the real camera and a scripted climber (`AutoFilmTest`).

## Run the prototype

Needs [uv](https://docs.astral.sh/uv/). From `prototype/`:

```sh
uv sync
mkdir -p ../models ../data/videos ../data/poses
curl -L -o ../models/pose_landmarker_full.task https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task
uv run python -m sendcam.pose ../data/videos/01_name.mp4 ../models/pose_landmarker_full.task ../data/poses/01_name_full.npz
uv run python evaluate.py full    # compare with the annotated times
uv run python stress.py full      # the same in worse conditions
uv run python -m pytest
```

Videos, poses and models are git-ignored. `clips.json` and `data/raw.json` (local) hold the annotated times. `annotate.py` makes the images used to annotate. To use the poses found by the phone, run `tools/push_replay.sh`, `ReplayTest` and `tools/pull_poses.sh`, then `evaluate.py phone`.

## Next steps

1. Use it in a real session, and see how it copes with other climbers in the picture.
2. Find the climbs in imported videos, instead of importing them as one clip. Now possible, as no holds need to be marked.
3. Follow the climber with the crop.

The font is [Bricolage Grotesque](https://github.com/ateliertriay/bricolage) (OFL, see `licenses/`).
