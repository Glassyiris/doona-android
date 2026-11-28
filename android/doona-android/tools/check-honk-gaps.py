#!/usr/bin/env python3
"""Compare the honk gap ledger with production Kotlin marker comments."""

import re
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / 'app/src/main/kotlin/dev/doona/android'
actual = {
    (gap, file.relative_to(src).as_posix())
    for file in src.rglob('*.kt')
    for gap in re.findall(r'//\s*honk-gap:([a-z0-9-]+)', file.read_text())
}
ledger = (root / 'docs/honk-gaps.md').read_text()
listed = {
    (gap, path)
    for gap, sites in re.findall(r'^\| ([a-z0-9][a-z0-9-]*) \| ([^|]+) \|', ledger, re.M)
    for path in re.findall(r'`([^`]+)`', sites)
}
for gap, path in sorted(listed - actual):
    print(f'Missing marker: {gap} {path}')
for gap, path in sorted(actual - listed):
    print(f'Missing ledger entry: {gap} {path}')
raise SystemExit(actual != listed)
