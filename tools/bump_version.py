#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
版本号递增工具（2026-11-03）

version.properties 是单一事实源，app/build.gradle.kts 直接读它。
打 release 包前跑这个，一次把 versionCode +1 并推一位语义化版本号。

用法：
  python tools/bump_version.py patch   # 1.0.0 → 1.0.1（修 bug）
  python tools/bump_version.py minor   # 1.0.1 → 1.1.0（加功能）
  python tools/bump_version.py major   # 1.1.0 → 2.0.0（不兼容的大改）
  python tools/bump_version.py         # 不给参数 = patch

规则：versionCode 无条件 +1（Android 靠它判新旧，重复或回退会导致装不上）；
      versionName 按 major.minor.patch 递增，只影响展示。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
F = os.path.join(ROOT, "version.properties")


def main():
    part = (sys.argv[1] if len(sys.argv) > 1 else "patch").lower()
    if part not in ("major", "minor", "patch"):
        print(f"未知的递增类型 {part!r}，只支持 major / minor / patch")
        return 1

    if not os.path.exists(F):
        print(f"找不到 {F}")
        return 1

    code, name = None, None
    for line in open(F, encoding="utf-8"):
        m = re.match(r"\s*versionCode\s*=\s*(\d+)", line)
        if m:
            code = int(m.group(1))
        m = re.match(r"\s*versionName\s*=\s*([0-9.]+)", line)
        if m:
            name = m.group(1)

    if code is None or name is None:
        print("version.properties 里缺 versionCode / versionName")
        return 1

    major, minor, patch = (list(map(int, name.split("."))) + [0, 0, 0])[:3]
    if part == "major":
        major, minor, patch = major + 1, 0, 0
    elif part == "minor":
        minor, patch = minor + 1, 0
    else:
        patch += 1

    new_name = f"{major}.{minor}.{patch}"
    new_code = code + 1

    out = []
    for line in open(F, encoding="utf-8"):
        if re.match(r"\s*versionCode\s*=", line):
            out.append(f"versionCode={new_code}\n")
        elif re.match(r"\s*versionName\s*=", line):
            out.append(f"versionName={new_name}\n")
        else:
            out.append(line)
    open(F, "w", encoding="utf-8").writelines(out)

    print(f"versionCode {code} → {new_code}")
    print(f"versionName {name} → {new_name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
