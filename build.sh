#!/bin/bash
# Builds the launcher with KOReader inside it.
#   build.sh KOREADER_DIR [arm64|arm]
# KOREADER_DIR is a KOReader checkout with its submodules, in a path without spaces, already
# compiled once for the same target with "./kodev build android-arm64". See README.md.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
ko="${1:?usage: build.sh KOREADER_DIR [arm64|arm]}"
arch="${2:-arm64}"
version="$(cat "$here/VERSION")"
IFS=. read -r a b c <<<"$version"
python3 "$here/patch_koreader.py" "$ko"
cd "$ko"
# Packing KOReader's archive needs more memory than Gradle takes by default.
export GRADLE_FLAGS="${GRADLE_FLAGS:---console=plain} -Dorg.gradle.jvmargs=-Xmx3g"
make TARGET="android-$arch" ANDROID_FLAVOR=Fdroid ANDROID_VERSION=$((a * 10000 + b * 100 + c)) ANDROID_NAME="$version" update-apk
mkdir -p "$here/dist"
cp "koreader-android-$arch-$version.apk" "$here/dist/inklination-$version-$arch.apk"
ls -l "$here/dist"
