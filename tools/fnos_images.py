#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一次性脚本：找「冰果」这个条目，把它的所有图片字段下载下来，用来判断参考图的大图是哪张。

用法：python tools/fnos_images.py 冰果
输出：tools/out/img_<关键词>/ 下的图片 + 终端打印的字段清单
"""
import json
import os
import sys
import urllib.request
import ssl

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fnos_probe as P  # noqa: E402

IMG_KEYS = ("poster", "posters", "backdrop", "backdrops", "thumb", "thumbs",
            "fanart", "still", "image", "cover", "logo")


def pick_images(obj, prefix=""):
    """递归找出所有像图片路径的字段"""
    out = {}
    if isinstance(obj, dict):
        for k, v in obj.items():
            key = f"{prefix}{k}"
            if any(s in k.lower() for s in IMG_KEYS):
                if isinstance(v, str) and v.startswith("/"):
                    out[key] = v
                elif isinstance(v, list) and v and isinstance(v[0], str) and v[0].startswith("/"):
                    out[key + "[]"] = v[0]
            if isinstance(v, (dict, list)):
                out.update(pick_images(v, prefix + k + "."))
    elif isinstance(obj, list):
        for i, v in enumerate(obj[:3]):
            out.update(pick_images(v, f"{prefix}[{i}]."))
    return out


def main():
    kw = sys.argv[1] if len(sys.argv) > 1 else "冰果"
    conf = json.load(open(P.CONF, encoding="utf-8"))
    api = P.Fnos(P.normalize(conf["url"]))
    r = api.login(conf["username"], conf["password"])
    api.token = (r.get("data") or {}).get("token")
    if not api.token:
        print("登录失败")
        return 1

    out_dir = os.path.join(P.ROOT, "tools", "out", f"img_{kw}")
    os.makedirs(out_dir, exist_ok=True)

    libs = api.libraries().get("data") or []
    target = None
    for lib in libs:
        r = api.items({"ancestor_guid": lib["guid"],
                       "tags": {"type": ["Movie", "TV", "Directory", "Video"]},
                       "exclude_grouped_video": 1,
                       "sort_type": "DESC", "sort_column": "create_time",
                       "page_size": 100}, f"lib_{lib['guid'][:6]}")
        lst = (r.get("data") or {}).get("list") or []
        for it in lst:
            if kw in (it.get("title") or "") or kw in (it.get("tv_title") or ""):
                print(f"命中: {it.get('title')!r} type={it.get('type')} guid={it.get('guid')} "
                      f"库={lib.get('title')!r}")
                target = it
                break
        if target:
            break

    if not target:
        print("没找到，可用标题样本：")
        for lib in libs:
            r = api.items({"ancestor_guid": lib["guid"],
                           "tags": {"type": ["Movie", "TV", "Directory", "Video"]},
                           "exclude_grouped_video": 1, "page_size": 50}, None)
            for it in ((r.get("data") or {}).get("list") or [])[:10]:
                print("  -", it.get("title"))
        return 0

    print("\n== 条目自身的图片字段 ==")
    for k, v in pick_images(target).items():
        print(f"  {k}: {v}")
    print(f"  poster 尺寸: {target.get('poster_width')}x{target.get('poster_height')}")

    def save(path_field, name):
        url = api.base + "/v/api/v1/sys/img" + path_field + "?w=1920"
        full = "/v/api/v1/sys/img" + path_field
        headers = api._auth_headers("GET", full, "w=1920", None)
        req = urllib.request.Request(url, headers=headers, method="GET")
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        with urllib.request.urlopen(req, context=ctx, timeout=30) as resp:
            raw = resp.read()
        fn = os.path.join(out_dir, name + ".img")
        open(fn, "wb").write(raw)
        print(f"  下载 {name}: {len(raw)//1024} KB -> {fn}")

    for k, v in pick_images(target).items():
        save(v, "item_" + k.replace(".", "_").replace("[]", ""))

    # 季 / 集 的图片
    if target.get("type") == "TV":
        seasons = api.seasons(target["guid"]).get("data") or []
        print(f"\n== 季 {len(seasons)} 个 ==")
        for i, s in enumerate(seasons):
            print(f"  [{i}] {s.get('title')!r} poster={s.get('poster')!r}")
            if s.get("poster"):
                save(s["poster"], f"season{i}_poster")
            eps = api.episodes(s["guid"]).get("data") or []
            print(f"      集数 {len(eps)}")
            for j, ep in enumerate(eps[:4]):
                print(f"      ep{j} {ep.get('title')!r} poster={ep.get('poster')!r} "
                      f"{ep.get('poster_width')}x{ep.get('poster_height')}")
                if ep.get("poster"):
                    save(ep["poster"], f"s{i}_ep{j}_poster")
    else:
        print("不是 TV，跳过季/集")

    return 0


if __name__ == "__main__":
    sys.exit(main())
