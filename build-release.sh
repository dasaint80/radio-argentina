#!/usr/bin/env bash
# Builds a release APK signed with the Radio Argentina release key.
#
# The key is NOT in this repo. By default it is read from E:/Android/signing:
#   radioargentina-release.jks   the keystore (alias "radioargentina")
#   password.txt                 its password (store and key share it)
# Override with SIGNING_DIR=/path/to/folder. Without the key the build fails
# instead of quietly signing with the debug key.
#
# Output: out/RadioArgentina-<versionName>.apk
set -euo pipefail
cd "$(dirname "$0")"

ANDROID_ROOT="${ANDROID_ROOT:-E:/Android}"
SIGNING_DIR="${SIGNING_DIR:-$ANDROID_ROOT/signing}"
KEYSTORE="$SIGNING_DIR/radioargentina-release.jks"
PASSFILE="$SIGNING_DIR/password.txt"
[ -f "$KEYSTORE" ] || { echo "Missing keystore: $KEYSTORE" >&2; exit 1; }
[ -f "$PASSFILE" ] || { echo "Missing password file: $PASSFILE" >&2; exit 1; }

export JAVA_HOME="${JAVA_HOME:-$ANDROID_ROOT/jdk17}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ANDROID_ROOT/gradle-home}"
# Windows: Java's internal sockets fail in some sandboxed temp folders.
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:--Djdk.net.unixdomain.tmpdir=$ANDROID_ROOT/tmp}"
mkdir -p "$ANDROID_ROOT/tmp"

export ANDROID_KEYSTORE_FILE="$KEYSTORE"
ANDROID_KEYSTORE_PASSWORD="$(tr -d '\r\n' < "$PASSFILE")"
export ANDROID_KEYSTORE_PASSWORD
export ANDROID_KEY_ALIAS=radioargentina
export REQUIRE_RELEASE_KEY=1

"$ANDROID_ROOT/gradle-8.11.1/bin/gradle" assembleRelease lintRelease --console=plain

VERSION="$(grep -m1 'versionName = ' app/build.gradle.kts | sed -E 's/.*"(.*)".*/\1/')"
mkdir -p out
cp app/build/outputs/apk/release/app-release.apk "out/RadioArgentina-$VERSION.apk"
echo "Built out/RadioArgentina-$VERSION.apk"
