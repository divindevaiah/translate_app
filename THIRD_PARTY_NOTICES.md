# Third-party code

- `libadb/`: libadb-android 3.1.1 (https://github.com/MuntashirAkon/libadb-android), as patched and
  vendored by JemRec (https://github.com/jemcik/JemRec, commit 61c59f5, `libadb/`, patches in
  `libadb/PATCHES.md`). Dual GPL-3.0-or-later OR Apache-2.0, used here under Apache-2.0. Some files also
  carry BSD-3-Clause (Cameron Gutman, Sam Palmer) and MIT (Google, PRNGFixes) terms. Texts in
  `libadb/COPYING` and `libadb/LICENSES/`.
- `helper/`: see `helper/NOTICE.md` (scrcpy classes and code adapted from JemRec, Apache-2.0).
- `app/.../AdbSelf.kt`: adb identity and shell handling adapted from JemRec (`AdbIdentity.kt`,
  `AdbTransport.kt`), Apache-2.0.
- Maven dependencies: spake2-android 2.2.1 (LGPL-3.0, includes native code), Bouncy Castle (MIT),
  Conscrypt (Apache-2.0), Vosk (Apache-2.0), ML Kit Translate (Google ML Kit terms).

Before distributing the app, ship these license texts with it (LGPL-3.0 and GPL-3.0 texts for spake2-android).
