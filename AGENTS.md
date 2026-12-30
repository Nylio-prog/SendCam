# SendCam

Personal project (not ST work). Android only, no iPhone. See `README.md` for the design and status.

- **GitHub account: Nylio-prog.** Use `gh-nylio` instead of `gh`. Plain `git push` already picks the right account.
- The repo is **public**: never commit videos, frames, poses or anything else from `data/`, and no personal details.
- Python lives in `prototype/` and runs with `uv`. Run `uv run pytest` after changing `sendcam/detector.py`.
- Keep `detector.py` free of dependencies: it will be ported to Kotlin.
