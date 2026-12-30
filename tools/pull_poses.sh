#!/bin/sh
# Copies the poses written by ReplayTest from the phone to data/phone/.
export MSYS_NO_PATHCONV=1
ADB="${ADB:-/c/Program Files (x86)/Android/android-sdk/platform-tools/adb.exe}"
mkdir -p data/phone
for f in $("$ADB" shell ls /sdcard/Android/data/com.nylio.sendcam.dev/files/ </dev/null | tr -d '\r' | grep '^[0-9]*\.csv$'); do
  "$ADB" pull "/sdcard/Android/data/com.nylio.sendcam.dev/files/$f" "data/phone/$f" </dev/null | tail -1
done
