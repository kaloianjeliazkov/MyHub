#!/bin/bash
# Builds a signed MyHub APK in the Vercel sandbox and publishes it to the Blob store.
# Needs: /vercel/keys/myhub.jks + /vercel/keys/password, and BLOB_READ_WRITE_TOKEN in the environment.
set -euo pipefail
KEYS=/vercel/keys
export JAVA_HOME=/vercel/jdk PATH=/vercel/jdk/bin:$PATH
cd "$(dirname "$0")/.."
N=$(( $(cat $KEYS/build-number 2>/dev/null || echo 0) + 1 ))
export MYHUB_BUILD=$N MYHUB_KEYSTORE=$KEYS/myhub.jks MYHUB_KEY_ALIAS=myhub MYHUB_KEY_PASSWORD="$(cat $KEYS/password)"
./ci-build.sh
APK=app/build/outputs/apk/debug/app-debug.apk
"$(ls -d /vercel/android-sdk/build-tools/*/ | sort -V | tail -1)apksigner" verify --print-certs "$APK" | head -2
if [ ! -d /vercel/tools/node_modules/@vercel/blob ]; then
  mkdir -p /vercel/tools && (cd /vercel/tools && npm init -y >/dev/null && npm install --silent @vercel/blob >/dev/null)
fi
cp tools/upload.mjs /vercel/tools/upload.mjs
node /vercel/tools/upload.mjs "$PWD/$APK" "1.$((100 + N))"
echo $N > $KEYS/build-number
echo "RELEASED 1.$((100 + N))"
