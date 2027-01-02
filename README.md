# SendCam

An Android app that films your boulder attempts by itself. Place your phone and climb. Each try is saved as its own clip, sorted into **sends** and **attempts**, and the sends of a session can be saved ready for an Instagram post.

https://github.com/user-attachments/assets/0ba18164-df68-49a6-895a-49f57b231f67

The body outline, the send and the moving crop come from the app's own code, run on a stock video, and the screens are the real ones. The fall and the session are staged.

## What it does

- **Films by itself**, with nothing to set up. Clips begin 1.5 seconds before the climb. A send ends 1 second after you let go of the top hold or start to climb down. If you drop from the top, the landing is shown too. An attempt ends 1.5 seconds after you land. The file keeps some spare seconds on both sides, so the trim can be corrected.
- **Learns how you like your clips.** After five clips that you trimmed, or saved for Instagram as they were, new clips begin and end where you usually put the handles. Only the last 20 count.
- **Nothing is lost if the app misses a climb.** The last 2 minutes are always kept (1 to 5 in the settings). *Missed a climb?* freezes them and saves them as a send or an attempt, to be trimmed by hand. This also works for a while after the phone was locked or another app was opened.
- **Zoom with chalky hands:** tap one big button for wide or 1×, hold it and slide sideways for anything up to 3×.
- **The crop can follow you.** *Follow*, off by default, moves the 4:5 crop calmly along with the climber. In 4K it also zooms in a little, as long as the whole body fits. It can be turned on or off for each clip later, and moving the crop by hand turns it off. Imported videos and climbs saved with *Missed a climb?* keep a still crop.
- **Soft sounds** when filming starts and when a climb is saved, one for a send and one for an attempt. They play in earbuds if there are any, and music goes on. They can be turned off.
- **Phone microphone:** Android chooses the microphone, unless the setting *Phone microphone* is on. Then earbuds' microphones are left alone, as opening them can change their mode.
- **Shares clips:** select clips or open one, then share them, trimmed, to any app. The whole picture is sent. Nothing is added to the gallery for it.
- **Guesses sends:** you are stable at the top, and do not fall while reaching for more. After each climb, one tap corrects a wrong guess.
- **Sessions by date**, each with a tab for sends, one for good tries and one for attempts. *Good tries* are the ones worth keeping although they were no send: they are never deleted by themselves. Clips can be moved, trimmed again or deleted.
- **Saves battery.** The screen goes dark after 30 seconds without a touch (can be turned off), and comes back with a tap or for a moment when a clip is saved. The models look at fewer pictures while you wait, and hardly at any while nothing moves.
- **Keeps your zoom** for the next time.
- **Saves space, if you want.** Everything is kept by default. A setting deletes the videos of attempts after 24 hours; the session keeps their number, and sends and good tries are never deleted. The copies of those attempts in the gallery are deleted too.
- **Player:** drag along a strip of pictures to move the time, drag its ends to trim. *Delete the rest* makes the trim final and frees the space. Slow motion, and sound on or off for playing and saving. Swipe the video to see the next or the previous clip of the same kind.
- **Gallery albums.** Every climb filmed is also copied to the gallery, trimmed and in full 9:16. Sends, good tries and attempts each have their own album (*SendCam Sends*, *SendCam Good Tries*, *SendCam Attempts*), so that only the sends can be backed up. Each kind can go to another album, or not be copied. The copy follows when a clip is trimmed again or moved. Copies are made while the camera is off.
- **Safe to leave.** When another app is opened, the clip being filmed is saved and the camera is freed. It continues when you come back.
- **Instagram.** Films in 9:16 (Full HD, or 4K if chosen in the settings), shows the 4:5 area, and saves trimmed 4:5 copies to the album *SendCam Instagram*, or another one. A saved clip has the Instagram logo until it is trimmed again. If its crop or sound changes, saving it again makes a new copy.
- **15 languages.** English, French, Korean, Japanese, Spanish, German, Italian, Brazilian Portuguese, Simplified and Traditional Chinese, Russian, Polish, Dutch, Turkish and Indonesian. The app follows the phone, or the language chosen in the settings. The translations have not been checked by native speakers yet: corrections are welcome in `app/src/main/res/values-*/strings.xml`.
- **Import** videos: they go to the session of the day they were filmed. The day can be changed, before the import and later.

Everything runs on the phone. Nothing is uploaded, clips are kept in the app's own storage, and Google Photos and Drive only see the copies in the gallery.

## How it works

1. The camera is encoded all the time, but only the last 11 seconds are kept in memory ([`Recorder.kt`](app/src/main/java/com/nylio/sendcam/camera/Recorder.kt)). The last 2 minutes go round in a temporary file of 128 MB per minute (384 MB in 4K) ([`Rewind.kt`](app/src/main/java/com/nylio/sendcam/camera/Rewind.kt)), which is deleted 10 minutes after the camera stops, or at the next start of the app.
2. [RTMPose](https://github.com/open-mmlab/mmpose/tree/main/projects/rtmpose) (size m, 26 points) finds shoulders, hands, hips and feet 10 times per second, also when they are partly hidden. It needs to know where you are: a small person finder ([YOLOX](https://github.com/Megvii-BaseDetection/YOLOX) nano) says that once per second, and in between the app follows your movement ([`Tracker.kt`](app/src/main/java/com/nylio/sendcam/detect/Tracker.kt)).
3. **Ground:** before each climb you stand still on straight legs in front of the wall. That shows where the ground is ([`ClimbDetector.kt`](app/src/main/java/com/nylio/sendcam/detect/ClimbDetector.kt)).
4. **Start:** the feet leave that level. Walking up to the wall can look the same at first, as the feet also get higher in the picture, so this only starts the filming. After the climb, the app looks back for the moment that looks most like a first step onto the wall. Just before it, a climber stands still on straight legs, with the hands up on the holds and the hips low. The weights of these 5 signs are learned from labelled climbs (`learn_start.py`). **End:** the feet are back on the ground, or the climber has been gone for 4 seconds. People far behind are not taken for the climber. Then the app looks back for the first moment on the mat, because somebody who rolls over has the feet in the air again. If the hips never rose, or the hands never went up, it was only walking and the clip is dropped.
5. **Send:** what a judge looks for, a stable position at the top. The filming always goes on until the climber is on the ground. Only then the app looks back for the highest place where two hands or feet stayed for 0.4 s, so that topping out and dropping at once counts too. It has to be where boulders end: at least 5 torso lengths above the hips of the climber standing on the ground, or near the top of the picture for lower walls. And nothing goes further up in the last second there, as that is a fall on the way to the next hold. Any two of hands and feet count, because some boulders end hanging from the feet. The moment you let go is the last one with a hand or foot still at the top.
6. **Following:** with each clip, the app keeps where the middle of the crop is every 0.1 seconds ([`CropPath.kt`](app/src/main/java/com/nylio/sendcam/data/CropPath.kt)). It is worked out after the climb, so it can ignore small movements and begin to move just before the climber does.
7. **Sounds:** when the phone's own speaker plays one, the microphone hears it too. For that moment, the sound of the moment before is repeated in the video ([`Cues.kt`](app/src/main/java/com/nylio/sendcam/camera/Cues.kt)).
8. **Learning:** for each climb it films, the app keeps what it decided, what you changed, and the movements as numbers (at most 500 climbs, well under 100 KB for a minute, no pictures) ([`Habits.kt`](app/src/main/java/com/nylio/sendcam/data/Habits.kt)). They never leave the phone, unless you copy them to a computer to improve the detector (`tools/pull_moves.sh`, then `evaluate.py mine`). When you delete a clip, its movements are deleted too.

9. **Battery:** during a climb the models look at 10 pictures per second, at 5 while the climber waits, and at 2 while nobody is there. Pictures in which nothing moved are not looked at, except one now and then. Once the climber is known, nobody else is followed (`Pace` and `Tracker` in [`Tracker.kt`](app/src/main/java/com/nylio/sendcam/detect/Tracker.kt)).

It assumes that you are the only one climbing in the picture.

## Build

Needs JDK 17 and the Android SDK 35 (`sdk.dir` in `local.properties`). The two models (60 MB) are downloaded by the first build.

```sh
./gradlew :app:assembleRelease        # signed with the local debug key
./gradlew :app:testDebugUnitTest
```

The detector is developed in Python on recorded poses (`prototype/`) and ported to Kotlin. A unit test compares both on local recordings.

## Results so far

Compared with times annotated by eye on pictures 0.2 s apart. The detector was developed on these recordings, so expect somewhat worse results elsewhere.

- *First recordings:* one climber, 10 raw recordings (7.4 minutes, 18 falls and 1 send, with waiting and walking around) and 4 clips trimmed for posting (3 of them full sends).
- *A whole session* filmed with the app: two climbers of different size, 59 climbs, 5 of them sends, often loosely framed.

| | Climbs found | Extra clips | Wrong send or attempt | Starts more than 0.5 s early / late | Ends more than 0.5 s off |
|---|---|---|---|---|---|
| First recordings | 23 of 23 | 1 | 0 | 0 / 0 | 0 |
| Session, before version 0.18 | 56 of 59 | 5 | 1 | 15 / 6 | 7 |
| Session, now | 56 of 59 | 5 | 0 | 4 / 3 | 5 |

The 3 climbs not found in the session had begun before their recording did. 

**Generic on purpose.** The detector should work for any climber and gym, so it has few and plain rules, and is judged by climbs it has learned nothing from. Version 0.18.0 weighed 15 signs and was slightly better on the recordings it knew. Learned from the first recordings only, it then chose a wrong start for 48 of 103 climbs of the session, with its new climber and framing. With 5 signs it is 9 of 103. Rules that made no difference were removed.

Filming went on for up to 25 seconds after the climber had left, because somebody far behind was taken for the climber. Now it is 4 to 6 seconds in this session.

While climbing, the climber is found in 99% of the pictures.

Until version 0.12 the app used MediaPipe Pose, which found the climber in 94% of the pictures and had more trouble with hidden arms and legs: in a blind comparison of 24 pictures, RTMPose was better in 9, MediaPipe in 1.

`stress.py` makes the recordings worse. With 40% of the pictures lost, nearly all climbs are still found. With the wall 30% smaller in the picture, 22 of 23 are found and no send is missed.

On a Galaxy S23 the models take 60 to 95 ms per picture (median per recording, camera off), and the slowest 5% up to 240 ms. There are 100 ms per picture, and the detector still works with 5 pictures per second. With the poses found by the phone, all 19 climbs of the recordings are found, with one extra clip and no send taken for an attempt or the other way round. The speed while filming has not been measured yet.

Looking at fewer pictures while waiting (`saving.py`) halves the work of the models in the parts of these recordings where nobody climbs, and finds the same 23 climbs, with none taken for the wrong kind. One start is then 3 s late, in a recording that begins just before the climb. In the session, one try of a second is missed. How much longer the battery lasts has not been measured yet.

Known limits:

- Other climbers passing in front of you have not been tested.
- When the climber steps onto the wall, off again and on again, the clip begins at one of these moments. The seconds before are in the file, and the trim handles bring them back.
- Only 9 sends were tested. In a gym with low walls, more sends may be taken for attempts. No real try fell close to the top, so this was tested by ending the sends early, while a hand was on the way to the next hold: none of these 141 moments is taken for a send (57 before this was checked).
- Who only touches the last hold for a moment (about 0.2 s or less) may get an attempt: a hand that slaps a hold while falling looks the same. In falls made up from the real sends, a top held for 0.3 s was found in 11 of 13.
- A climber who matches a hold high up and then lets go without trying the next one looks like a send. Only marked holds could tell.
- Hanging from the feet was only tested with made-up movements and pictures turned upside down. The model reads such a body well, but may lose sight of it.

## Run the prototype

Needs [uv](https://docs.astral.sh/uv/). From `prototype/`:

```sh
uv sync
mkdir -p ../models ../data/videos ../data/poses
cp ../app/src/main/assets/*.onnx ../models/    # downloaded by the first build of the app
uv run python -m sendcam.rtm ../data/videos/01_name.mp4 ../models/rtmpose_m_feet.onnx ../models/yolox_nano.onnx ../data/poses/01_name_rtm.npz
uv run python evaluate.py rtm    # compare with the annotated times
uv run python stress.py rtm      # the same in worse conditions
uv run python saving.py now 10/s # how much work the models have, and what it changes
uv run python -m pytest
```

Videos, poses and models are git-ignored. `clips.json` and `data/raw.json` (local) hold the annotated times. `annotate.py` makes the images used to annotate. To use the poses found by the phone, run `tools/push_replay.sh`, `ReplayTest` and `tools/pull_poses.sh`, then `evaluate.py phone`.

## Next steps

1. Test the detector in more sessions and other gyms. If that shows a need: optional marks for the start and the top hold.
2. Measure the battery on the phone, then decide about the camera itself (fewer pictures while nobody is there) and the chip for AI models.
3. Find the climbs in imported videos, instead of importing them as one clip. Now possible, as no holds need to be marked.

RTMPose and YOLOX are under the Apache license 2.0 (see `licenses/`).

The climbing shots in the video are free stock clips from [Mixkit](https://mixkit.co/free-stock-video/bouldering/). The music is [Dance Robot ACTIVATE](https://freemusicarchive.org/music/Loyalty_Freak_Music/ROLLER_DISCO_DANCE_DANCE/Loyalty_Freak_Music_-_ROLLER_DISCO_DANCE_DANCE_-_02_Dance_Robot_ACTIVATE/) by Loyalty Freak Music ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)), edited for the video.

The font is [Bricolage Grotesque](https://github.com/ateliertriay/bricolage) (OFL, see `licenses/`).
