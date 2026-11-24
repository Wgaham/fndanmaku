#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
飞牛影视协议探针（M0/M1 实测工具）

用法：
  1) 复制 tools/fnos.local.example.json 为 tools/fnos.local.json，填自己的 NAS 地址与账号
  2) python tools/fnos_probe.py            # 跑全链路，抓取真实响应
  3) python tools/fnos_probe.py libs       # 只列媒体库
  4) python tools/fnos_probe.py items      # 对比 item/list 三种请求形态
  5) python tools/fnos_probe.py subs 天才王子   # 外挂字幕：列 subtitle_streams 并下载原始字幕文件

输出：终端摘要 + tools/out/<时间戳>/ 下每个请求的原始 JSON（这是判断字段的唯一依据）
"""

import json
import os
import sys
import time
import ssl
import hashlib
import random
import urllib.request
import urllib.error
from datetime import datetime

API_KEY = "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh"
API_SECRET = "16CCEB3D-AB42-077D-36A1-F355324E4237"
DEFAULT_PORT = 5666

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONF = os.path.join(ROOT, "tools", "fnos.local.json")


def md5(s: str) -> str:
    return hashlib.md5(s.encode("utf-8")).hexdigest()


def normalize(url: str) -> str:
    s = url.strip().rstrip("/")
    if not s:
        raise SystemExit("配置里的 url 为空")
    if not (s.startswith("http://") or s.startswith("https://")):
        s = "http://" + s
    scheme, rest = s.split("://", 1)
    slash = rest.find("/")
    authority = rest if slash < 0 else rest[:slash]
    tail = "" if slash < 0 else rest[slash:]
    if ":" not in authority:
        authority += f":{DEFAULT_PORT}"
    s = f"{scheme}://{authority}{tail}".rstrip("/")
    if s.endswith("/v"):
        s = s[:-2].rstrip("/")
    return s


class Fnos:
    def __init__(self, base: str):
        self.base = base
        self.token = None
        self.out_dir = os.path.join(
            ROOT, "tools", "out", datetime.now().strftime("%Y%m%d-%H%M%S")
        )
        os.makedirs(self.out_dir, exist_ok=True)

    def _auth_headers(self, method, full_path, query, body_text):
        body_md5 = md5(query or "") if method == "GET" else md5(body_text or "")
        nonce = random.randint(100000, 999999)
        ts = int(time.time() * 1000)
        sign = md5(f"{API_KEY}_{full_path}_{nonce}_{ts}_{body_md5}_{API_SECRET}")
        headers = {
            "Content-Type": "application/json",
            "Authx": f"nonce={nonce}&timestamp={ts}&sign={sign}",
            "Cookie": "mode=relay",
            "x-trim-client": "web",
            "x-trim-client-version": "608",
        }
        if self.token:
            headers["Authorization"] = self.token
        return headers

    def call(self, method, path, query=None, body=None, tag=None, save=True):
        """path 形如 api/v1/xxx，最终请求 {base}/v/{path}"""
        full_path = "/v/" + path.lstrip("/")
        url = self.base + full_path
        if query:
            url += "?" + query

        body_text = None
        if body is not None:
            body_text = json.dumps(body, ensure_ascii=False, separators=(",", ":"))

        headers = self._auth_headers(method, full_path, query, body_text)

        data = body_text.encode("utf-8") if body_text else None
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE

        name = tag or path.replace("/", "_")
        try:
            with urllib.request.urlopen(req, context=ctx, timeout=30) as resp:
                raw = resp.read().decode("utf-8", "replace")
                status = resp.status
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8", "replace")
            status = e.code
        except Exception as e:  # 网络错误直接告诉人
            print(f"  [{name}] 请求失败: {e}")
            return {"code": -999, "msg": str(e)}

        if save:
            with open(os.path.join(self.out_dir, f"{name}.json"), "w", encoding="utf-8") as f:
                if body is not None:
                    f.write("// request body: " + body_text + "\n")
                f.write(raw)

        try:
            j = json.loads(raw)
        except Exception:
            print(f"  [{name}] HTTP {status} 非 JSON: {raw[:200]}")
            return {"code": -998, "msg": raw[:200]}

        print(f"  [{name}] HTTP {status} code={j.get('code')} msg={j.get('msg')!r}")
        return j

    # ---------- 业务 ----------

    def login(self, username, password):
        return self.call(
            "POST", "api/v1/login",
            body={"app_name": "trimemedia-web", "username": username,
                  "password": password, "nonce": str(random.randint(100000, 999999))},
            tag="01_login",
        )

    def libraries(self):
        return self.call("GET", "api/v1/mediadb/list", tag="02_mediadb_list")

    def items(self, body, tag):
        return self.call("POST", "api/v1/item/list", body=body, tag=tag)

    def seasons(self, guid):
        return self.call("GET", f"api/v1/season/list/{guid}", tag=f"season_{guid[:8]}")

    def episodes(self, guid):
        return self.call("GET", f"api/v1/episode/list/{guid}", tag=f"episode_{guid[:8]}")

    def play_info(self, guid):
        return self.call("POST", "api/v1/play/info",
                         body={"item_guid": guid}, tag=f"playinfo_{guid[:8]}")

    def stream(self, media_guid):
        return self.call("POST", "api/v1/stream",
                         body={"header": {"User-Agent": ["Mozilla/5.0 probe"]},
                               "level": 1, "media_guid": media_guid,
                               "ip": md5(self.base),
                               "nonce": str(random.randint(100000, 999999))},
                         tag=f"stream_{media_guid[:8]}")

    def fetch_bytes(self, path, tag):
        """GET 二进制（外挂字幕 subtitle/dl 用）：不走 JSON 解析，原样落盘"""
        full_path = "/v/" + path.lstrip("/")
        headers = self._auth_headers("GET", full_path, "", None)
        req = urllib.request.Request(self.base + full_path, headers=headers, method="GET")
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        with urllib.request.urlopen(req, context=ctx, timeout=30) as resp:
            raw = resp.read()
            status = resp.status
        with open(os.path.join(self.out_dir, tag), "wb") as f:
            f.write(raw)
        print(f"  [{tag}] HTTP {status} {len(raw)} 字节")
        return raw


def brief(item):
    keys = ("guid", "title", "tv_title", "parent_title", "type", "season_number",
            "episode_number", "watched", "ts", "duration", "poster")
    return {k: item.get(k) for k in keys if k in item}


def shape(obj, depth=0, max_depth=2):
    """打印 JSON 结构骨架，用来快速看清 data 是数组还是 {list:...}"""
    pad = "  " * depth
    if isinstance(obj, dict):
        for k, v in obj.items():
            if isinstance(v, (dict, list)) and depth < max_depth:
                print(f"{pad}{k}: {type(v).__name__}[{len(v)}]")
                shape(v[0] if isinstance(v, list) and v else v, depth + 1, max_depth)
            else:
                print(f"{pad}{k}: {type(v).__name__} = {str(v)[:60]}")
    elif isinstance(obj, list):
        if obj:
            shape(obj[0], depth, max_depth)


def main():
    if not os.path.exists(CONF):
        print(f"缺少配置文件：{CONF}")
        print("把 tools/fnos.local.example.json 复制一份改名，填上地址和账号密码。")
        return 1

    with open(CONF, encoding="utf-8") as f:
        conf = json.load(f)

    base = normalize(conf["url"])
    api = Fnos(base)
    mode = sys.argv[1] if len(sys.argv) > 1 else "all"

    print(f"目标: {base}")
    print(f"原始输出: {api.out_dir}\n")

    print("== 登录 ==")
    r = api.login(conf["username"], conf["password"])
    token = (r.get("data") or {}).get("token")
    if not token:
        print("登录失败，后面的没法跑")
        return 1
    api.token = token
    print(f"  token: {token[:12]}...")

    if mode in ("all", "libs"):
        print("\n== 媒体库 mediadb/list ==")
        r = api.libraries()
        data = r.get("data")
        print(f"  data 类型: {type(data).__name__}")
        libs = data if isinstance(data, list) else (data or {}).get("list", [])
        for lib in libs[:10]:
            print(f"  - {lib.get('title')!r} guid={lib.get('guid')} category={lib.get('category')} "
                  f"view_type={lib.get('view_type')}")
        if libs:
            print("  首条完整结构：")
            shape(libs[0], 1)

    if mode in ("all", "items"):
        libs = ((api.libraries().get("data")) or [])
        if not libs:
            return 0
        print("\n== item/list 请求形态对比 ==")
        print("  判断标准：不同媒体库应当返回不同结果；若两个库结果完全一致，说明这个形态没起到归属作用\n")

        def variants_for(guid):
            return {
                "15_items_guid": {
                    "guid": guid, "exclude_grouped_video": 1,
                    "sort_type": "DESC", "sort_column": "create_time", "page_size": 50,
                },
                "16_items_ancestor_guid": {
                    "ancestor_guid": guid, "exclude_grouped_video": 1,
                    "sort_type": "DESC", "sort_column": "create_time", "page_size": 50,
                },
                "17_items_guid_tags": {
                    "guid": guid,
                    "tags": {"type": ["Movie", "TV", "Directory", "Video", "Episode"]},
                    "exclude_grouped_video": 1,
                    "sort_type": "DESC", "sort_column": "create_time", "page_size": 50,
                },
                "18_items_guid_paged": {
                    "guid": guid, "exclude_grouped_video": 1,
                    "sort_type": "DESC", "sort_column": "create_time",
                    "page": 1, "page_size": 50,
                },
            }

        first_guids = {}
        for idx, lib in enumerate(libs[:2]):
            print(f"-- 库[{idx}] {lib.get('title')!r} guid={lib.get('guid')} --")
            for tag, body in variants_for(lib["guid"]).items():
                r = api.items(body, f"{tag}_lib{idx}")
                data = r.get("data") or {}
                lst = data.get("list") if isinstance(data, dict) else data
                lst = lst or []
                guids = frozenset(it.get("guid") for it in lst)
                if idx == 0:
                    first_guids[tag] = guids
                else:
                    same = "  ⚠️ 与库0结果完全相同" if first_guids.get(tag) == guids else "  ✅ 与库0不同"
                    print(f"   {tag}: {len(lst)} 条{same}")
                if idx == 0:
                    print(f"   {tag}: {len(lst)} 条")
                    for it in lst[:3]:
                        b = brief(it)
                        print(f"      {b.get('title')!r} type={b.get('type')} "
                              f"parent={b.get('parent_title')!r} "
                              f"S{b.get('season_number')}E{b.get('episode_number')}")

        # 第一个库的首条，展开结构，看 DTO 要不要补字段
        r = api.items(variants_for(libs[0]["guid"])["15_items_guid"], "19_items_detail")
        data = r.get("data") or {}
        lst = data.get("list") if isinstance(data, dict) else data
        if lst:
            print("\n  首条完整结构（用来核对 DTO 字段）：")
            shape(lst[0], 2, 2)

    if mode in ("all", "subs"):
        kw = sys.argv[2] if len(sys.argv) > 2 else "天才王子"
        print(f"\n== 外挂字幕探查（剧名关键词 {kw!r}）==")
        libs = api.libraries().get("data") or []
        lib = next((l for l in libs if "动画" in (l.get("title") or "")), None) or (libs[0] if libs else None)
        if not lib:
            print("  没有媒体库，跳过")
            return 0
        r = api.items({"ancestor_guid": lib["guid"],
                       "tags": {"type": ["Movie", "TV", "Directory", "Video"]},
                       "exclude_grouped_video": 1,
                       "sort_type": "DESC", "sort_column": "create_time",
                       "page_size": 50}, "20_subs_items")
        data = r.get("data") or {}
        lst = data.get("list") if isinstance(data, dict) else data
        lst = lst or []
        target = next((it for it in lst if kw in (it.get("title") or "")), None)
        if not target:
            print(f"  库 {lib.get('title')!r} 里没找到 {kw!r}；现有条目：")
            for it in lst[:30]:
                print("   -", it.get("title"))
            return 0
        print(f"  命中: {target.get('title')!r} type={target.get('type')} guid={target.get('guid')}")

        # 剧集 → 每季的集列表；电影直接用自己
        eps = [target]
        if target.get("type") == "TV":
            eps = []
            for s in (api.seasons(target["guid"]).get("data") or []):
                eps.extend(api.episodes(s["guid"]).get("data") or [])
        if not eps:
            print("  没有可播放的集")
            return 0
        ep = eps[0]
        print(f"  取第一集: {ep.get('title')!r} S{ep.get('season_number')}E{ep.get('episode_number')}")
        info = api.play_info(ep["guid"]).get("data") or {}
        st = api.stream(info.get("media_guid")).get("data") or {}
        subs = st.get("subtitle_streams") or []
        print(f"  subtitle_streams 共 {len(subs)} 条：")
        for s in subs:
            print("   ", {k: s.get(k) for k in
                          ("guid", "title", "language", "codec_name", "is_external", "is_default")})
        ext = [s for s in subs if s.get("is_external") in (1, True, "1")]
        print(f"  其中 is_external 的 {len(ext)} 条")
        for i, s in enumerate(ext):
            tag = f"sub_{i}_{str(s.get('guid'))[:8]}.bin"
            try:
                raw = api.fetch_bytes(f"api/v1/subtitle/dl/{s['guid']}", tag)
            except Exception as e:
                print("    下载失败:", e)
                continue
            head = raw[:512]
            enc = "?"
            for name in ("utf-8-sig", "utf-8", "gb18030", "utf-16"):
                try:
                    head.decode(name)
                    enc = name
                    break
                except Exception:
                    pass
            print(f"    第{i}条 {s.get('title')!r} 疑似编码={enc}")
            print("     前 160 字:", head.decode(enc, "replace")[:160].replace("\n", "\\n"))

    return 0


if __name__ == "__main__":
    sys.exit(main())
