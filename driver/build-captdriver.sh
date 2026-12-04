#!/bin/bash
# Build the open-source CAPT driver (captdriver, GPL-3) for the Canon LBP2900 / LBP3000.
# The build runs in a Docker container that matches this machine's Ubuntu release, so the
# filter links against the same CUPS libraries. Nothing is installed; see install-lbp2900.sh.
#
#   ./build-captdriver.sh [dir]      (default: ~/.local/src/captdriver)
set -euo pipefail

DIR="${1:-$HOME/.local/src/captdriver}"
REPO="https://github.com/mounaiban/captdriver.git"
COMMIT="62719249ac34633338be54bc74beddd0e7003d38" # tested with Printify

IMAGE="ubuntu:latest"
if [ -r /etc/os-release ]; then
  . /etc/os-release
  [ "${ID:-}" = ubuntu ] && IMAGE="ubuntu:${VERSION_ID}"
  [ "${ID:-}" = debian ] && IMAGE="debian:${VERSION_ID}"
fi

if [ ! -d "$DIR/.git" ]; then
  git clone -q "$REPO" "$DIR"
fi
git -C "$DIR" fetch -q origin
git -C "$DIR" checkout -q "$COMMIT"

echo "Building captdriver in $IMAGE ..."
docker run --rm -v "$DIR":/src -w /src "$IMAGE" bash -c "
  set -e
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq >/dev/null
  apt-get install -y -qq build-essential autoconf automake libcups2-dev libcupsimage2-dev cups-ppdc >/dev/null
  aclocal && autoconf && automake --add-missing >/dev/null 2>&1
  ./configure -q && make -s && make ppd >/dev/null
  chown -R $(id -u):$(id -g) /src
"
cp "$(dirname "$0")/install-lbp2900.sh" "$DIR/"
ls -la "$DIR/src/rastertocapt" "$DIR/ppd/"
echo
echo "Built. Plug in and switch on the printer, then run:"
echo "  sudo $DIR/install-lbp2900.sh"
