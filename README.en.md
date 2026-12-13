<div align="center">

<img src="docs/images/pictobi-icon.png" alt="Pictobi" width="128" height="128">

# Pictobi

**Browse folders of photos, without the wait.**

An open-source Android photo viewer. Built for very large libraries —
the priority is that launch, resume, and going back never lose the list.

[![Android CI](https://github.com/tonbiattack/fastest-picture-viewer/actions/workflows/android.yml/badge.svg)](https://github.com/tonbiattack/fastest-picture-viewer/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/tonbiattack/fastest-picture-viewer?label=release)](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-29-green.svg)](https://developer.android.com/about/versions/10)

[Download](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest) ·
[Docs](docs/) ·
[Issues](https://github.com/tonbiattack/fastest-picture-viewer/issues) ·
[日本語](README.md)

</div>

<img src="store/screenshots-en/01-folder-list.png" alt="Folder list" width="200"> <img src="store/screenshots-en/02-image-grid.png" alt="Image grid" width="200"> <img src="store/screenshots-en/03-viewer.png" alt="Viewer" width="200"> <img src="store/screenshots-en/04-slideshow.png" alt="Slideshow" width="200">

> Screenshots use generated sample images.

## Features

- **Never waits** — the folder list comes straight from a local cache; refreshing happens in the background and never empties the list you are looking at
- **Light next to other galleries** — measured on a real device with 360,000 photos against Google Photos and the built-in gallery: the list settles in **1.27 s** (Google Photos 4.19 s, built-in 9.25 s) and memory stays around **107 MB** (221 MB / 268 MB). [Measurements](docs/benchmark.md)
- **Never loses your place** — the list and viewing position survive going back, app resume, and process recreation
- **Handles huge libraries** — verified on 350,000+ photos / 2,600+ folders on a real device. Only changed media is scanned, using MediaStore generation numbers
- **Fully offline** — no network permission. Photos and viewing history never leave the device
- **No ads, no purchases, no accounts** — free, MIT licensed
- **Japanese and English** — follows the system language, and per-app language settings on Android 13+

## Install

Available on Google Play and GitHub Releases.

### From Google Play

This app is distributed on Google Play and via GitHub Releases. Play の配信は準備中です。
公開後はストア検索で「Pictobi」を探してください。

### Install the APK directly

Download `Pictobi-<version>.apk` from
[Releases](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest) and open it.
You may need to allow installs from unknown sources for your browser or file manager.

The APK is signed with a consistent key, so updates install over the previous version.

### Automatic updates with Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) can track this repository and install new releases.

1. In Obtainium, tap **Add App**
2. Enter `https://github.com/tonbiattack/fastest-picture-viewer`
3. Pick the `Pictobi-<version>.apk` asset from the release

Each release bumps both the version tag and the APK `versionCode`, so Obtainium detects it.

## What it does

| Area | Behaviour |
| --- | --- |
| Folder list | Device folder structure as-is, with thumbnail, count, and last-updated time. Search by name, favorites, excluded folders |
| Image grid | Sorted by name (natural order), newest, or oldest. Per-folder override. Favorites, filename search, pinch to change columns |
| Viewer | Swipe between images, double-tap to zoom, page scrubber, random jump, image info, share |
| Slideshow | 1 / 2 / 3 / 5 / 10 / 15 / 30 second intervals with pause and step controls |
| Tags | Tag folders and filter with AND / OR combinations, including bulk tagging from search results |
| Backup | Export and restore tags, favorites, excluded folders, and display settings as JSON. Choose a destination folder to keep the latest 5 generations automatically, once a day at launch |

## Requirements

- Android 10 (API 29) or later
- Photo access permission (read-only)
- Optimized for and tested on an OPPO Reno 13 A with a microSD card

## Tech stack

Kotlin / Jetpack Compose / Room / Coil / Coroutines Flow / Hilt-free manual DI / Gradle.

## Build

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

See [docs/build-environment.md](docs/build-environment.md) and [docs/release.md](docs/release.md) for the release build and signing steps.

## Quality

- Unit tests cover the data layer, view models, sorter, and localization rules
- 日本語リテラルの残存・文字列リソースの欠落・書式指定子の不一致は `scripts/check-i18n.py` と単体テストで検出
- Instrumented tests are run only on emulators (never on a device holding real photos)
- **Comparison with other galleries (2026-12-13):** measured on the same device (OPPO Reno 13 A, ~360,000 photos) against Google Photos 8.3.0 and the built-in gallery 16.50.42.

  | Metric | Pictobi | Google Photos | Built-in gallery |
  | --- | --- | --- | --- |
  | Cold start, first frame | **420 ms** | 380 ms | 3,564 ms |
  | Warm start | **108 ms** | 177 ms | 161 ms |
  | Time until the list settles | **1.27 s** | 4.19 s | 9.25 s |
  | Open an image (until settled) | **0.57 s** | 4.43 s | 2.80 s |
  | Scroll jank rate | 3.5–5.6% | **0.2–0.6%** | 0.4–1.2% |
  | Memory (PSS) | **~107 MB** | 221–231 MB | 268–282 MB |
  | APK size | **4.5 MB** | 70.7 MB | 342.6 MB |

  Scroll jank is the one metric where Pictobi trails (p90/p99 frame times are comparable).
  Method and caveats: [docs/benchmark.md](docs/benchmark.md).

## Known limitations

- Video playback is not supported
- Photo editing, moving, and deleting are intentionally out of scope
- Extremely large single folders may take a moment on first scan

## Contributing

Issues and pull requests are welcome. Please read [AGENTS.md](AGENTS.md) (Japanese) for the
branch and versioning rules before you start: short-lived topic branches, PR into `main`,
and a version bump for every code change.

## Docs

- [Specification](docs/specification.md) — functional requirements
- [Release procedure](docs/release.md)
- [Localization](docs/i18n.md) — how the translations are organized and verified
- [Store listing (English)](docs/store-listing-en.md)
- [Privacy policy](docs/privacy-policy.md)

## Privacy

Pictobi does not request the internet permission. It reads photos from the device and
stores tags, favorites, and settings in a local database. Nothing is sent anywhere.

See [docs/privacy-policy.md](docs/privacy-policy.md) for details.

## License

[MIT](LICENSE)
