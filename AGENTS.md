# SendCam

Personal project (not ST work). Android only, no iPhone. See `README.md` for the design and status.

- **GitHub account: Nylio-prog.** Use `gh-nylio` instead of `gh`. Plain `git push` already picks the right account.
- The repo is **public**: never commit videos, frames, poses or anything else from `data/`, and no personal details.
- App: Kotlin and Compose in `app/`. Build with JDK 17: `JAVA_HOME="C:\Program Files (x86)\Android\openjdk\jdk-17.0.14"`. AGP 8.7.3 and compileSdk 35 on purpose: that SDK is installed on this PC.
- Install the **release** build on the phone. It holds real sessions: only update it with `adb install -r`, never uninstall it or clear its data. The debug build is a separate app (`com.nylio.sendcam.dev`, "SendCam test") that shows over the lock screen, for tests.
- Colours (`Theme.kt`): yellow (`Tape`) only for sends and the main action of a screen, red (`Rec`) only while filming. No pink: the user dislikes it.
- Python lives in `prototype/` and runs with `uv`. Run `uv run python -m pytest` after changing `sendcam/detector.py`.
- `detector.py` and `ClimbDetector.kt` hold the same logic. Change both, then run `prototype/export_parity.py` and the unit tests, which compare them.
- `rtm.py` holds the same logic as `Tracker.kt` and `BodyFinder.kt` (following people with RTMPose, found by YOLOX). Change both, then run `prototype/export_tracker.py` and `TrackerTest`, which runs the real models on the PC. The user wanted MediaPipe gone, to keep the app small and simple: no second pose model. ONNX Runtime stays at 1.22: newer ones are twice as large.
- The user rejected marking holds: too much friction. Filming must need no setup, and the user is always the one climbing.
- "Delete attempts after 24 hours" must stay off by default. The 24 hours count from when a clip was added or moved to the attempts (`attempt_since`), not from the day it was filmed: imported videos are often older. Changing the database needs a new version in `Library.Db.onUpgrade` and a test: the phone holds real sessions.
- Copies to the gallery (`GalleryCopyJob`, `updateCopy`) are on by default, for sends and attempts, as the user asked. They never run while the camera is on. A copy the user removed from the gallery is not made again. `GalleryCopyTest` covers the rules with a fake gallery; the export itself only runs on a phone (`MediaTest`).
- `Rewind` (last 2 minutes, on disk) is separate from the 11 s memory buffer that automatic clips use. It must never throw into or slow down the filming. `RewindTest` covers it on the PC, `RecorderTest` on the phone.
- Trimming only moves marks until the user taps *Delete the rest* (`Library.cut`). That copies the part to a new file and checks it before the old file is deleted. The user wants no spare seconds after that.
- Changing the zoom starts a new `ClimbDetector`, because the ground moves in the picture. The zoom is hidden while a climb is filmed by itself. No visible slider: the user has chalk on their hands.
- `Habits` learns the trims from the user's own ones, measured from what the climber did (start, landing, letting go), never from the app's trim. The `climb` table keeps the app's decisions and the user's choices, and `files/moves` the movements: numbers only, at most 500 climbs. A clip deleted by the user loses its movements, one deleted after 24 hours does not. Every change to a clip's file, trim or kind must also update `climb`. `HabitsTest` covers it. `tools/pull_moves.sh` copies them to `data/moves` for `evaluate.py mine`.
- `OldAttemptsTest`, `PlayerScreensTest`, `FilmingScreenTest` and `OldAttemptsScreensTest` run storage and screens on the PC with Robolectric, and draw the screens to `app/build/screens`.
- `ReplayTest` runs real recordings on the phone (`tools/push_replay.sh` first) and writes the poses it found. The phone finds slightly other poses than the PC, so check detector changes with `evaluate.py phone` too.
- `AutoFilmTest` films a scripted climber with the real camera.
- `MediaTest` (import and export) and `RecorderTest` (real camera) also run on the phone. `MediaTest` needs an original phone video in `files/media/original.mp4`.
- No text in the code: every text is in `res/values/strings.xml` and in all 14 `values-*` folders (`values-pt` is Brazilian, `values-in` Indonesian, `values-b+zh+Hant` Traditional Chinese). A new language also goes in `LANGUAGES` (`Language.kt`) and `res/xml/locales.xml`. Don't name a text like one of Compose's own (`selected`): it replaces it.
- Writing style of the app (the user wants short, professional texts): one short sentence, two at most. Buttons are a verb and what it acts on (*Save as send*). A setting shows its value, and explanations go in its dialog. Errors say what failed, then what to do. No chatty phrases, no *Videos deleted: 7* (use plurals), no text that repeats what the screen shows. Keep what the user needs before losing a video.
- `LanguagesTest` compares the files. `LanguageScreensTest` draws the main screens in every language on a 360 dp phone and fails if a text is cut, a word is split or a button needs two lines: then shorten the text.
