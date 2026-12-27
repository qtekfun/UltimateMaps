#!/usr/bin/env bash
#
# Checks out third_party/comaps and the nested submodules the build needs, without their history. It tries again when a server
# fails. What is already here is not downloaded twice, but the versions are always the pinned ones: a part that changed is
# downloaded, and without it the script fails instead of going on with the old one.
#
# Usage: scripts/comaps-fetch.sh      (COMAPS_FETCH_TRIES and COMAPS_FETCH_WAIT, in seconds, change the 6 tries and the 20 s)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
C="$ROOT/third_party/comaps"
TRIES="${COMAPS_FETCH_TRIES:-6}"
WAIT="${COMAPS_FETCH_WAIT:-20}"
# Without glfw, imgui, freetype, harfbuzz, vulkan, googletest...
NEEDED=(
  3party/boost 3party/expat 3party/jansson/jansson 3party/pugixml/pugixml 3party/protobuf/protobuf
  3party/icu/icu 3party/glm 3party/fast_double_parser 3party/utfcpp 3party/glaze 3party/just_gtfs
  3party/fast_obj 3party/gflags tools/kothic tools/osmctools
)

# update <repository> <submodule>
update() {
  local n
  for n in $(seq "$TRIES"); do
    git -C "$1" submodule --quiet sync -- "$2" # a part may have moved to another server
    git -C "$1" submodule update --init --recursive --depth 1 -- "$2" && return 0
    [ "$n" = "$TRIES" ] || { echo "$2: try $n of $TRIES failed" >&2; sleep $((n * WAIT)); }
  done
  echo "ERROR: could not download $2" >&2
  return 1
}

# Not recursive: only the needed ones are wanted. An existing checkout is left as it is, with its patches.
if [ ! -f "$C/CMakeLists.txt" ]; then
  for n in $(seq "$TRIES"); do
    git -C "$ROOT" submodule update --init --depth 1 -- third_party/comaps && break
    [ "$n" != "$TRIES" ] || { echo "ERROR: could not download third_party/comaps" >&2; exit 1; }
    echo "third_party/comaps: try $n of $TRIES failed" >&2
    sleep $((n * WAIT))
  done
fi

# One that fails does not stop the others, so that a later run has less left to download.
failed=0
for s in "${NEEDED[@]}"; do update "$C" "$s" || failed=1; done
exit "$failed"
