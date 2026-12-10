"""文字列リソースの言語間の抜けを検査する (Issue #175)。

`app/src/main/res/values/strings*.xml` を既定（英語）とし、
`app/src/main/res/values-ja/strings*.xml` に日本語を置く。

このスクリプトは次を検査する:

1. 既定側のキーが日本語側にすべて存在するか（未翻訳の検出）
2. 日本語側にだけ存在するキーが無いか（消し忘れの検出）
3. 既定側に日本語が混ざっていないか（翻訳漏れの検出）
4. 書式指定子（%1$s など）が言語間で一致するか

使い方:
    python scripts/check-i18n.py
    python scripts/check-i18n.py --quiet

問題が無ければ終了コード 0、あれば 1 を返す。CI で実行する。
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
RES = ROOT / "app" / "src" / "main" / "res"

# 日本語（ひらがな・カタカナ・漢字）を含むか
JP_PATTERN = re.compile(r"[\u3040-\u30ff\u4e00-\u9fff]")

# 書式指定子 (%1$s / %2$d / %s / %.1f など)
FORMAT_PATTERN = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")


def resource_keys(path: pathlib.Path) -> dict[str, str]:
    """XML から (種類, 名前) → テキスト を取り出す。

    plurals は item ごとに `<name>#<quantity>` のキーにする。
    """
    tree = ET.parse(path)
    found: dict[str, str] = {}
    for child in tree.getroot():
        if not isinstance(child.tag, str):
            continue
        kind = child.tag
        name = child.get("name")
        if name is None:
            continue
        if kind == "plurals":
            # 言語によって扱う quantity が異なる（日本語は other のみ）ため、
            # 名前単位でまとめ、書式指定子の集合を比較する
            text = " ".join("".join(item.itertext()) for item in child)
            found[f"{kind}:{name}"] = text
        elif kind in ("string", "array"):
            found[f"{kind}:{name}"] = "".join(child.itertext())
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--quiet", action="store_true", help="問題が無いときは何も出さない")
    args = parser.parse_args()

    default_dir = RES / "values"
    ja_dir = RES / "values-ja"
    problems: list[str] = []

    # ファイル単位の対応を取る。values 側を基準にし、ja 側だけのファイルも検出する
    default_files = {p.name: p for p in default_dir.glob("strings*.xml")}
    ja_files = {p.name: p for p in ja_dir.glob("strings*.xml")} if ja_dir.exists() else {}

    if not default_files:
        print("文字列リソースが見つからない", file=sys.stderr)
        return 1

    all_names = sorted(set(default_files) | set(ja_files))
    for name in all_names:
        default_path = default_files.get(name)
        ja_path = ja_files.get(name)
        if default_path is None:
            problems.append(f"{name}: 既定 (values) にファイルが無い")
            continue
        default_keys = resource_keys(default_path)
        ja_keys = resource_keys(ja_path) if ja_path else {}

        # 1. 未翻訳
        for key in sorted(set(default_keys) - set(ja_keys)):
            if not args.quiet:
                problems.append(f"{name}: 日本語が無い {key}")
            else:
                problems.append(f"{name}: 日本語が無い {key}")

        # 2. 消し忘れ
        for key in sorted(set(ja_keys) - set(default_keys)):
            problems.append(f"{name}: 既定に無いキー {key}")

        # 3. 既定に日本語が混ざっていないか
        for key, text in default_keys.items():
            stripped = FORMAT_PATTERN.sub("", text)
            if JP_PATTERN.search(stripped):
                problems.append(f"{name}: 既定が日本語のまま {key}")

        # 4. 書式指定子の一致
        for key in sorted(set(default_keys) & set(ja_keys)):
            default_formats = sorted(set(FORMAT_PATTERN.findall(default_keys[key])))
            ja_formats = sorted(set(FORMAT_PATTERN.findall(ja_keys[key])))
            if default_formats != ja_formats:
                problems.append(
                    f"{name}: 書式指定子が不一致 {key} "
                    f"(en={default_formats} ja={ja_formats})"
                )

    if problems:
        print(f"文字列リソースの問題 {len(problems)} 件:", file=sys.stderr)
        for problem in problems:
            print(f"  - {problem}", file=sys.stderr)
        return 1

    if not args.quiet:
        total = sum(len(resource_keys(p)) for p in default_files.values())
        print(f"OK: {len(default_files)} ファイル / {total} 件の文字列が両言語そろっている")
    return 0


if __name__ == "__main__":
    sys.exit(main())
