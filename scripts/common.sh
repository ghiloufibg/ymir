# Shared by the build-*.sh scripts, which run inside the toolchain container.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
. "$root/scripts/versions.sh"
fixtures=$root/fixtures
work=${YMIR_WORK:-$fixtures/work}
mkdir -p "$work"
jobs=$(nproc)

checkout() { # url commit-or-tag directory
  [ -d "$work/$3/.git" ] && return
  git init -q "$work/$3"
  git -C "$work/$3" fetch -q --depth 1 "$1" "$2"
  git -C "$work/$3" checkout -q FETCH_HEAD
  git -C "$work/$3" submodule -q update --init --depth 1
}

unpack() { # url sha256 directory
  [ -f "$work/$3/.unpacked" ] && return
  curl -fsSL --retry 6 --retry-max-time 600 "$1" -o "$work/$3.archive"
  echo "$2  $work/$3.archive" | sha256sum -c --quiet
  mkdir -p "$work/$3"
  tar xf "$work/$3.archive" -C "$work/$3" --strip-components=1
  touch "$work/$3/.unpacked"
}
