#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
弹幕协议探针（danmu_api + 弹弹play 原生通道）

用法：
  1) 复制 tools/danmu.local.example.json 为 tools/danmu.local.json，填要测的东西
  2) python tools/danmu_probe.py            # danmu_api: /match + 拉弹幕
  3) python tools/danmu_probe.py match      # 只跑 danmu_api 的 /match
  4) python tools/danmu_probe.py search 关键字
  5) python tools/danmu_probe.py comment 10001

  弹弹play 原生通道（不依赖 danmu_api，App 里的主力路径）：
  6) python tools/danmu_probe.py ddp                 # 用配置里的 title/season/episode 跑完整匹配 + 拉弹幕
  7) python tools/danmu_probe.py ddp 无职转生 2 1    # 指定 剧名 季 集
  8) python tools/danmu_probe.py ddp search 关键字
  9) python tools/danmu_probe.py ddp bangumi 18104
 10) python tools/danmu_probe.py ddp comment 181040001

  ddp 段填了 username/password 就先走中转（nipaplay），否则只走免登录镜像。
  proxy 段填 http://127.0.0.1:14393 这类地址才会走代理，留空则直连。

输出：终端摘要 + tools/out/danmu/<时间戳>/ 下每个响应的原始 JSON
"""

import json
import os
import re
import sys
import urllib.parse
import urllib.request
import urllib.error
from datetime import datetime

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONF = os.path.join(ROOT, "tools", "danmu.local.json")


def normalize(url: str, token: str) -> str:
    """拼出 base：http://host:9321/{TOKEN}/api/v2"""
    s = url.strip().rstrip("/")
    if not s.startswith("http://") and not s.startswith("https://"):
        s = "http://" + s
    # 用户可能已经把 token 或 /api/v2 带进来了
    s = s.rstrip("/")
    if s.endswith("/api/v2"):
        s = s[: -len("/api/v2")].rstrip("/")
    if token:
        tail = s.rsplit("/", 1)[-1]
        if tail != token:
            s = f"{s}/{token}"
    return s + "/api/v2"


class Danmu:
    def __init__(self, base: str):
        self.base = base
        self.out_dir = os.path.join(
            ROOT, "tools", "out", "danmu", datetime.now().strftime("%Y%m%d-%H%M%S")
        )
        os.makedirs(self.out_dir, exist_ok=True)

    def get(self, path, tag, body=None, save=True):
        url = self.base + path
        req = urllib.request.Request(
            url,
            data=json.dumps(body).encode() if body else None,
            headers={"Content-Type": "application/json", "Accept": "application/json"},
            method="POST" if body else "GET",
        )
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                raw = r.read().decode("utf-8", "replace")
                status = r.status
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8", "replace")
            status = e.code
        except Exception as e:
            print(f"  [{tag}] 请求失败: {e}")
            return {"errorCode": -999, "message": str(e)}

        if save:
            with open(os.path.join(self.out_dir, f"{tag}.json"), "w", encoding="utf-8") as f:
                f.write(raw)

        try:
            j = json.loads(raw)
        except Exception:
            print(f"  [{tag}] HTTP {status} 非 JSON: {raw[:200]}")
            return {"errorCode": -998}
        print(f"  [{tag}] HTTP {status} len={len(raw)}")
        return j

    def match(self, file_name):
        return self.get("/match", "01_match", body={"fileName": file_name})

    def search_anime(self, keyword):
        q = urllib.parse.quote(keyword)
        return self.get(f"/search/anime?keyword={q}", f"02_search_{keyword}")

    def comment(self, episode_id):
        return self.get(
            f"/comment/{episode_id}?format=json&duration=true", f"03_comment_{episode_id}"
        )

    def bangumi(self, anime_id):
        return self.get(f"/bangumi/{anime_id}", f"04_bangumi_{anime_id}")


def summarize_comments(j):
    comments = j.get("comments") or []
    print(f"  count={j.get('count')} comments={len(comments)} duration={j.get('videoDuration')}")
    modes = {}
    for c in comments:
        p = str(c.get("p", "")).split(",")
        if len(p) >= 2:
            modes[p[1]] = modes.get(p[1], 0) + 1
    print(f"  模式分布（1滚动/4底部/5顶部）: {modes}")
    for c in comments[:5]:
        print(f"    p={c.get('p')!r} m={str(c.get('m'))[:30]!r} cid={c.get('cid')}")
    # 抽查 p 的段数，确认是 4 段（不是 B 站 XML 的 8 段）
    lens = {len(str(c.get("p", "")).split(",")) for c in comments}
    print(f"  p 段数集合: {lens}  （应为 {{4}}）")


# ==================== 弹弹play 原生通道 ====================
#
# 与 App 里的 data/danmu/DdpSource.kt + DanmuRepo.nativeMatch 一一对应，
# 用来在改代码之前先确认"某部番到底能不能搜到、能不能挑对集"。
#
# 优先级：填了账号 → 中转（nipaplay）→ 免登录镜像。

MIRROR_BASE = "https://api.danmaku.weeblify.app/ddp/v1?path="
RELAY_PRIMARY = "https://nipaplay.aimes-soft.com/dandanplay"
RELAY_BACKUP = "http://43.142.85.190/dandanplay"
UA = "fndanmaku-probe (Android)"
SEASON_ROMAN = ["Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ"]
SEASON_PATTERN = re.compile(r"第[0-9一二三四五六七八九十]+季|season\s*[0-9]+|[ⅠⅡⅢⅣⅤⅥ]", re.I)


def normalize_title(s: str) -> str:
    return "".join(c for c in s.lower() if c.isalnum())


def title_score(a: str, b: str) -> float:
    x, y = normalize_title(a), normalize_title(b)
    if not x or not y:
        return 0.0
    if x == y:
        return 1.0
    if x in y or y in x:
        return 0.85
    inter = len(set(x) & set(y))
    return inter / max(len(x), len(y)) * 0.8


def season_hint(title: str, season: int) -> float:
    if season <= 0:
        return 0.0
    low = title.lower()
    roman = SEASON_ROMAN[season - 1] if season <= len(SEASON_ROMAN) else None
    hit = (
        f"第{season}季" in low
        or f"season {season}" in low
        or (roman is not None and roman in title)
    )
    if hit:
        return 0.2
    return -0.4 if SEASON_PATTERN.search(title) else 0.0


def count_bonus(candidate: int, local: int) -> float:
    if local <= 0 or candidate <= 0:
        return 0.0
    diff = abs(candidate - local)
    if diff == 0:
        return 0.3
    if diff <= 1:
        return 0.15
    return -0.4 if diff >= local else -0.1


class Ddp:
    """镜像 + 中转，两个通道接口同构；失败一律返回空"""

    def __init__(self, conf: dict, out_dir: str):
        self.out_dir = out_dir
        ddp = conf.get("ddp") or {}
        self.gateway = (ddp.get("gateway") or "").strip()
        self.user = (ddp.get("username") or "").strip()
        self.password = ddp.get("password") or ""
        self.token = None
        proxy = (conf.get("proxy") or "").strip()
        if proxy:
            self.opener = urllib.request.build_opener(
                urllib.request.ProxyHandler({"http": proxy, "https": proxy})
            )
        else:
            self.opener = urllib.request.build_opener()
        self.tag_n = 0

    # ---- 通道 ----
    @property
    def relay_enabled(self) -> bool:
        return bool(self.user and self.password)

    def _gateways(self):
        gws = []
        if self.gateway:
            gws.append(self.gateway)
        gws += [RELAY_PRIMARY, RELAY_BACKUP]
        return list(dict.fromkeys(gws))

    def _raw(self, url, token=None, method="GET", body=None):
        headers = {"User-Agent": UA, "Accept": "application/json"}
        if token:
            headers["Authorization"] = f"Bearer {token}"
        data = json.dumps(body).encode() if body is not None else None
        if data is not None:
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with self.opener.open(req, timeout=30) as r:
                return r.status, r.read().decode("utf-8", "replace"), r.headers.get("Location")
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode("utf-8", "replace"), e.headers.get("Location")
        except Exception as e:
            print(f"  [net] {url[:60]}… 失败: {e}")
            return 0, None, None

    def login(self, gw):
        if not self.relay_enabled:
            return None
        code, body, _ = self._raw(
            f"{gw}/api/v2/login",
            method="POST",
            body={"userName": self.user, "password": self.password},
        )
        print(f"  [login] {gw} -> HTTP {code}")
        if code != 200 or not body:
            if body:
                print(f"    {body[:200]}")
            return None
        try:
            j = json.loads(body)
        except Exception:
            return None
        tok = j.get("token") or (j.get("data") or {}).get("token")
        if tok:
            print(f"  [login] 拿到 token（{len(tok)} 字符）")
        return tok

    def _relay_path(self, path):
        for gw in self._gateways():
            token = self.token or self.login(gw)
            if not token:
                continue
            code, body, location = self._raw(f"{gw}/api{path}", token=token)
            if code == 401:
                print("  [relay] 401，重登一次")
                self.token = None
                token = self.login(gw)
                if not token:
                    continue
                code, body, location = self._raw(f"{gw}/api{path}", token=token)
            if code == 200 and body:
                self.token = token
                self._save("relay", path, body)
                return json.loads(body)
            if 300 <= code < 400 and location:
                print(f"  [relay] {code} -> 跟 Location 取原生弹幕")
                c2, b2, _ = self._raw(location)
                if c2 == 200 and b2:
                    self._save("relay302", path, b2)
                    return json.loads(b2)
            print(f"  [relay] {gw} HTTP {code}")
        return None

    def _mirror_path(self, path):
        url = MIRROR_BASE + urllib.parse.quote(path, safe="")
        code, body, _ = self._raw(url)
        if code != 200 or not body:
            print(f"  [mirror] HTTP {code}")
            return None
        self._save("mirror", path, body)
        try:
            return json.loads(body)
        except Exception:
            return None

    def _save(self, chan, path, body):
        self.tag_n += 1
        safe = re.sub(r"[^0-9A-Za-z]+", "_", path)[:60].strip("_")
        name = f"{self.tag_n:02d}_ddp_{chan}_{safe}.json"
        with open(os.path.join(self.out_dir, name), "w", encoding="utf-8") as f:
            f.write(body)

    def fetch(self, path):
        """按优先级取：中转（有账号）→ 镜像"""
        if self.relay_enabled:
            j = self._relay_path(path)
            if j is not None:
                return j
            print("  [ddp] 中转不可用，降级镜像")
        return self._mirror_path(path)

    # ---- 三个环节 ----
    def search(self, keyword):
        if not keyword:
            return []
        j = self.fetch("/v2/search/anime?keyword=" + urllib.parse.quote(keyword)) or {}
        return j.get("animes") or []

    def bangumi(self, anime_id):
        j = self.fetch(f"/v2/bangumi/{anime_id}") or {}
        return (j.get("bangumi") or {})

    def comments(self, episode_id):
        path = f"/v2/comment/{episode_id}?from=0&withRelated=true&chConvert=0"
        return self.fetch(path) or {}

    # ---- 复刻 App 的匹配算法 ----
    def match(self, title, season, episode, local_count=0):
        print(f"== 剧名搜索 title={title!r} season={season} episode={episode} 本季集数={local_count} ==")
        keywords = [title]
        if season > 1:
            keywords.append(f"{title} 第{season}季")
        for kw in keywords:
            hits = self.search(kw)
            print(f"  搜索 {kw!r} -> {len(hits)} 条")
            ranked = sorted(
                ((h, title_score(h.get("animeTitle", ""), title) + season_hint(h.get("animeTitle", ""), season)) for h in hits),
                key=lambda x: -x[1],
            )
            ranked = [r for r in ranked if r[1] >= 0.6][:3]
            best = None
            for anime, base in ranked:
                info = self.bangumi(anime.get("animeId"))
                eps = info.get("episodes") or []
                ep = next((e for e in eps if str(e.get("episodeNumber")) == str(episode)), None)
                if ep is None and len(eps) >= episode:
                    ep = eps[episode - 1]
                if ep is None:
                    print(f"    x {str(anime.get('animeTitle'))[:34]:36s} base={base:.2f} 无第{episode}集")
                    continue
                score = base + count_bonus(len(eps), local_count)
                print(f"    · {str(anime.get('animeTitle'))[:34]:36s} base={base:.2f} eps={len(eps):3d} -> {score:.2f} "
                      f"episodeId={ep.get('episodeId')} epTitle={str(ep.get('episodeTitle'))[:16]!r}")
                if best is None or score > best[1]:
                    best = ((anime, ep), score)
            if best:
                anime, ep = best[0]
                print(f"  ✅ 选中: {anime.get('animeTitle')} / {ep.get('episodeTitle')} (episodeId={ep.get('episodeId')})")
                return ep.get("episodeId")
        print("  ❌ 没搜到可用的集")
        return None


def run_ddp(conf):
    """弹弹play 原生通道的各种子命令：匹配 / 搜索 / 详情 / 弹幕"""
    out_dir = os.path.join(
        ROOT, "tools", "out", "danmu", datetime.now().strftime("%Y%m%d-%H%M%S")
    )
    os.makedirs(out_dir, exist_ok=True)
    api = Ddp(conf, out_dir)
    print(f"通道: {'中转 → 镜像' if api.relay_enabled else '仅镜像（没填 ddp 账号）'}")
    print(f"原始输出: {out_dir}\n")

    sub = sys.argv[2] if len(sys.argv) > 2 else "match"
    title = conf.get("title") or ""
    season = int(conf.get("season") or 1)
    episode = int(conf.get("episode") or 1)
    local_count = int(conf.get("episodeCount") or 0)

    if sub == "search":
        kw = sys.argv[3] if len(sys.argv) > 3 else title
        print(f"== /v2/search/anime keyword={kw} ==")
        for a in api.search(kw)[:10]:
            print(f"    animeId={a.get('animeId')} eps={a.get('episodeCount')} "
                  f"title={str(a.get('animeTitle'))[:40]!r}")
        return 0

    if sub == "bangumi":
        if len(sys.argv) <= 3:
            print("用法: python tools/danmu_probe.py ddp bangumi <animeId>")
            return 1
        info = api.bangumi(int(sys.argv[3]))
        print(f"== bangumi {sys.argv[3]}  title={info.get('animeTitle')!r} ==")
        for e in (info.get("episodes") or [])[:30]:
            print(f"    episodeId={e.get('episodeId')} number={e.get('episodeNumber')} "
                  f"title={str(e.get('episodeTitle'))[:24]!r}")
        return 0

    if sub == "comment":
        if len(sys.argv) <= 3:
            print("用法: python tools/danmu_probe.py ddp comment <episodeId>")
            return 1
        j = api.comments(int(sys.argv[3]))
        print(f"== comment {sys.argv[3]} ==")
        summarize_comments(j)
        return 0

    # 默认：完整走一遍 App 的匹配流程。argv = [脚本, ddp, 剧名, 季, 集]
    if len(sys.argv) >= 4:
        title = sys.argv[2]
        season = int(sys.argv[3])
        episode = int(sys.argv[4]) if len(sys.argv) > 4 else 1
    if not title:
        print("配置里 title 为空，或写成：python tools/danmu_probe.py ddp <剧名> <季> <集>")
        return 1
    eid = api.match(title, season, episode, local_count)
    if not eid:
        return 1
    print(f"\n== comment {eid} ==")
    summarize_comments(api.comments(eid))
    return 0


def main():
    if not os.path.exists(CONF):
        print(f"缺少配置文件：{CONF}")
        print("把 tools/danmu.local.example.json 复制一份改名，填 url/token/fileName。")
        return 1

    with open(CONF, encoding="utf-8") as f:
        conf = json.load(f)

    mode = sys.argv[1] if len(sys.argv) > 1 else "all"

    # 弹弹play 原生通道（不碰 danmu_api）
    if mode == "ddp":
        return run_ddp(conf)

    base = normalize(conf.get("url", ""), conf.get("token", ""))
    api = Danmu(base)

    print(f"base: {base}")
    print(f"原始输出: {api.out_dir}\n")

    if mode in ("all", "match"):
        fname = conf.get("fileName", "")
        if not fname:
            print("配置里 fileName 为空")
            return 1
        print(f"== /match  fileName={fname!r} ==")
        j = api.match(fname)
        print(f"  errorCode={j.get('errorCode')} success={j.get('success')} isMatched={j.get('isMatched')}")
        matches = j.get("matches") or []
        for m in matches[:5]:
            print(f"    episodeId={m.get('episodeId')} animeId={m.get('animeId')} "
                  f"type={m.get('type')} shift={m.get('shift')} "
                  f"anime={str(m.get('animeTitle'))[:24]!r} ep={str(m.get('episodeTitle'))[:16]!r}")
        if not matches:
            print("    没有匹配结果，检查 fileName 是否是真实文件名（file_stream.file_name）")

        if mode == "all" and matches:
            eid = matches[0].get("episodeId")
            print(f"\n== /comment/{eid} ==")
            summarize_comments(api.comment(eid))

    elif mode == "search":
        kw = sys.argv[2] if len(sys.argv) > 2 else conf.get("fileName", "")
        print(f"== /search/anime keyword={kw} ==")
        j = api.search_anime(kw)
        animes = j.get("animes") or j.get("data") or []
        if isinstance(animes, dict):
            animes = animes.get("animes", [])
        for a in animes[:5]:
            print(f"    animeId={a.get('animeId')} title={str(a.get('animeTitle'))[:30]!r} "
                  f"type={a.get('type')}")

    elif mode == "comment":
        eid = sys.argv[2] if len(sys.argv) > 2 else None
        if not eid:
            print("用法: python tools/danmu_probe.py comment <episodeId>")
            return 1
        print(f"== /comment/{eid} ==")
        summarize_comments(api.comment(eid))

    return 0


if __name__ == "__main__":
    sys.exit(main())
