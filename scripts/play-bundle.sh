#!/usr/bin/env bash
# Builds the app bundle (.aab) of the `play` build for Google Play and leaves it in build/google-play/.
# It is signed with the UPLOAD key of Google Play, never with the key of the GitHub releases: see docs/google-play.md.
#
#   UM_UPLOAD_KEYSTORE=<file.jks> UM_UPLOAD_PASS_FILE=<file with the password> scripts/play-bundle.sh
set -euo pipefail
cd "$(dirname "$0")/.."

: "${UM_UPLOAD_KEYSTORE:?set it to the keystore of the upload key}"
: "${UM_UPLOAD_PASS_FILE:?set it to the file that holds its password}"

version=$(grep '^appVersion=' gradle.properties | cut -d= -f2)
UM_KEYSTORE_FILE=$(realpath "$UM_UPLOAD_KEYSTORE")
UM_KEY_ALIAS=${UM_UPLOAD_ALIAS:-upload}
UM_KEYSTORE_PASSWORD=$(cat "$UM_UPLOAD_PASS_FILE")
UM_KEY_PASSWORD=$UM_KEYSTORE_PASSWORD
export UM_KEYSTORE_FILE UM_KEY_ALIAS UM_KEYSTORE_PASSWORD UM_KEY_PASSWORD

./gradlew --no-daemon :app:bundlePlayRelease

out=build/google-play/UltimateMaps-$version-play.aab
mkdir -p build/google-play
cp app/build/outputs/bundle/playRelease/app-play-release.aab "$out"
# An unsigned bundle is refused by Play only after the whole upload: find out here.
jarsigner -verify "$out" | grep -q '^jar verified' || { echo "The bundle is not signed" >&2; exit 1; }
ls -l "$out"
