#!/bin/bash
# Creates the release signing key in keystore/ (once). Keep a backup: every future update
# of the app must be signed with this same key, or Android will refuse to install it over the old one.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"

mkdir -p keystore
chmod 700 keystore
if [ -f keystore/release.jks ]; then
  echo "keystore/release.jks already exists; not overwriting it." >&2
  exit 1
fi

KS_PASS=$(openssl rand -base64 32 | tr -dc 'A-Za-z0-9' | head -c 32)
export KS_PASS
"$JAVA_HOME/bin/keytool" -genkeypair -v \
  -keystore keystore/release.jks -storetype PKCS12 \
  -alias printify -keyalg RSA -keysize 4096 -validity 36500 \
  -dname "CN=Printify" \
  -storepass:env KS_PASS -keypass:env KS_PASS >/dev/null 2>&1

umask 077
cat > keystore/keystore.properties <<EOF
storeFile=keystore/release.jks
storePassword=$KS_PASS
keyAlias=printify
keyPassword=$KS_PASS
EOF
chmod 600 keystore/release.jks keystore/keystore.properties
echo "Created keystore/release.jks and keystore/keystore.properties"
"$JAVA_HOME/bin/keytool" -list -keystore keystore/release.jks -storepass:env KS_PASS | grep -E "fingerprint|printify"
