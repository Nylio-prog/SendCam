#!/bin/sh
# Copies data/replay to the app's private folder on the phone (debug build only).
export MSYS_NO_PATHCONV=1
ADB="${ADB:-/c/Program Files (x86)/Android/android-sdk/platform-tools/adb.exe}"
"$ADB" push data/replay/. /data/local/tmp/replay/ | tail -1
"$ADB" shell 'chmod -R a+rX /data/local/tmp/replay; run-as com.nylio.sendcam.dev sh -c "mkdir -p files/replay && cp /data/local/tmp/replay/* files/replay/ && ls files/replay | wc -l"; rm -r /data/local/tmp/replay'
