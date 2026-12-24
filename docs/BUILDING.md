# Building Inklination

## How it fits together

- `app/java/` is plain Kotlin and Android views. `Ui.kt` holds the theme, sizing and view builders; `Api.kt` the server
  client; `Screens.kt` home, library, search, adding books and apps; `Records.kt` history, notebook, requests and the screen,
  download and home settings; `More.kt` statistics, settings, color picker and server sign-in; `LockArt.kt` the sleep
  screen pictures, which go to `Pictures/Inklination/sleep.png` for the tablet's own settings, and `Asleep.kt` an optional
  screen that shows them when the tablet wakes.
- `Reader.kt` is the reader: it opens books, turns pages, keeps your place and draws the status bars. `Panels.kt` is
  everything that opens over a page. `Look.kt` holds text settings, colors and fonts, and `Dict.kt` the dictionaries.
- EPUB, MOBI, AZW3, FB2 and TXT are laid out by `app/assets/reader/` in Android's WebView: `reader.js` talks to the app,
  `text.js` makes chapters of plain text, and `foliate/` is BookOrbit's copy of foliate-js. The page can load nothing
  from the network; the app answers all of its requests.
- `Paper.kt` shows PDF, through MuPDF, and CBZ.
- `Journal.kt` keeps each book's place, highlights, bookmarks and reading time on the tablet and exchanges them with
  BookOrbit. Changes made without a connection wait there.
- The app is built for Android 11 to 14 (`minSdk` 30, `targetSdk` 34). Android warns when an app targets a much older version.
- BookOrbit marks some of its API as only for its official apps (`docs/APP_ATTESTATION.md` there). Inklination does not use it.
- Books live in the app's own folder, `Android/data/org.inklination.launcher/files`. No storage permission is needed, but
  **uninstalling the app removes downloaded books**.
- The server password is never stored. The session's tokens are kept in private app storage.

## Building

Needs JDK 17 and the Android SDK (platform 34, build-tools 34.0.0), with `ANDROID_HOME` set. Then:

    ./build.sh

The finished app is written to `dist/`. It holds MuPDF 1.28.5 (`com.artifex.mupdf:fitz`, from maven.ghostscript.com) for
64-bit and 32-bit ARM. Its source is at https://mupdf.com/releases.

The app is signed with this computer's Android debug key (`~/.android/debug.keystore`). Keep that file: Android only
installs an update over an app signed with the same key.
