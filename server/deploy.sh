#!/bin/bash
# Sync the server to the PC, run the tests in the image, then (re)start it.
set -euo pipefail
cd "$(dirname "$0")/.."
HOST="${PRINTIFY_HOST:-pc}"
rsync -az --delete --exclude .git --exclude __pycache__ --exclude .env --exclude android/ ./ "$HOST:~/Desktop/printify/"
ssh "$HOST" 'cd ~/Desktop/printify/server && docker compose build -q && { docker run --rm -e PRINTIFY_NO_APP=1 printify-api python -m pytest -q -p no:cacheprovider > /tmp/printify-tests.log 2>&1; rc=$?; tail -1 /tmp/printify-tests.log; [ $rc -eq 0 ] || { echo "Tests failed, not restarting. See /tmp/printify-tests.log on the PC."; exit 1; }; } && docker compose up -d && sleep 3 && curl -s http://127.0.0.1:8810/api/v1/health; echo'
