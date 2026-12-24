# Building Inklination

## How it fits together

- `app/` is the launcher: plain Kotlin and Android views, no other libraries. `Ui.kt` holds the theme, sizing and view
  builders; `Api.kt` the server client; `Screens.kt` home, library, search, adding books and apps; `Records.kt` history, notebook,
  requests and the screen, download and home settings; `More.kt` statistics,
  settings, color picker and server sign-in; `LockArt.kt` the lock screen pictures.
- `koreader-plugin/` is BookOrbit's own KOReader plugin, which syncs progress, highlights and reading time.
- `patch_koreader.py` puts both into a KOReader source tree and makes the few changes KOReader needs. It stops if
  KOReader's code no longer looks as expected.
- KOReader runs in its own process. When a book is closed the home screen comes forward and KOReader finishes syncing
  behind it.
- The app is built for Android 11 to 14 (`minSdk` 30, `targetSdk` 34). Android warns when an app targets a much older version.
- The orientation and keep-awake settings reach KOReader through `koreader/inklination_screen.txt`.
- BookOrbit marks some of its API as only for its official apps (`docs/APP_ATTESTATION.md` there). Inklination does not use it.
- Books and KOReader's data live in the app's own folder, `Android/data/org.inklination.launcher/files`. No storage
  permission is needed, but **uninstalling the app removes downloaded books**.
- The server password is never stored. The session's tokens are kept in private app storage. The KOReader plugin signs
  in with a login of its own, kept in `koreader/bookorbit_provision.lua`.
  When the account already has a KOReader login, the launcher takes its key from the ready-made plugin download that
  BookOrbit gives a signed-in account (`/koreader/plugin-package`), and asks for the password only if that fails.
  A password the launcher made or was given is kept in private storage, to show it for use on another device.

## Building

Developed against KOReader commit `92295af`. Needs KOReader's build tools, JDK 17, the Android SDK (platform 34,
build-tools 34.0.0) and NDK 23.2.8568313. The KOReader folder's path must have no spaces.

    git clone https://github.com/koreader/koreader && cd koreader
    git checkout 92295af && git submodule update --init --recursive
    git -C base apply /path/to/patches/koreader-base-macos.patch    # on a Mac only
    ./kodev build android-arm64
    /path/to/build.sh "$PWD" arm64

The finished app is written to `dist/`. The 32-bit version (`arm`) cannot be built on a Mac, because LuaJIT's 32-bit
build has to run a 32-bit program on the computer doing the building; use Linux with 32-bit support.

The app is signed with this computer's Android debug key (`~/.android/debug.keystore`). Keep that file: Android only
installs an update over an app signed with the same key.
