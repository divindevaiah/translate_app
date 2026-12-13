# Third-party code in the helper

- `third_party/scrcpy/`: `com.genymobile.scrcpy` classes as shipped in JemRec
  (https://github.com/jemcik/JemRec, commit 61c59f5eb7ed2f7398d2e0b2384d8baed411409c,
  `shellserver/src/com/genymobile`, plus the compile-only stub `shellserver/src/android/content/IContentProvider.java`), originally from scrcpy
  (https://github.com/Genymobile/scrcpy). Apache License 2.0, see `third_party/scrcpy/LICENSE`.
- `Helper.java`: the audio-policy copy (`registerPolicy`) is adapted from JemRec's
  `shellserver/probe/com/jemcik/jemrec/probe/VoipProbe.java`. Apache License 2.0, see `LICENSE-JemRec`.
