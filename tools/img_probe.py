#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一次性探针：抓 sys/img 实际返回的图片格式/尺寸/字节数，对比 App 请求的 w 参数。

用法：python tools/img_probe.py
输出：终端打印；原始响应落 tools/out/img_probe_<ts>/（已 gitignore）
"""
import json
import os
import ssl
import struct
import sys
import time
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fnos_probe as P  # noqa: E402


def img_meta(raw):
    """不依赖 PIL，解析 PNG / JPEG / WebP / GIF 头部尺寸。返回 (fmt, w, h)"""
    if raw[:8] == b"\x89PNG\r\n\x1a\n":
        w, h = struct.unpack(">II", raw[16:24])
        return "png", w, h
    if raw[:2] == b"\xff\xd8":
        i = 2
        while i < len(raw) - 9:
            if raw[i] != 0xFF:
                i += 1
                continue
            m = raw[i + 1]
            if m in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                h, w = struct.unpack(">HH", raw[i + 5:i + 9])
                return "jpeg", w, h
            if m in (0xD8, 0x01) or 0xD0 <= m <= 0xD7:
                i += 2
                continue
            seg = struct.unpack(">H", raw[i + 2:i + 4])[0]
            i += 2 + seg
        return "jpeg", -1, -1
    if raw[:4] == b"RIFF" and raw[8:12] == b"WEBP":
        c = raw[12:16]
        if c == b"VP8 ":
            w, h = struct.unpack("<HH", raw[26:30])
            return "webp-vp8", w & 0x3FFF, h & 0x3FFF
        if c == b"VP8L":
            b = raw[21:25]
            bits = int.from_bytes(b, "little")
            return "webp-vp8l", (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
        if c == b"VP8X":
            w = int.from_bytes(raw[24:27], "little") + 1
            h = int.from_bytes(raw[27:30], "little") + 1
            return "webp-vp8x", w, h
        return "webp?", -1, -1
    if raw[:3] == b"GIF":
        w, h = struct.unpack("<HH", raw[6:10])
        return "gif", w, h
    return ("unknown:" + raw[:8].hex(), -1, -1)


def main():
    conf = json.load(open(P.CONF, encoding="utf-8"))
    api = P.Fnos(P.normalize(conf["url"]))
    r = api.login(conf["username"], conf["password"])
    api.token = (r.get("data") or {}).get("token")
    if not api.token:
        print("登录失败")
        return 1

    out_dir = os.path.join(P.ROOT, "tools", "out", "img_probe_%s" % time.strftime("%Y%m%d-%H%M%S"))
    os.makedirs(out_dir, exist_ok=True)

    # 取第一个库的第一条内容
    libs = api.libraries().get("data") or []
    print("== 媒体库 ==")
    for lib in libs:
        cov = lib.get("poster") or ""
        covs = lib.get("posters") or []
        print(f"  {lib.get('title')!r} category={lib.get('category')} view_type={lib.get('view_type')}")
        print(f"     poster={cov!r}  posters[]={covs[:2] if isinstance(covs, list) else covs!r}")

    if not libs:
        return 0
    lib = libs[0]
    res = api.items({"ancestor_guid": lib["guid"],
                     "tags": {"type": ["Movie", "TV", "Directory", "Video"]},
                     "exclude_grouped_video": 1,
                     "sort_type": "DESC", "sort_column": "create_time",
                     "page_size": 100}, "probe_items")
    items = (res.get("data") or {}).get("list") or []
    print(f"\n== 库 {lib.get('title')!r} 前 5 条的图片字段 ==")
    for it in items[:5]:
        print(f"  {it.get('title')!r} type={it.get('type')}")
        print(f"     poster={it.get('poster')!r} size={it.get('poster_width')}x{it.get('poster_height')}")
        print(f"     posters={it.get('posters')!r} backdrops={str(it.get('backdrops'))[:80]!r}")

    target = next((it for it in items if it.get("poster")), None)
    if not target:
        print("没有带 poster 的条目")
        return 0
    path = target["poster"]
    print(f"\n== 下载对比：{target.get('title')!r} poster={path} ==")

    def get(w=None):
        full = "/v/api/v1/sys/img" + path
        q = "" if w is None else f"w={w}"
        url = api.base + full + (("?" + q) if q else "")
        headers = api._auth_headers("GET", full, q, None)
        req = urllib.request.Request(url, headers=headers, method="GET")
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        t0 = time.time()
        with urllib.request.urlopen(req, context=ctx, timeout=60) as resp:
            raw = resp.read()
            hdr = {k.lower(): v for k, v in resp.headers.items()}
        ms = int((time.time() - t0) * 1000)
        fmt, iw, ih = img_meta(raw)
        print(f"  w={str(w):>5} -> {fmt:9s} {iw}x{ih}  {len(raw)/1024:8.1f} KB  {ms:4d}ms  "
              f"ct={hdr.get('content-type')} etag={hdr.get('etag')} "
              f"cache={hdr.get('cache-control')} vary={hdr.get('vary')}")
        fn = os.path.join(out_dir, f"w{w}.bin")
        open(fn, "wb").write(raw)
        return raw, hdr

    for w in (None, 120, 192, 240, 400, 480, 800, 1920):
        try:
            get(w)
        except Exception as e:  # noqa: BLE001
            print(f"  w={w} 失败: {e}")

    # 原图本体（取 backdrops 看原始尺寸）
    bd = target.get("backdrops")
    if isinstance(bd, str) and bd:
        print(f"\n== backdrop 原图对比（{bd}）==")
        path = bd
        for w in (400, 1920):
            try:
                get(w)
            except Exception as e:  # noqa: BLE001
                print(f"  w={w} 失败: {e}")

    print(f"\n原始文件: {out_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
