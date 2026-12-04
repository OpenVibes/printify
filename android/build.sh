#!/bin/bash
# Build Printify on the Mac.
#   ./build.sh test      unit tests
#   ./build.sh debug     debug APK
#   ./build.sh release   tests + signed release APK, copied to dist/ (default)
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -f local.properties ] || echo "sdk.dir=$ANDROID_HOME" > local.properties

# Prefer the local Gradle 8.11.1 (the wrapper's own download from GitHub is refused on this Mac).
GRADLE=./gradlew
[ -x "$HOME/.local/opt/gradle-8.11.1/bin/gradle" ] && GRADLE="$HOME/.local/opt/gradle-8.11.1/bin/gradle"

case "${1:-release}" in
  test)  "$GRADLE" testDebugUnitTest ;;
  debug) "$GRADLE" assembleDebug && ls -la app/build/outputs/apk/debug/*.apk ;;
  release)
    [ -f keystore/keystore.properties ] || { echo "No signing key. Run ./make-key.sh first." >&2; exit 1; }
    "$GRADLE" testDebugUnitTest assembleRelease
    ver=$(sed -n 's/.*versionName = "\(.*\)"/\1/p' app/build.gradle.kts)
    mkdir -p dist
    cp app/build/outputs/apk/release/app-release.apk "dist/Printify-$ver.apk"
    "$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --print-certs "dist/Printify-$ver.apk" | head -3
    ls -la "dist/Printify-$ver.apk"
    ;;
  *) echo "usage: $0 [test|debug|release]" >&2; exit 2 ;;
esac
