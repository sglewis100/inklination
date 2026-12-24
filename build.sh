#!/bin/bash
# Builds the app and puts it in dist/. Needs JDK 17 and the Android SDK (ANDROID_HOME).
set -euo pipefail
cd "$(dirname "$0")"
./gradlew --console=plain assembleRelease
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "dist/inklination-$(cat VERSION).apk"
ls -l dist
