#!/usr/bin/env bash
# One-time Android SDK setup on dev-box (arm64 Linux). Run it yourself: it shows
# Google's SDK licence terms, and only you can accept them.
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
# cmdline-tools 21.0: the last release whose sdkmanager is pure Java. Newer ones hand
# off to a native "android" binary that Google builds only for x86-64.
ZIP=commandlinetools-linux-15641748_latest.zip

# Replace a newer install that ships that x86-only binary.
if [ -e "$SDK/cmdline-tools/latest/bin/android" ]; then rm -rf "$SDK/cmdline-tools/latest"; fi

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$SDK/cmdline-tools"
  tmp=$(mktemp -d)
  curl -fL "https://dl.google.com/android/repository/$ZIP" -o "$tmp/$ZIP"
  unzip -q "$tmp/$ZIP" -d "$tmp"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi

SDKM="$SDK/cmdline-tools/latest/bin/sdkmanager"

# Read and answer each licence yourself.
"$SDKM" --sdk_root="$SDK" --licenses

"$SDKM" --sdk_root="$SDK" "platforms;android-37.0" "build-tools;37.0.0"

echo
echo "Done. SDK is at $SDK"
