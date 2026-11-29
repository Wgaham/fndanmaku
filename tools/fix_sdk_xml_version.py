#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
⚠️ 已退休（2026-11-29）：本项目已升级到 AGP 9.5.3 + Gradle 9.8.2，其内嵌 sdklib 32.5.0
   自带 sdk-repository-04.xsd，原生支持 schema v4/v5 —— **不要再跑这个脚本**。
   只有回退到 AGP < 9.2（内嵌 sdklib ≤ 32.1.0，只认 v3）时才需要它。
   详见 DEVELOPMENT.md §2.1「SDK XML 版本警告」。

消除构建时的 SDK XML 版本警告（2026-11-29，AGP 9.0.1 时期的临时修法）

现象：
  > Warning: SDK processing. This version only understands SDK XML versions up to 3
  > but an SDK XML file of version 4 was encountered. ...

原因（实测定位，不是猜的）：
  新版 cmdline-tools（本机 23.0，`Pkg.Revision=23.0`）安装/升级 SDK 包时，
  会把各包的 package.xml 写成 **schema v4/v5**（元素命名空间 repository2/04、
  addon2/04、sys-img2/05 …）。而 AGP 9.0.1 内置的 com.android.tools:repository
  （32.4.1）只认到 v3，解析时 fallback 到 v3 并打印这条警告。
  两个版本的包**同时存在**才会报 —— 只降其中一类命名空间仍然会报，
  必须把 SDK 下所有被解析的 package.xml 里 >v3 的声明全部降到 v3 才消失。

影响：
  无。schema 04 是 03 的超集，AGP 本来就在按 v3 语义解析（fallback），
  降级只是让声明与解析器一致，字段一个没动。构建产物、装机、sdkmanager
  --list_installed 都正常（已验证）。

用法：
  python tools/fix_sdk_xml_version.py            # 自动找 SDK（ANDROID_HOME → local.properties）
  python tools/fix_sdk_xml_version.py --sdk D:\\Android\\Sdk
  python tools/fix_sdk_xml_version.py --dry-run   # 只看会改哪些文件

规则：
  * 只改 schema 命名空间里的版本号（repository2/04 → /03、addon2/04 → /03、
    sys-img2/05 → /03），不碰任何元素/属性/路径。
  * 改前把原文件备份到 %TMP%/sdk-pkg-backup/（文件名把路径分隔符换成下划线）。
  * 幂等：已经是 v3 的文件不写盘、不动 mtime。
  * **sdkmanager 装过/升级过包之后要重跑一次**——它会把文件重写成 v4/v5。
"""
import argparse
import glob
import os
import re
import shutil
import sys

# 需要降级的「高版本 → v3」映射。新增包类型时在这里补。
DOWNGRADES = [
    ("repo/repository2/04", "repo/repository2/03"),
    ("repo/addon2/04", "repo/addon2/03"),
    ("repo/sys-img2/05", "repo/sys-img2/03"),
    ("repo/sys-img2/04", "repo/sys-img2/03"),
]

# AGP 会扫描的包元数据。只处理这些，别去动 .sdk/ 里的 protobuf 存储。
PATTERNS = [
    "platforms/*/package.xml",
    "build-tools/*/package.xml",
    "platform-tools/package.xml",
    "cmdline-tools/*/package.xml",
    "emulator/package.xml",
    "system-images/*/*/*/package.xml",
]


def find_sdk(explicit):
    if explicit:
        return explicit
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(key)
        if v and os.path.isdir(v):
            return v
    # 退回 local.properties 的 sdk.dir（Windows 下是 C\:\\Users\\... 这种转义写法）
    lp = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "local.properties")
    if os.path.isfile(lp):
        for line in open(lp, encoding="utf-8"):
            m = re.match(r"\s*sdk\.dir\s*=\s*(.+)", line)
            if m:
                return m.group(1).strip().replace("\\\\", "\\").replace("\\:", ":")
    return None


def backup_dir():
    tmp = os.environ.get("TMP") or os.environ.get("TEMP") or "/tmp"
    d = os.path.join(tmp, "sdk-pkg-backup")
    os.makedirs(d, exist_ok=True)
    return d


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sdk", help="SDK 根目录，默认从 ANDROID_HOME / local.properties 取")
    ap.add_argument("--dry-run", action="store_true", help="只列出会改的文件，不写盘")
    args = ap.parse_args()

    sdk = find_sdk(args.sdk)
    if not sdk or not os.path.isdir(sdk):
        print("找不到 SDK 目录，用 --sdk 指定", file=sys.stderr)
        return 2
    print("SDK:", sdk)

    files = []
    for pat in PATTERNS:
        files += glob.glob(os.path.join(sdk, pat))
    files = sorted(set(files))
    if not files:
        print("没找到任何 package.xml", file=sys.stderr)
        return 1

    bak_dir = backup_dir()
    changed = 0
    for f in files:
        try:
            text = open(f, encoding="utf-8").read()
        except OSError as e:
            print("跳过（读不了）:", f, e)
            continue
        new = text
        for old, cur in DOWNGRADES:
            new = new.replace(old, cur)
        if new == text:
            continue
        rel = os.path.relpath(f, sdk)
        if args.dry_run:
            print("会改:", rel)
            changed += 1
            continue
        # 备份名与之前手工修的保持一致：路径分隔符换下划线
        bak = os.path.join(bak_dir, rel.replace(os.sep, "_").replace("/", "_"))
        if not os.path.exists(bak):
            shutil.copy2(f, bak)
        open(f, "w", encoding="utf-8").write(new)
        print("已修:", rel)
        changed += 1

    print("备份目录:", bak_dir)
    print("共处理 %d 个文件，改动 %d 个" % (len(files), changed))
    if changed:
        print("下一步：sdkmanager 装包/升级之后要重跑本脚本。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
