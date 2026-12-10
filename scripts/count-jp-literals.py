"""日本語リテラルの残数を数える補助スクリプト (Issue #175)."""
import re
import pathlib
import sys

root = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "app/src/main/kotlin")
jpr = re.compile(r"[\u3040-\u30ff\u4e00-\u9fff]")
lit = re.compile(r'"((?:[^"\\]|\\.)*)"')

rows = []
total = 0
for p in sorted(root.rglob("*.kt")):
    text = p.read_text(encoding="utf-8")
    hits = [m.group(1) for m in lit.finditer(text) if jpr.search(m.group(1))]
    if hits:
        rows.append((len(hits), str(p.relative_to(root))))
        total += len(hits)

for n, path in sorted(rows, reverse=True):
    print(f"{n:4d}  {path}")
print("total jp literals:", total)
