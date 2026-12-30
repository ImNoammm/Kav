#!/usr/bin/env bash
# Builds Kav from the code of a release you downloaded and compares the two, file by file.
#
#   tools/android_toolchain.sh         # once: the JDK and the Android SDK, into ~/Android
#   tools/rebuild.sh kav-6.0.apk
#
# For releases from 6.0 on. Needs git and python3.
set -euo pipefail

apk=$(realpath "${1:?usage: tools/rebuild.sh kav-6.0.apk}")
version=$(basename "$apk" | sed -nE 's/^kav-([0-9]+(\.[0-9]+)+).*/\1/p')
[ -n "$version" ] || { echo "The file's name has no version in it: name it kav-6.0.apk, as it was." >&2; exit 1; }
cd "$(dirname "$0")/.."

code=$(mktemp -d)
trap 'rm -rf "$code"' EXIT
git archive "v$version" | tar -x -C "$code"
KAV_LIVE_KEY='' "$code/tools/android_build.sh" --no-build-cache -PkavUnsigned :app:assembleRelease

echo
if python3 tools/compare_apks.py "$apk" "$code/android/app/build/outputs/apk/release/app-release-unsigned.apk" --rebuild; then
  echo "The APK you downloaded is what the code of v$version builds."
else
  echo "The APK you downloaded is not what the code of v$version built here." >&2
  # F-Droid's docs know this one: https://f-droid.org/en/docs/Reproducible_Builds/
  echo "Only assets/dexopt/baseline.prof? Android's build tools make it differently now and then: run this again." >&2
  echo "Anything else, or the same again: please open an issue with the lines above." >&2
  exit 1
fi
