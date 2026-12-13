# Call Translate

Android app that shows live German → English subtitles for the **incoming** audio of phone calls and
WhatsApp calls. Everything runs on the phone: Vosk for speech recognition, ML Kit for translation.
Target device: Galaxy S23 (SM-S911B), Android 16, One UI.

## How it works

- `CallTranslateService` (accessibility service) watches the audio mode. MODE_IN_CALL means a phone
  call, MODE_IN_COMMUNICATION means WhatsApp. It shows an overlay bar, loads the Vosk model at call
  start and unloads it when the call ends.
- Normal apps get silence during calls, so the call audio comes from a **helper** (`helper/`). This is
  a Java jar that runs through `app_process` as the shell user (uid 2000), using the JemRec/scrcpy
  approach. It streams 16 kHz mono PCM over TCP **127.0.0.1:47123**.
- Socket auth: the helper sends a 32-byte nonce and the app answers with HMAC-SHA256(key, nonce).
  The key is never sent. It is stored in the app's `files/helper_key` and passed to the helper through
  the env (`CALLTRANSLATE_KEY`) or stdin. **Keep the socket authenticated.**
- Starting the helper without a PC: `AdbSelf` pairs once with Wireless debugging (libadb, SPAKE2,
  mDNS, entering the code through a notification in `PairingService`), then runs the helper over a
  local adb `exec:sh` stream. The app turns Wireless debugging on and off itself through
  `WRITE_SECURE_SETTINGS`, which it grants itself with `pm grant` over adb. This needs Wi-Fi only to
  start the helper. Translation works offline.
- Fallback with a PC: `./start-helper.sh` over USB.

## Build and test

```
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
./gradlew assembleDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- `preBuild` runs `helper/build-helper.sh`, which uses javac plus d8 against **android-36** and
  build-tools 36.0.0, and puts the jar into the app assets.
- The SDK path is in `local.properties`, which is not committed. AGP 8.3, Kotlin 1.9.20, minSdk 31,
  target 34, arm64-v8a only.
- Helper log on the phone: `adb shell cat /data/local/tmp/calltranslate-helper.log`

## Facts from device tests (not visible in the code)

- Audio sources that carry sound: a phone call uses `VOICE_DOWNLINK` 16k mono. WhatsApp uses the
  unprivileged audio-policy copy of USAGE_VOICE_COMMUNICATION (48k stereo). Every other source gave
  zeros. The privileged policy registration fails.
- Android's `InetAddress.getLoopbackAddress()` is `::1`. Always use the explicit `127.0.0.1`.
- Samsung Freecess freezes the idle app, and a frozen app misses the audio-mode callback. The
  `typeWindowStateChanged` events wake the app up. Not yet tested after a long idle period; the
  fallback would be a foreground service.
- `vosk-model-de-0.21` with `rescore/` and `rnnlm/` gets killed by lmkd (over 3 GB). The download
  code deletes both (about 0.8 GB left, loads in about 2 s).
- Every app update disables the accessibility service, and the user must re-enable it. The helper
  dies on reboot; the app restarts it on service connect or at call start.
- libadb: `connect()` returns false when already connected, so check `isConnected`. It needs the
  bundled Conscrypt 2.7 or newer.
- adb over USB sometimes drops on this phone. Toggling USB debugging fixes it.

## Rules

- Vendored code keeps its license files (`libadb/`, `helper/third_party/scrcpy/`,
  `helper/LICENSE-JemRec`). See `THIRD_PARTY_NOTICES.md` before distributing an APK: spake2-android
  is LGPL-3.0.
- Never write the helper key or adb keys to the PC's disk or into logs.
- `shortcut:` comments mark known limits on purpose.
