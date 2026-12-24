<p align="center"><img src="docs/images/icon.png" width="112" alt=""></p>
<h1 align="center">Inklination</h1>
<p align="center"><b>Turn an Android e-ink tablet into a reader for your own BookOrbit library.</b></p>
<p align="center">
  <a href="https://github.com/sglewis100/inklination/releases/latest">Download</a> ·
  <a href="#getting-started">Getting started</a> ·
  <a href="docs/BUILDING.md">Build it yourself</a>
</p>

![The home screen, an open book and the library](docs/images/hero.png)

Inklination is a home screen for e-ink tablets. Press Home and you see the book you are reading, how far in you are and
what comes next, all from your own [BookOrbit](https://github.com/bookorbit/bookorbit) server. Tap once and the book
opens in [KOReader](https://github.com/koreader/koreader), which is built in, so there is nothing else to install.

It is made for e-ink: high contrast, large buttons, pages instead of scrolling, and no animations.

> **This is an early release.** It has been tested on virtual tablets running Android 14 and Android 11, and has had
> little use on real e-ink screens. If you try it, please [say how it went](https://github.com/sglewis100/inklination/issues).

## What it does

### A home screen you page through

The first page has your current book, today's figures and what is up next. The pages after it hold the rest: your
reading, recently added, want to read, next in series, something to discover, passages from your highlights, and the
shelves you pin. Choose which sections you see, and their order, in Settings.

### Your whole library, on the tablet

Browse by series, author, library, collection or SmartScope, see what is new, or pick something at random. Filter by
unread, finished or on device, sort 22 ways, and search everything. Download books to read offline, or send book files
from the tablet to your server.

![The library, and the ways to browse it](docs/images/library.png)

### Your history, notebook and requests

Look back at what you have read, reread your highlights and notes, and ask for books your library does not have yet. A
book's page shows its community ratings.

![Reading history, and the notebook](docs/images/records.png)

### Reading that stays in sync

KOReader's full reader is included, with its fonts, layout and dictionary options. Progress, highlights and reading time go
back to BookOrbit when you close a book, so you can carry on from the same page on another device.

### Statistics worth looking at

See the time you read today, your streak, a calendar of reading days and the times of day you read most.

![Reading statistics, and a book's page](docs/images/stats.png)

### Color or black and white

There is a style for color e-ink and one for black and white. Layouts are designed for panels from 4.3 to 13.3 inches.

![Home and library in black and white](docs/images/bw.png)

### Make it yours

Choose the display font or add your own TTF, pick a button color or mix one, and put a pattern or picture behind
every screen.

![A customized home screen, and the settings](docs/images/custom.png)

Lock the orientation, keep the screen on, and decide whether books may be downloaded or uploaded over mobile data. Books
can download by themselves when you open them, and leave the tablet once you have finished them.

### A lock screen for readers

Show your reading statistics, the cover of your current book or a picture of your own.

![Lock screens with statistics and a book cover](docs/images/lock.png)

<sub>Screenshots are from a virtual tablet with a sample library of public-domain books.</sub>

## What you need

- An Android tablet with a 64-bit ARM processor and Android 11 or newer. There is no 32-bit download yet.
- A [BookOrbit](https://github.com/bookorbit/bookorbit) server the tablet can reach, and an account on it. Inklination
  was written against BookOrbit 3.13.

## Getting started

1. Download the `.apk` file from the [latest release](https://github.com/sglewis100/inklination/releases/latest) and open
   it on the tablet. Android may ask you to allow installs from your browser or file manager.
2. Open Inklination, tap **Connect to a server**, and sign in with your BookOrbit password or an API key.
3. To make it your home screen, go to **Settings, Home app** and choose Inklination. You can change back there at any time.

## Good to know

- **Uninstalling removes downloaded books.** They live in the app's own folder. Your library on the server is not touched.
- **Your password is not stored.** The app keeps the session's tokens in private storage, and connects
  KOReader's syncing for you, using your account's KOReader login or making one.
- **Some of BookOrbit stays in BookOrbit.** It keeps a few features, such as the reading journal, for its official apps.
  The notebook here has your highlights and their notes. Requests need an account that is allowed to make them.
- **It asks for no storage permission**, and has no ads or tracking.

## License

Inklination is free software under the GNU AGPL, version 3, in [LICENSE](LICENSE). Anyone given the app is
entitled to its full source: this repository, plus KOReader at the commit named in [docs/BUILDING.md](docs/BUILDING.md).

- **BookOrbit**, whose KOReader plugin is in `koreader-plugin/`: Powered by [BookOrbit](https://github.com/bookorbit/bookorbit).
  Copyright (C) 2025-2026 neon. Additional copyright is held by the respective BookOrbit contributors. Licensed under
  the AGPL, version 3 only, with the additional terms in `koreader-plugin/ADDITIONAL_TERMS.md`.
  This is a modified version of BookOrbit and is not an official BookOrbit release. The copy here is as published at
  BookOrbit commit `4bd897d`; `patch_koreader.py` changes how it signs in and updates (23 December 2026).
- **KOReader** is not included here. It is downloaded when building, under the AGPL, version 3, and changed by
  `patch_koreader.py` and, on a Mac, `patches/koreader-base-macos.patch` (23 December 2026).
- **Noto Sans and Noto Serif** in `app/assets/fonts/`: Copyright 2015 Google Inc., SIL Open Font License 1.1, in
  `OFL.txt`.
