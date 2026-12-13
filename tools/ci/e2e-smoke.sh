#!/usr/bin/env bash
# CI only (never run locally: CLAUDE.md forbids local emulators). Installs a debug APK on the running emulator, starts
# the launcher activity and checks that it is resumed and that the process did not crash.
#   tools/ci/e2e-smoke.sh <apk> <component>
# Example: tools/ci/e2e-smoke.sh wear-debug.apk io.github.alien2003.cotorra/.wear.MainActivity
set -euo pipefail
apk="${1:?apk}"
component="${2:?component}"
package="${component%%/*}"

adb wait-for-device
# The emulator reports boot completion before the package manager is always ready.
for _ in $(seq 1 30); do
  adb shell pm path android > /dev/null 2>&1 && break
  sleep 2
done
adb install -r -g "$apk"
adb logcat -c
adb shell am start -W -n "$component"
sleep 5
if ! adb shell dumpsys activity activities | grep -E "(mResumedActivity|topResumedActivity).*$package" ; then
  echo "::error::$component is not the resumed activity"
  adb shell dumpsys activity activities | grep -E "Resumed|mFocused" || true
  adb logcat -d -b crash || true
  exit 1
fi
if adb logcat -d -b crash | grep -q "$package"; then
  echo "::error::$package crashed"
  adb logcat -d -b crash
  exit 1
fi
echo "Smoke test passed: $component is resumed."
