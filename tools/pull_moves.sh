#!/bin/sh
# Copies the movements of the climbs filmed on the phone, and what the user made of them, to data/moves/. Only numbers, no pictures.
export MSYS_NO_PATHCONV=1
ADB="${ADB:-/c/Program Files (x86)/Android/android-sdk/platform-tools/adb.exe}"
"$ADB" pull /sdcard/Android/data/com.nylio.sendcam/files/moves data/ </dev/null | tail -1
