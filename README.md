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
opens in Inklination's own reader, so there is nothing else to install.

It is made for e-ink: high contrast, large buttons, pages instead of scrolling, and no animations.

> **This is an early release.** It is used on a Bigme B6 with Android 14, and has had little use on
> other tablets. If you try it, please [say how it went](https://github.com/sglewis100/inklination/issues).

## What it does

### A home screen you page through

The first page has your current book, today's figures and what is up next. The pages after it hold the rest: your
reading, recently added, want to read, next in series, something to discover, passages from your highlights, and the
shelves you pin. Choose which sections you see, and their order, in Settings.

### Your whole library, on the tablet

Browse by series, author, library, collection or SmartScope, see what is new, or pick something at random. Filter by
unread, finished or on device, sort 22 ways, and search everything. Download books to read offline, or send book files
from the tablet to your server.

### Books from other catalogs

Add OPDS catalogs, such as Project Gutenberg or your own Calibre server, and pick books from them. Each book is first
added to a library in BookOrbit and then downloaded from there, so your place, highlights and reading time are tracked
like those of any other book. Books you already have are marked. This needs a BookOrbit account that may upload to the
library. OPDS 2 catalogs and books that must be bought or borrowed are not supported.

![The library, and the ways to browse it](docs/images/library.png)

### Your history, notebook and requests

Look back at what you have read, reread your highlights and notes, and ask for books your library does not have yet. A
book's page shows its community ratings.

![Reading history, and the notebook](docs/images/records.png)

### A reader made for e-ink

Opens EPUB, Kindle (MOBI, AZW3), FB2, PDF, CBZ and TXT. Books with copy protection cannot be opened.

- **Mark what matters.** Highlight, underline, squiggly underline or strike out in BookOrbit's ten colors, and add notes.
  On black-and-white screens a small letter shows which color is which.
- **Look words up** in StarDict dictionaries you add, without a connection, or online if you allow it.
- **Set it your way.** Font, size, weight, spacing, hyphenation and all four margins, for every book or just one. Use the
  fonts on your BookOrbit server, those on the tablet, or font files of your own.
- **Status bars you fill yourself**, top and bottom, with 24 things to choose from, such as time left in the chapter.
- **Find your way** with contents, bookmarks, search, footnotes that open over the page, and a way back after every link.
- **PDF and comics** can be zoomed, have their margins trimmed, and be shown two pages at a time or from right to left.
- Turn pages by tapping, swiping or with buttons, and choose how often the screen is cleared.

![Highlighting, text settings and status bars](docs/images/reader.png)

### Reading that stays in sync

Your place, highlights, notes, bookmarks and reading time go to BookOrbit. Without a connection they wait on the tablet
and are sent later. If you read further on another device, Inklination asks which place you want.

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

### Updates from inside the app

Once a day, on Wi-Fi, the app asks GitHub whether there is a newer version and shows one line on the home screen if there
is. Nothing is downloaded or installed until you say so. You can turn this off in **Settings, About and updates**.

### A sleep screen for readers

Let your tablet sleep with your reading statistics, the cover of your current book or a picture of your own on the screen.
The cover changes when you open a book, and the statistics follow along as you read. E-ink tablets draw their sleep screen
themselves, so you choose Inklination's picture once in the tablet's settings; **Set up** in Inklination shows how.

![Sleep screens with statistics and a book cover](docs/images/lock.png)

<sub>Screenshots are from a virtual tablet with a sample library of public-domain books.</sub>

## What you need

- An Android tablet with an ARM processor and Android 11 or newer. 32-bit tablets are supported but untested.
- Android System WebView 90 or newer for books other than PDF and CBZ. Most tablets have it; an old one can be updated in
  the Play Store.
- A [BookOrbit](https://github.com/bookorbit/bookorbit) server the tablet can reach, and an account on it. Inklination
  was written against BookOrbit 3.13.

## Getting started

1. Download the `.apk` file from the [latest release](https://github.com/sglewis100/inklination/releases/latest) and open
   it on the tablet. Android may ask you to allow installs from your browser or file manager.
2. Open Inklination, tap **Connect to a server**, and sign in with your BookOrbit password or an API key.
3. To make it your home screen, go to **Settings, Home app** and choose Inklination. You can change back there at any time.

## Good to know

- **Uninstalling removes downloaded books.** They live in the app's own folder. Your library on the server is not touched.
- **Your BookOrbit password is not stored.** The app keeps the session's tokens in its private storage. Sign-ins for
  other catalogs are kept there too, with their passwords, because those servers ask for them every time.
- **Some of BookOrbit stays in BookOrbit.** It keeps a few features, such as the reading journal, for its official apps.
  The notebook here has your highlights and their notes. Requests need an account that is allowed to make them.
- **It asks for no storage permission**, and has no ads or tracking. Installing updates needs a permission that Android
  asks you for the first time.

## License

Inklination is free software under the GNU AGPL, version 3, in [LICENSE](LICENSE). Anyone given the app is
entitled to its full source: this repository, plus MuPDF as named in [docs/BUILDING.md](docs/BUILDING.md).

- **BookOrbit**, whose copy of foliate-js is in `app/assets/reader/foliate/`: Powered by [BookOrbit](https://github.com/bookorbit/bookorbit).
  Copyright (C) 2025-2026 neon. Additional copyright is held by the respective BookOrbit contributors. Licensed under
  the AGPL, version 3 only, with the additional terms in `app/assets/reader/ADDITIONAL_TERMS.md`.
  This is a modified version of BookOrbit and is not an official BookOrbit release. The files are from BookOrbit commit
  `4bd897d`; `epubcfi.js`, `overlayer.js`, `paginator.js` and `view.js` were changed (24 December 2026).
- **[foliate-js](https://github.com/johnfactotum/foliate-js)**: Copyright (c) 2022 John Factotum, MIT License.
- **[MuPDF](https://mupdf.com)**: Copyright Artifex Software, AGPL, version 3. Downloaded when building.
- **zip.js** (BSD License) and **fflate** (MIT License), in `app/assets/reader/foliate/vendor/NOTICES.txt`, and
  **noble-hashes** (MIT License), in `sha1.js` there.
- **Noto Sans and Noto Serif** in `app/assets/fonts/`: Copyright 2015 Google Inc., SIL Open Font License 1.1, in
  `OFL.txt`.
