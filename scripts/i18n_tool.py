"""UI 文言の洗い出しと、リソース置換の適用を補助する (Issue #175).

サブコマンド:
  dump  <file.kt>...        日本語を含む文字列リテラルを JSON で出力する
  apply <map.json>          置換マップに従って Kotlin を書き換え、strings XML を生成する

置換マップの形式:
{
  "strings_file": "strings_grid",
  "entries": [
    {"key": "grid_title", "ja": "画像", "en": "Images"},
    {"key": "grid_column_count", "ja": "%1$d 列", "en": "%1$d column",
     "plural": true, "plural_en_other": "%1$d columns"}
  ],
  "replacements": [
    {"file": "app/src/main/kotlin/.../Foo.kt", "literal": "フォルダ", "key": "grid_title"},
    {"file": "...", "literal": "このフォルダだけ「${folderSortMode.label}」で並べます。",
     "key": "grid_sort_override_note", "kind": "template"},
    {"file": "...", "literal": "${count}列", "key": "grid_column_count",
     "kind": "plural", "count": "count"},
    {"file": "...", "literal": "閉じる", "key": "common_close", "all": true,
     "import_missing": false}
  ]
}

- kind: string (既定) / template (${...} を %1$s, %2$s の引数にする) / plural
- all: 同じリテラルの全出現を置換する (既定は最初の 1 つだけ)
- res_prefix: R.string / R.plurals を切り替える (key 側で判断する場合は "resource": "plurals")
- common: true のとき、XML を書かず既存の strings_common.xml を参照する前提にする
"""
from __future__ import annotations

import json
import pathlib
import re
import sys

JP = re.compile(r"[\u3040-\u30ff\u4e00-\u9fff]")
LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
PLACEHOLDER = re.compile(r"\$\{([^{}]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)")

RES_VALUES = pathlib.Path("app/src/main/res/values")
RES_VALUES_JA = pathlib.Path("app/src/main/res/values-ja")


def xml_escape(text: str) -> str:
    out = text.replace("&", "&amp;")
    out = out.replace("<", "&lt;")
    out = out.replace(">", "&gt;")
    out = out.replace('"', '\\"')
    out = out.replace("'", "\\'")
    if out.startswith("@") or out.startswith("?"):
        out = "\\" + out
    return out


def cmd_dump(paths: list[str]) -> None:
    result = {}
    for path in paths:
        text = pathlib.Path(path).read_text(encoding="utf-8")
        items = []
        for m in LITERAL.finditer(text):
            lit = m.group(1)
            if JP.search(lit):
                line = text.count("\n", 0, m.start()) + 1
                items.append({"line": line, "literal": lit})
        if items:
            result[path] = items
    print(json.dumps(result, ensure_ascii=False, indent=2))


def ensure_imports(text: str, needs_string: bool, needs_plural: bool) -> str:
    """必要な import を足す。"""
    additions = []
    if needs_string and "androidx.compose.ui.res.stringResource" not in text:
        additions.append("import androidx.compose.ui.res.stringResource")
    if needs_plural and "androidx.compose.ui.res.pluralStringResource" not in text:
        additions.append("import androidx.compose.ui.res.pluralStringResource")
    if "import com.tonbiattack.fastestpictureviewer.R" not in text and "\nR." in text.replace(
        "import com.tonbiattack.fastestpictureviewer.R", ""
    ):
        additions.append("import com.tonbiattack.fastestpictureviewer.R")
    elif "import com.tonbiattack.fastestpictureviewer.R" not in text and (
        needs_string or needs_plural
    ):
        additions.append("import com.tonbiattack.fastestpictureviewer.R")
    if not additions:
        return text
    lines = text.split("\n")
    # 既存の import 群の末尾に足す
    last_import = max((i for i, l in enumerate(lines) if l.startswith("import ")), default=-1)
    if last_import < 0:
        return text
    for offset, imp in enumerate(additions):
        lines.insert(last_import + 1 + offset, imp)
    return "\n".join(lines)


def placeholders(literal: str) -> list[str]:
    """リテラル中の式 (`${expr}` と `$name`) を出現順で返す。"""
    found = []
    for braced, bare in PLACEHOLDER.findall(literal):
        found.append(braced or bare)
    return found


def build_replacement(rep: dict) -> str:
    key = rep["key"]
    kind = rep.get("kind", "string")
    if kind == "template":
        exprs = placeholders(rep["literal"])
        args = "".join(", " + e for e in exprs)
        return f"stringResource(R.string.{key}{args})"
    if kind == "plural":
        count = rep["count"]
        return f"pluralStringResource(R.plurals.{key}, {count}, {count})"
    return f"stringResource(R.string.{key})"


def cmd_apply(map_path: str) -> None:
    data = json.loads(pathlib.Path(map_path).read_text(encoding="utf-8"))
    entries = data["entries"]
    replacements = data.get("replacements", [])

    by_file: dict[str, list[dict]] = {}
    for rep in replacements:
        by_file.setdefault(rep["file"], []).append(rep)

    for file, reps in by_file.items():
        p = pathlib.Path(file)
        text = p.read_text(encoding="utf-8")
        needs_string = any(r.get("kind", "string") in ("string", "template") for r in reps)
        needs_plural = any(r.get("kind") == "plural" for r in reps)
        for rep in reps:
            token = '"' + rep["literal"] + '"'
            count = text.count(token)
            if count == 0:
                raise SystemExit(f"literal not found in {file}: {token}")
            call = build_replacement(rep)
            if rep.get("all"):
                text = text.replace(token, call)
            else:
                text = text.replace(token, call, 1)
                if count > 1:
                    print(f"note: {file}: {count} occurrences of {token[:40]!r}; replaced first")
        text = ensure_imports(text, needs_string, needs_plural)
        p.write_text(text, encoding="utf-8", newline="\n")

    if data.get("write_xml", True):
        strings_name = data["strings_file"]
        en = [
            '<?xml version="1.0" encoding="utf-8"?>',
            "<!--",
            f"  {strings_name} の英語文言 (Issue #175)。",
            "  日本語は values-ja/" + strings_name + ".xml に置く。",
            "-->",
            "<resources>",
            "",
        ]
        ja = [
            '<?xml version="1.0" encoding="utf-8"?>',
            "<!--",
            f"  {strings_name} の日本語文言 (Issue #175)。",
            "-->",
            "<resources>",
            "",
        ]
        for e in entries:
            if e.get("plural"):
                en.append(f'    <plurals name="{e["key"]}">')
                en.append(f'        <item quantity="one">{xml_escape(e["en"])}</item>')
                en.append(
                    f'        <item quantity="other">'
                    f'{xml_escape(e.get("plural_en_other", e["en"]))}</item>'
                )
                en.append("    </plurals>")
                ja.append(f'    <plurals name="{e["key"]}">')
                ja.append(f'        <item quantity="other">{xml_escape(e["ja"])}</item>')
                ja.append("    </plurals>")
            else:
                en.append(f'    <string name="{e["key"]}">{xml_escape(e["en"])}</string>')
                ja.append(f'    <string name="{e["key"]}">{xml_escape(e["ja"])}</string>')
        en += ["", "</resources>", ""]
        ja += ["", "</resources>", ""]
        (RES_VALUES / f"{strings_name}.xml").write_text("\n".join(en), encoding="utf-8")
        (RES_VALUES_JA / f"{strings_name}.xml").write_text("\n".join(ja), encoding="utf-8")
        print(f"wrote {strings_name}.xml ({len(entries)} entries)")


if __name__ == "__main__":
    command = sys.argv[1]
    if command == "dump":
        cmd_dump(sys.argv[2:])
    elif command == "apply":
        cmd_apply(sys.argv[2])
    else:
        raise SystemExit("usage: dump <files...> | apply <map.json>")
