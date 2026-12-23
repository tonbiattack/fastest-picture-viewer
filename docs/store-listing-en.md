# Google Play listing (English)

Google Play の既定の掲載言語（en-US）用の文面 (Issue #175)。日本語の掲載文は
[store-listing.md](store-listing.md) にある。**直訳ではなく、英語圏の利用者向けに書き直している。**

<!-- 文字数は Google Play の上限に合わせて確認すること
     短い説明: 80 文字以内 / 詳しい説明: 4000 文字以内 -->

## 1. App name

```
Pictobi
```

アプリ名は翻訳しない。

## 2. Short description (80 characters max)

```
Fast, offline photo viewer for huge libraries. Browse by folder, instantly.
```

文字数: 75

### 代替案

```
Browse thousands of photos by folder, without the wait. Offline and ad-free.
```

文字数: 76

## 3. Full description (4000 characters max)

```
Pictobi is a photo viewer built around one job: finding a folder and viewing the photos in it, without waiting.

If your phone holds tens of thousands of photos, you already know the problem. Gallery apps take seconds to open, the list disappears while it refreshes, and going back to the folder you were just in starts from the top again. Pictobi is designed to avoid all three.

■ Built for very large libraries
Photo information is cached inside the app and shown immediately on launch. A library of 350,000 photos across 2,600 folders is what it was tested against. Only changes are scanned, so a refresh does not empty the list you are looking at.
Your photos are never copied, moved, or edited.

■ Measured speed
Measured with Pictobi 0.8.2 on an OPPO Reno 13 A (Android 16, about 360,000 photos) on 2026-12-13:
- Time until the folder list settles after launch: 1.3 s (median)
- Time to the first screen: 0.42 s (median)
- Time until an opened photo settles: 0.57 s (median)
- Memory use: about 107 MB
- App size: 4.5 MB (at measurement time)
The measurement method, and a comparison against other gallery apps on the same device, are published in the project's benchmark docs.

■ Find folders, not scroll
The folder structure of your device is shown as it is, with a thumbnail, the photo count, and the last-updated date. Search folders by name, mark the ones you use as favorites, and pick up exactly where you left off with a "Continue where you left off" card.

■ Tags for your own organization
Attach tags to folders and filter by them. Combine several tags with AND / OR. You can apply a tag to every folder in a search result at once.

■ Order that matches how you think
Sort images by name (natural order: 1, 2, 10), newest first, or oldest first. A folder can have its own order while everything else follows the global setting — handy when one folder is best seen in date order.

■ Fast browsing
Pull down at the top of an image list and keep pulling to refresh just that folder. Pull down on a photo to close the viewer. Scroll positions are preserved in favorites and filtered lists too.

■ Slide show
Play a folder automatically at 1, 2, 3, 5, 10, 15, or 30 second intervals. Pause, step forward and back, or end the show at any time. The chosen interval is remembered.

■ Designed not to lose your place
The list and your viewing position survive going back, switching apps, and Android recreating the app process. You can also turn off position restore if you prefer to start from the top each time.

■ Backup your settings
Export tags, favorites, excluded folders, and display settings to a JSON file and restore them later. Photos themselves are not included, because they can be regenerated.

■ Move to trash, never delete outright
On Android 11 and later, photos can be moved to the device's trash only when you choose it and approve Android's confirmation dialog. From the folder list, select several folders to move all their photos to the trash at once. The app never bypasses that dialog and never deletes photos permanently. If your device offers a trash, you may be able to restore them from its Files or Gallery app; restored photos return to Pictobi on the next automatic sync. Favorites and tags on a trashed photo are removed.

■ Private by design
No network access at all — Pictobi does not request the internet permission. No ads, no analytics SDKs, no accounts. Photos and viewing history never leave your device.

■ What it does not do
Video playback, photo editing, and cloud sync are out of scope. Pictobi is a viewer for photos already on your device.

■ Permissions
Photo access is used only to read your images. Nothing is deleted outright: photos are moved to the device's trash only when you ask for it and approve Android's dialog. On Android 14 and later you can grant access to selected photos only; Pictobi will show those.

■ Requirements
Android 10 or later. Optimized for and tested on an OPPO Reno 13 A with a microSD card.
```

文字数: 3,978（4000 以内）
計測値は [性能計測](benchmark.md) の「10. 他社ギャラリーアプリとの比較」に合わせて更新する。

## 4. Screenshots (English UI)

英語 UI のスクリーンショットは `store/screenshots-en/` に置いている。1200x1920、Play の比率要件（16:9〜9:16）を満たす。

| ファイル | 内容 |
| --- | --- |
| `01-folder-list.png` | フォルダ一覧（「Continue where you left off」カードを含む） |
| `02-image-grid.png` | 画像一覧（並び順・お気に入り） |
| `03-viewer.png` | ビューア（ページスクラバー・ファイル名） |
| `04-slideshow.png` | スライドショー（間隔チップ・操作バー） |

日本語 UI のスクリーンショットは `store/screenshots/` にある。掲載言語ごとに差し替えられる。

撮り直す手順:

1. エミュレータまたは実機でアプリの言語を英語にする（`adb shell cmd locale set-app-locales <pkg> --locales en-US`）
2. サンプル画像を入れて画面を撮る（`scripts/make-screenshot-samples-en.py` で追加画像を生成できる）
3. `python -X utf8 scripts/make-store-screenshots-en.py` で 1200x1920 に整える
4. 生成物は `store/screenshots-en/` に上書きされる

## 5. Release notes

### First release

```
First release.
- Fast folder list for very large photo libraries
- Folder search, favorites, and resume from the last viewed photo
- Tags with AND / OR filtering, plus bulk tagging from search results
- Sort images by name, newest, or oldest (per-folder override supported)
- Slide show with 1-30 second intervals
- Backup and restore of tags, favorites, and settings
- Japanese and English UI
```

### v0.16.1

```
What's new in 0.16.1
- Fixed an issue where opening a photo from a filtered or favorites list could show the previous photo
```

### v0.16.0

```
What's new in 0.16.0
- Select multiple folders in the folder list and move all their photos to the trash at once
- Keep the photo count readable on folder cards when space is tight
- Bug fixes
```

### v0.15.3 (updates since the 0.8.2 build under initial review)

```
What's new in 0.15.3 (since 0.8.2)
- Moved photos to the device's trash instead of deleting them outright
- Pull down at the top of an image list to refresh just that folder
- Pull down on a photo to close the viewer; jump back to the top of lists
- Keep scroll position in favorites and filtered lists
- Photos restored from the trash now return on automatic sync
- Bug fixes, including a crash after refreshing a folder
```

## 6. Data safety (English wording)

日本語版と同じ内容を英語で申告する。

- Does your app collect or share any of the required user data types? **No**
- Is all of the user data collected by your app encrypted in transit? **Not applicable**（通信しない）
- Do you provide a way for users to request that their data is deleted? **Not applicable**

権限の用途（英語）:

| 権限 | 用途 |
| --- | --- |
| `READ_MEDIA_IMAGES` | Read photos chosen by the user for display in the app. |
| `READ_EXTERNAL_STORAGE` (Android 12 and below) | Read photo files on shared storage. |
| `POST_NOTIFICATIONS` | Show an in-app style notice about images that can no longer be found. Never used for marketing. |
