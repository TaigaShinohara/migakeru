#!/bin/bash
# Migakeru build helper for this VM (same conventions as Scriptlet / MochiMori,
# see AGENTS.md "Android build in this VM"): local mirror + IPv4 + in-process
# Gradle 8.14.6 and Android SDK 36.
set -e
cd "$(dirname "$0")"
export MIGAKERU_LOCAL_MIRROR=1
export JAVA_HOME=~/workspace/tools/jdk21
export ANDROID_HOME=~/workspace/tools/android-sdk
# Project-local Gradle home: the shared tools/gradle-home locks collide with
# other apps' concurrent builds (v0.2.0 build, 2026-11-19). Dependencies still
# resolve through the shared local mirror, so a local home costs one warm-up.
export GRADLE_USER_HOME=~/workspace/migakeru/.local/gradle-home
export GRADLE_OPTS="-Xmx1024m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true"
gradle_bin="${MIGAKERU_GRADLE_BIN:-$HOME/workspace/tools/gradle-8.14.6/bin/gradle}"
if ! curl -s -o /dev/null --max-time 3 http://127.0.0.1:18080/central/; then
  (cd ~/workspace/tools && nohup python3 mirror.py > /tmp/mirror.log 2>&1 &)
  sleep 1
fi
# Build serialization rule (user decision 2026-11-23, AGENTS.md): only one
# Gradle/Flutter build at a time across ALL projects on this VM, via the
# shared flock wrapper (waits up to 3600s).
exec ~/workspace/tools/with-build-lock.sh \
  "$gradle_bin" "$@" \
  -Dorg.gradle.daemon=false -Pkotlin.compiler.execution.strategy=in-process --max-workers=1
