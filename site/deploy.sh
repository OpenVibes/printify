#!/bin/bash
# Publish the website (site/) with the web app (web/) at /web/ to the gh-pages branch.
# Builds the tree from what is committed on main, so commit first.
set -euo pipefail
cd "$(dirname "$0")/.."
REF="${1:-main}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
git archive "$REF" site | tar -x -C "$TMP"
mkdir -p "$TMP/site/web"
git archive "$REF" web | tar -x -C "$TMP/site/web" --strip-components=1
rm -f "$TMP/site/deploy.sh"
touch "$TMP/site/.nojekyll"
REMOTE="$(git remote get-url origin)"
cd "$TMP/site"
git init -q -b gh-pages
git add -A
git -c user.name="$(git -C "$OLDPWD" config user.name)" -c user.email="$(git -C "$OLDPWD" config user.email)" \
  commit -q -m "Website and web app from $(git -C "$OLDPWD" rev-parse --short "$REF")"
git push -q -f "$REMOTE" gh-pages
echo "Published to gh-pages."
