#!/usr/bin/env bash
# Starts the call-audio helper on the phone as the shell user (needs USB debugging).
# Run it again after every phone restart. Makes a new random key each time; the key is never stored on the PC.
set -euo pipefail
cd "$(dirname "$0")"
JAR=helper/build/helper.jar
[ -f "$JAR" ] || helper/build-helper.sh
KEY=$(od -An -tx1 -N32 /dev/urandom | tr -d ' \n')

adb push -q "$JAR" /data/local/tmp/calltranslate-helper.jar
adb shell pkill -f dev.calltranslate.helper.Helper || true
# Key goes over stdin, so it never shows up in a process list. run-as only works on debug builds of the app.
echo "$KEY" | adb shell "umask 077; cat > /data/local/tmp/calltranslate.key"
echo "$KEY" | adb shell "run-as dev.calltranslate sh -c 'umask 077; cat > files/helper_key'"
adb shell "CLASSPATH=/data/local/tmp/calltranslate-helper.jar setsid nohup app_process / dev.calltranslate.helper.Helper /data/local/tmp/calltranslate.key </dev/null >/data/local/tmp/calltranslate-helper.log 2>&1 &"
sleep 2
adb shell cat /data/local/tmp/calltranslate-helper.log
