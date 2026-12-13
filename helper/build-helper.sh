#!/usr/bin/env bash
# Builds helper/build/helper.jar, run on the phone with app_process as the shell user.
set -euo pipefail
SDK="${ANDROID_HOME:?set ANDROID_HOME}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="$HERE/build"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/gen/com/genymobile/scrcpy"
cat > "$OUT/gen/com/genymobile/scrcpy/BuildConfig.java" <<'JAVA'
package com.genymobile.scrcpy;

public final class BuildConfig {
    public static final boolean DEBUG = false;

    private BuildConfig() {
    }
}
JAVA
find "$HERE/src" "$HERE/third_party" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -nowarn --release 17 -encoding UTF-8 \
    -cp "$SDK/platforms/android-36/android.jar" -d "$OUT/classes" @"$OUT/sources.txt"
(cd "$OUT/classes" && find . -name '*.class' > ../classes.txt)
(cd "$OUT/classes" && "$SDK/build-tools/36.0.0/d8" --min-api 31 --output "$OUT/helper.jar" @../classes.txt)
mkdir -p "$OUT/assets" && cp "$OUT/helper.jar" "$OUT/assets/helper.jar" # packed into the app for self-start
echo "built $OUT/helper.jar"
