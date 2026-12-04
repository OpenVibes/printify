#!/bin/bash
# Copies the newest release APK into the Printify server's data volume, so phones can
# download it from http://<server>:8810/ (the newest Printify-*.apk is served).
set -euo pipefail
cd "$(dirname "$0")"
apk=$(ls -t dist/Printify-*.apk | head -1)
HOST="${PRINTIFY_HOST:-pc}"
scp -q "$apk" "$HOST:/tmp/$(basename "$apk")"
ssh "$HOST" "docker exec printify-api-1 mkdir -p /data/apk && docker cp /tmp/$(basename "$apk") printify-api-1:/data/apk/ && rm /tmp/$(basename "$apk") && docker exec printify-api-1 ls /data/apk"
