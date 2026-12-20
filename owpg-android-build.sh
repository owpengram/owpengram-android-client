#!/bin/bash
# OwpenGram Android build on a Linux build machine (Docker, repo Dockerfile).
# Usage: OWPENGRAM_BUILD=0 BUILD_TYPE=release ./owpg-android-build.sh
#   OWPENGRAM_BUILD    release number N or N.M, as in tag ON / ON.M (0 = dev build, update check off)
#   BUILD_TYPE=release -> :TMessagesProj_AppStandalone:assembleAfatStandalone (signed)
#   BUILD_TYPE=debug   -> :TMessagesProj_AppStandalone:assembleAfatDebug
# Secrets stay outside the repo, on the build machine (override the paths with env vars):
#   OWPG_API_CREDENTIALS  (default ~/.owpg-secrets/api_credentials.sh)  TDESKTOP_API_ID / TDESKTOP_API_HASH
#   OWPG_GRADLE_HOME      (default ~/.gradle-owpg)  gradle.properties with the RELEASE_* signing values
#   TMessagesProj/config/release.keystore (gitignored)
#   OWPG_NDK_DIR          (default ~/.owpg-ndk/28.2.13676358)  NDK mounted into the container
set -u
REPO=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
OWPENGRAM_BUILD=${OWPENGRAM_BUILD:-0}
BUILD_TYPE=${BUILD_TYPE:-release}
IMAGE=${OWPG_ANDROID_IMAGE:-owpengram-android-builder}
API_CREDENTIALS=${OWPG_API_CREDENTIALS:-$HOME/.owpg-secrets/api_credentials.sh}
GRADLE_HOME=${OWPG_GRADLE_HOME:-$HOME/.gradle-owpg}
NDK_DIR=${OWPG_NDK_DIR:-$HOME/.owpg-ndk/28.2.13676358}

echo ">> $(date) OwpenGram Android build, release number $OWPENGRAM_BUILD, type $BUILD_TYPE"
cd "$REPO" || { echo "EXIT 1 no repo"; exit 1; }
echo ">> commit $(git rev-parse --short HEAD) on $(git rev-parse --abbrev-ref HEAD)"

[[ "$OWPENGRAM_BUILD" =~ ^[0-9]+(\.[0-9]+)?$ ]] || { echo "EXIT 1 bad OWPENGRAM_BUILD"; exit 1; }
if [ "$BUILD_TYPE" = release ]; then
  TASK=":TMessagesProj_AppStandalone:assembleAfatStandalone"; APKDIR=standalone
  [ -f TMessagesProj/config/release.keystore ] || { echo "EXIT 1 missing release.keystore"; exit 1; }
  grep -q '^RELEASE_STORE_PASSWORD=' "$GRADLE_HOME/gradle.properties" || { echo "EXIT 1 missing signing values"; exit 1; }
else
  TASK=":TMessagesProj_AppStandalone:assembleAfatDebug"; APKDIR=debug
fi

# API credentials -> BuildVars.java for the duration of the build only
# shellcheck source=/dev/null
source "$API_CREDENTIALS" || { echo "EXIT 1 no api credentials"; exit 1; }
BV=TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java
# The repo keeps placeholder credentials; restore them when the script exits so the
# real api_id/api_hash never stay in the working tree (and never get committed).
BV_ORIG=$(mktemp)
cp "$BV" "$BV_ORIG"
trap 'cp "$BV_ORIG" "$REPO/$BV"; rm -f "$BV_ORIG"' EXIT
sed -i -E "s/public static int APP_ID = [0-9]+;/public static int APP_ID = ${TDESKTOP_API_ID};/; s/public static String APP_HASH = \"[^\"]*\";/public static String APP_HASH = \"${TDESKTOP_API_HASH}\";/" "$BV"
echo ">> API credentials patched (id ${TDESKTOP_API_ID:0:2}...)"

git submodule update --init --recursive --quiet || { echo "EXIT 1 submodules"; exit 1; }

echo ">> docker image $IMAGE"
docker build -q -t "$IMAGE" . || { echo "EXIT 1 docker build"; exit 1; }

echo ">> gradle $TASK"
docker run --rm \
  -v "$REPO":/home/source \
  -v "$GRADLE_HOME":/gradle-home \
  -v "$NDK_DIR":/usr/local/android-sdk-linux/ndk/28.2.13676358 \
  -e GRADLE_USER_HOME=/gradle-home \
  -w /home/source \
  "$IMAGE" bash -c "./gradlew --no-daemon $TASK -POWPENGRAM_BUILD=$OWPENGRAM_BUILD --stacktrace; rc=\$?; chown -R $(id -u):$(id -g) /home/source /gradle-home; exit \$rc"
RC=$?

APK=TMessagesProj_AppStandalone/build/outputs/apk/afat/$APKDIR/app.apk
if [ $RC -eq 0 ] && [ -f "$APK" ]; then
  echo ">> APK: $REPO/$APK ($(du -h "$APK" | cut -f1))"
fi
echo "EXIT $RC $(date)"
exit $RC
