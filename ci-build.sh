#!/bin/bash
# Builds MyHub in a plain Linux box (Vercel Sandbox): installs JDK 17 + Android SDK on first run.
set -euo pipefail
ROOT=/vercel
export JAVA_HOME=$ROOT/jdk ANDROID_HOME=$ROOT/android-sdk
export PATH=$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
if [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo ">> JDK 17"
  mkdir -p "$JAVA_HOME"
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse" -o /tmp/jdk.tgz
  tar xzf /tmp/jdk.tgz -C "$JAVA_HOME" --strip-components=1 && rm /tmp/jdk.tgz
fi
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo ">> Android command-line tools"
  mkdir -p "$ANDROID_HOME/cmdline-tools/tmp"
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o /tmp/clt.zip
  (cd "$ANDROID_HOME/cmdline-tools/tmp" && jar xf /tmp/clt.zip) && rm /tmp/clt.zip
  mv "$ANDROID_HOME/cmdline-tools/tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  chmod +x "$ANDROID_HOME/cmdline-tools/latest/bin/"*
fi
yes | sdkmanager --licenses > /dev/null 2>&1 || true
sdkmanager "platforms;android-35" "build-tools;35.0.0" > /dev/null
cd "$(dirname "$0")"
echo "sdk.dir=$ANDROID_HOME" > local.properties
chmod +x gradlew
echo ">> Gradle build"
./gradlew --no-daemon -q assembleDebug
ls -la app/build/outputs/apk/debug/
