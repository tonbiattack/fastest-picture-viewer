#!/usr/bin/env python3
"""Google Play へ渡す送付用パッケージを作成する (Issue #121)。

AAB・掲載文・画像素材・プライバシーポリシー・Play Console 入力メモを
1 つのフォルダと zip にまとめる。外部への送信やダウンロードは行わない。
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DIST = ROOT / "dist"


def read_version() -> str:
    """app/build.gradle.kts から defaultVersionName を読む。"""
    text = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    match = re.search(r'defaultVersionName\s*=\s*"([^"]+)"', text)
    if not match:
        raise SystemExit("app/build.gradle.kts に defaultVersionName が見つかりません")
    return match.group(1)


def version_code_of(version: str) -> int:
    """versionName から versionCode を求める（build.gradle.kts と同じ式）。"""
    parts = version.split(".")
    if len(parts) != 3 or not all(part.isdigit() for part in parts):
        raise SystemExit(f"バージョンの形式が不正です: {version}")
    major, minor, patch = (int(part) for part in parts)
    return major * 10000 + minor * 100 + patch


def extract_code_block(text: str, heading_pattern: str) -> str:
    """見出し直後の最初のコードフェンスの中身を返す。"""
    match = re.search(
        heading_pattern + r"[^\n]*\n\s*```[^\n]*\n(.*?)\n```",
        text,
        re.S | re.M,
    )
    if not match:
        raise SystemExit(f"文面を抽出できません: {heading_pattern}")
    return match.group(1).rstrip("\n") + "\n"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def git_commit() -> str:
    """パッケージ作成元のコミット。git が無い環境では unknown にする。"""
    try:
        return subprocess.check_output(
            ["git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"],
            text=True,
            stderr=subprocess.DEVNULL,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def copy_files(source_dir: Path, target_dir: Path, pattern: str) -> list[Path]:
    files = sorted(source_dir.glob(pattern))
    if not files:
        raise SystemExit(f"素材が見つかりません: {source_dir / pattern}")
    target_dir.mkdir(parents=True, exist_ok=True)
    copied: list[Path] = []
    for source in files:
        target = target_dir / source.name
        shutil.copy2(source, target)
        copied.append(target)
    return copied


def write_listing(version: str, listing_dir: Path) -> None:
    """ja-JP と en-US の掲載文をプレーンテキストで書き出す。"""
    ja_text = (ROOT / "docs" / "store-listing.md").read_text(encoding="utf-8")
    en_text = (ROOT / "docs" / "store-listing-en.md").read_text(encoding="utf-8")

    ja_dir = listing_dir / "ja-JP"
    en_dir = listing_dir / "en-US"
    ja_dir.mkdir(parents=True, exist_ok=True)
    en_dir.mkdir(parents=True, exist_ok=True)

    fields = {
        "short-description.txt": (
            extract_code_block(ja_text, r"^## 2\. 短い説明"),
            extract_code_block(en_text, r"^## 2\. Short description"),
            80,
        ),
        "full-description.txt": (
            extract_code_block(ja_text, r"^## 3\. 詳しい説明"),
            extract_code_block(en_text, r"^## 3\. Full description"),
            4000,
        ),
        "release-notes.txt": (
            extract_code_block(ja_text, r"^### v" + re.escape(version)),
            extract_code_block(en_text, r"^### v" + re.escape(version)),
            500,
        ),
    }

    (ja_dir / "app-name.txt").write_text("Pictobi\n", encoding="utf-8")
    (en_dir / "app-name.txt").write_text("Pictobi\n", encoding="utf-8")

    for name, (ja_body, en_body, limit) in fields.items():
        for language, body in (("ja-JP", ja_body), ("en-US", en_body)):
            if len(body.rstrip("\n")) > limit:
                raise SystemExit(
                    f"{language}/{name} が上限 {limit} 文字を超えています"
                )
            (listing_dir / language / name).write_text(body, encoding="utf-8")


def make_readme(
    version: str,
    version_code: int,
    output_dir: Path,
    aab_path: Path,
    source_commit: str,
    run_id: str | None,
) -> str:
    """送付先（Muse / オーナー）が最初に読む手順書。"""
    run_text = (
        f"（run {run_id}）" if run_id else ""
    )
    today = datetime.date.today().isoformat()
    en_full_len = len(
        (output_dir / "listing" / "en-US" / "full-description.txt")
        .read_text(encoding="utf-8")
        .rstrip("\n")
    )
    return f"""# Pictobi Google Play 送付用パッケージ v{version}

{today} 作成。宛先: Muse（Google Play Console 作業担当） / オーナー。
作成元コミット: `{source_commit}`

## このパッケージについて

Pictobi を Google Play に公開するための素材一式です。AAB は署名済みです。
**再署名・再ビルドはしないでください。** このパッケージの AAB をそのまま使います。

- パッケージ名: `com.tonbiattack.fastestpictureviewer`
- バージョン: `{version}` / `versionCode {version_code}`
- 前回 Play にアップロード済み: `0.8.2` (versionCode 802)、クローズドテスト (alpha)、2026-12-11
- 0.15.3 / 0.16.0 は Play にアップロードしていない。今回の {version} が最新
- 既定の掲載言語: 英語 (en-US)。日本語 (ja-JP) は追加言語
- 無料・広告なし・アプリ内課金なし・通信なし

## 最初にやること

1. `aab/Pictobi-{version}.aab` をクローズドテスト (alpha) の新しいリリースへアップロードする。
2. `versionCode {version_code}` が Console に表示されることを確認する。
3. リリースノート（en-US / ja-JP）を貼る。
4. ストアの掲載情報を `listing/` の文面へ更新する。
5. データセーフティ・権限の用途・レーティング・対象年齢を `console/play-console-inputs.md` どおりに確認する。
6. **連絡先メールはオーナーに確認する。** 未設定のまま審査に出さない。
7. オーナーの最終確認後に審査へ送信する。

## フォルダ構成

| パス | 内容 |
| --- | --- |
| `aab/Pictobi-{version}.aab` | Play Console にアップロードする署名済み AAB |
| `listing/en-US/` | 既定言語の掲載文・リリースノート |
| `listing/ja-JP/` | 日本語の掲載文・リリースノート |
| `graphics/icon-512.png` | アプリアイコン (512x512) |
| `graphics/feature-graphic-1024x500.png` | フィーチャーグラフィック (1024x500) |
| `screenshots/en-US/` | 英語 UI のスクリーンショット 4 枚 (1200x1920) |
| `screenshots/ja-JP/` | 日本語 UI のスクリーンショット 4 枚 (1200x1920) |
| `privacy/` | 公開用プライバシーポリシー HTML とその元文書 |
| `console/play-console-inputs.md` | データセーフティ・権限・レーティング等の入力メモ |
| `SHA256SUMS.txt` | 同梱ファイルの SHA-256 |

## 今回の更新内容

`listing/en-US/release-notes.txt` と `listing/ja-JP/release-notes.txt` に書いたとおり。
今回の更新は、検索やお気に入りで絞り込んだ一覧から画像を開いたときに前の画像が表示される問題の修正。

## Play Console での手順

1. 既存アプリ Pictobi を開く。
2. 「テスト」→「クローズド テスト (alpha)」→「新しいリリースを作成」。
3. `aab/Pictobi-{version}.aab` をアップロードし、`versionCode {version_code}` を確認する。
4. リリースノートに `listing/en-US/release-notes.txt`（既定言語）と
   `listing/ja-JP/release-notes.txt` を貼る。
5. 「ストアの掲載情報」で、既定言語 (en-US) に `listing/en-US/` の文面を入力し、
   日本語の翻訳を追加して `listing/ja-JP/` の文面を入力する。
6. 画像を差し替える: アイコン、フィーチャーグラフィック、言語ごとのスクリーンショット 4 枚。
7. プライバシーポリシー URL は
   `https://tonbiattack.github.io/fastest-picture-viewer/privacy.html`（変わらず）。
8. データセーフティ・写真権限の用途・コンテンツレーティング・対象年齢は
   `console/play-console-inputs.md` のとおり入力する。
9. **連絡先メールは未設定**。オーナーに確認して Play Console に入力する。
10. オーナーの最終確認後に審査へ送信する。今回、Play Console へのアップロードと
    審査提出はまだ行っていない。

## 注意

- AAB の SHA-256: `{sha256(aab_path)}`
- AAB は GitHub Actions の `Play AAB` ワークフロー{run_text}で生成し、
  署名証明書を `console/signing-policy.md` の想定 SHA-256 と照合済み。
- versionCode {version_code} は前回の 802 より大きい。同じ versionCode は
  再アップロードできない。
- スクリーンショットは 2026-11-20 撮影の合成画像で、実在の人物・個人写真は含まない。
  v0.16.0 で追加した複数フォルダ選択の画面は写っていない（差し替えは必須ではない）。
- 英語の詳しい説明は {en_full_len:,} 文字（上限 4,000）。編集すると上限を超えやすいので注意する。
- データセーフティの「収集・共有なし」は、`INTERNET` 権限と解析 SDK がないことに基づく。
  依存ライブラリを追加した場合は回答が変わる。
- プライバシーポリシーの公開ページは、`public/privacy.html` を main に反映すると
  GitHub Pages のワークフローで自動更新される。
"""


def write_checksums(output_dir: Path) -> None:
    lines = []
    for path in sorted(output_dir.rglob("*")):
        if not path.is_file() or path.name == "SHA256SUMS.txt":
            continue
        relative = path.relative_to(output_dir).as_posix()
        lines.append(f"{sha256(path)}  {relative}")
    (output_dir / "SHA256SUMS.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def create_zip(output_dir: Path, zip_path: Path) -> None:
    zip_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(output_dir.rglob("*")):
            if path.is_file():
                archive.write(path, Path(output_dir.name) / path.relative_to(output_dir))


def main() -> int:
    parser = argparse.ArgumentParser(description="Google Play 送付用パッケージを作成する")
    parser.add_argument("--version", default=None, help="バージョン名（既定: build.gradle.kts）")
    parser.add_argument("--aab", default=None, help="署名済み AAB のパス")
    parser.add_argument("--run-id", default=None, help="AAB を生成した GitHub Actions の run ID")
    parser.add_argument("--out", default=None, help="出力フォルダ")
    parser.add_argument("--no-zip", action="store_true", help="zip を作らない")
    args = parser.parse_args()

    version = args.version or read_version()
    version_code = version_code_of(version)
    output_dir = (
        Path(args.out).resolve()
        if args.out
        else (DIST / f"Pictobi-GooglePlay-v{version}").resolve()
    )
    try:
        output_dir.relative_to(DIST.resolve())
    except ValueError:
        raise SystemExit("出力先はリポジトリの dist/ 配下にしてください")
    if output_dir.exists():
        shutil.rmtree(output_dir)
    output_dir.mkdir(parents=True)

    candidates = []
    if args.aab:
        candidates.append(Path(args.aab))
    candidates.append(
        DIST / f"play-store-v{version}" / "aab" / f"Pictobi-{version}.aab"
    )
    candidates.append(DIST / f"Pictobi-{version}.aab")
    aab = next((path for path in candidates if path.is_file()), None)
    if aab is None:
        raise SystemExit(
            "署名済み AAB が見つかりません。GitHub Actions の Play AAB ワークフローの"
            f" Artifact を dist/play-store-v{version}/aab/Pictobi-{version}.aab に置くか、"
            "--aab で指定してください。"
        )

    aab_target = output_dir / "aab" / f"Pictobi-{version}.aab"
    aab_target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(aab, aab_target)

    write_listing(version, output_dir / "listing")

    graphics_dir = output_dir / "graphics"
    graphics_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / "store" / "icon-512.png", graphics_dir / "icon-512.png")
    shutil.copy2(
        ROOT / "store" / "feature-graphic-1024x500.png",
        graphics_dir / "feature-graphic-1024x500.png",
    )

    copy_files(ROOT / "store" / "screenshots-en", output_dir / "screenshots" / "en-US", "*.png")
    copy_files(ROOT / "store" / "screenshots", output_dir / "screenshots" / "ja-JP", "*.png")

    privacy_dir = output_dir / "privacy"
    privacy_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / "public" / "privacy.html", privacy_dir / "privacy-policy.html")
    shutil.copy2(
        ROOT / "docs" / "privacy-policy.md", privacy_dir / "privacy-policy.md"
    )
    (privacy_dir / "PRIVACY-POLICY-URL.txt").write_text(
        "https://tonbiattack.github.io/fastest-picture-viewer/privacy.html\n",
        encoding="utf-8",
    )

    console_dir = output_dir / "console"
    console_dir.mkdir(parents=True, exist_ok=True)
    for name in (
        "play-console-inputs.md",
        "store-listing.md",
        "store-listing-en.md",
        "signing-policy.md",
    ):
        shutil.copy2(ROOT / "docs" / name, console_dir / name)

    source_commit = git_commit()
    (output_dir / "README.md").write_text(
        make_readme(
            version, version_code, output_dir, aab_target, source_commit, args.run_id
        ),
        encoding="utf-8",
    )
    write_checksums(output_dir)

    zip_path = None
    if not args.no_zip:
        zip_path = DIST / f"Pictobi-GooglePlay-v{version}.zip"
        create_zip(output_dir, zip_path)

    print(f"作成: {output_dir}")
    if zip_path:
        print(f"zip:  {zip_path} ({zip_path.stat().st_size:,} bytes)")
    print(f"AAB:  {aab_target.name} ({aab_target.stat().st_size:,} bytes)")
    print("確認: 掲載文字数・素材枚数・AAB 存在をチェック済み")
    return 0


if __name__ == "__main__":
    sys.exit(main())
