#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
肥牛Player 启动图标生成器（2026-11-03）

设计：一盘「肥牛卷」的横截面当主形——大理石纹的红色肉卷螺旋，中间嵌一个白色播放三角。
      背景是深炭色 + 暗红渐晕，整体是"播放器 + 肥牛"的合体。

为什么用脚本而不是手绘 PNG：
  - 五套密度（mdpi~xxxhdpi）× 普通/圆形/自适应前景 = 一堆文件，手改一次要重出全部；
  - 颜色/半径/螺旋圈数都是参数，改一行重跑即可。

用法：python tools/make_icon.py
输出：app/src/main/res/mipmap-*/ic_launcher*.png、drawable/ic_launcher_foreground.png
"""
import math
import os

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")

# ---------- 配色 ----------
BG_INNER = (58, 20, 22)      # 背景中心：暗红
BG_OUTER = (16, 14, 16)      # 背景边缘：近黑
MEAT = (198, 45, 48)         # 瘦肉红
MEAT_DARK = (150, 28, 34)    # 肉阴影
FAT = (246, 231, 210)        # 脂肪米白
TRI = (255, 255, 255)        # 播放三角
SHADOW = (0, 0, 0, 90)

# ---------- 几何（相对于 1024 画布） ----------
S = 1024                      # 超采样画布
CX = CY = S / 2
ROLL_R = 300                  # 肉卷半径
SPIRAL_TURNS = 3.2            # 螺旋圈数
FAT_W = 34                    # 脂肪带宽
TRI_W, TRI_H = 212, 240       # 三角宽高


def spiral_points(r0, r1, turns, cx, cy, steps=3000, wobble=0.0, seed=0):
    """
    螺旋采样点。wobble 让半径带正弦扰动——真实的肥牛卷边缘不是规整圆形，
    不加扰动就会画成一个"靶心"（第一版就是这么翻车的）。
    """
    pts = []
    total = turns * 2 * math.pi
    for i in range(steps + 1):
        t = total * i / steps
        r = r0 + (r1 - r0) * (i / steps)
        if wobble:
            # 两个不同频率叠加，避免出现单一周期的小波浪
            r += wobble * (math.sin(t * 2.3 + seed) * 0.65 + math.sin(t * 5.7 + seed * 2) * 0.35)
        pts.append((cx + r * math.cos(t), cy + r * math.sin(t)))
    return pts


def draw_roll(size, cx, cy, roll_r, ss=4):
    """返回一张 size×size、带肥牛卷（含播放三角）的 RGBA 图，透明底。"""
    W = size * ss
    img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    k = W / S

    rcx, rcy, rr = cx * k, cy * k, roll_r * k

    # 外圈：脂肪边（卷的最外层是一层皮/脂肪，先铺一层米白做轮廓）
    d.ellipse([rcx - rr, rcy - rr, rcx + rr, rcy + rr], fill=FAT)
    # 里面是瘦肉主体
    meat_r = rr * 0.955
    d.ellipse([rcx - meat_r, rcy - meat_r, rcx + meat_r, rcy + meat_r], fill=MEAT)

    # 肉纹：一圈圈螺旋的脂肪带。fat_w 比"每圈间距"细一半左右，
    # 这样肉多脂少，才是肥牛卷而不是年轮。
    fat_w = 21 * k
    turns = 3.0
    r_start, r_end = rr * 0.14, rr * 0.90
    wob = 4.5 * k  # 半径扰动，制造手工卷的不规整

    # 脂肪带（主）：每条之间留出肉色
    for pass_i, (amp, width_scale) in enumerate(((1.0, 1.0),)):
        pts = spiral_points(
            r_start, r_end, turns, rcx, rcy,
            wobble=wob * amp, seed=0.7 * pass_i,
        )
        d.line(pts, fill=FAT, width=int(fat_w * width_scale), joint="curve")

    # 每条脂肪带靠内侧压一道浅阴影，让"卷"有厚度
    shadow_pts = spiral_points(
        r_start + fat_w * 0.55, r_end + fat_w * 0.55, turns, rcx, rcy,
        wobble=wob, seed=0.7,
    )
    d.line(shadow_pts, fill=(178, 58, 60), width=max(2, int(fat_w * 0.30)), joint="curve")

    # 中心的脂肪卷芯
    cr = rr * 0.16
    d.ellipse([rcx - cr, rcy - cr, rcx + cr, rcy + cr], fill=FAT)

    # 顶部偏左打一点高光（整体有个光源方向，不是死平）
    hi = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    ImageDraw.Draw(hi).ellipse(
        [rcx - rr * 0.85, rcy - rr * 1.02, rcx + rr * 0.25, rcy + rr * 0.15],
        fill=(255, 240, 225, 26),
    )
    img = Image.alpha_composite(img, hi.filter(ImageFilter.GaussianBlur(40 * k)))

    # 把螺旋裁进圆里：不裁的话螺旋尾巴会戳出轮廓，看着像画歪了
    mask = Image.new("L", (W, W), 0)
    ImageDraw.Draw(mask).ellipse(
        [rcx - rr + 2 * k, rcy - rr + 2 * k, rcx + rr - 2 * k, rcy + rr - 2 * k], fill=255
    )
    clipped = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    clipped.paste(img, (0, 0), mask)
    img = clipped

    # 外轮廓细线收边
    d = ImageDraw.Draw(img)
    d.ellipse(
        [rcx - rr, rcy - rr, rcx + rr, rcy + rr],
        outline=(120, 22, 26, 200), width=max(2, int(4 * k)),
    )

    # 播放三角：整体几何居中，再往右挪一点点（视觉居中）
    tw, th = TRI_W * k, TRI_H * k
    # 三角的视觉重心在 x 的 1/3 处，按重心对齐才是"看起来居中"
    tx = rcx - tw / 3
    ty = rcy
    tri = [
        (tx, ty - th / 2),
        (tx, ty + th / 2),
        (tx + tw, ty),
    ]

    # 三角的投影（只有投影，不加暗晕——暗晕会把中间的脂肪纹糊掉，整块变面饼）
    sh = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    ImageDraw.Draw(sh).polygon(
        [(x + 7 * k, y + 9 * k) for (x, y) in tri], fill=(0, 0, 0, 130)
    )
    img = Image.alpha_composite(img, sh.filter(ImageFilter.GaussianBlur(10 * k)))

    # 白色三角 + 暗红描边：描边负责把三角从米白脂肪带里"抠"出来，比暗晕干净
    d = ImageDraw.Draw(img)
    d.polygon(tri, fill=(60, 14, 16, 255))
    inner = [
        (tx + 5 * k, ty - th / 2 + 7 * k),
        (tx + 5 * k, ty + th / 2 - 7 * k),
        (tx + tw - 9 * k, ty),
    ]
    d.polygon(inner, fill=TRI)

    return img.resize((size, size), Image.LANCZOS)


def background(size, ss=2):
    """深炭 → 暗红的径向渐晕"""
    W = size * ss
    img = Image.new("RGB", (W, W), BG_OUTER)
    px = img.load()
    cx = cy = W / 2
    maxd = math.hypot(cx, cy)
    for y in range(W):
        for x in range(W):
            t = math.hypot(x - cx, y - cy) / maxd
            t = min(1.0, t) ** 0.85
            px[x, y] = tuple(
                int(BG_INNER[i] + (BG_OUTER[i] - BG_INNER[i]) * t) for i in range(3)
            )
    return img.resize((size, size), Image.LANCZOS)


def shape_mask(size, kind, ss=4):
    """圆角方形 / 圆形 遮罩（Android 会再叠一层自己的形状，这里只是 legacy 图标用）"""
    W = size * ss
    m = Image.new("L", (W, W), 0)
    d = ImageDraw.Draw(m)
    if kind == "round":
        d.ellipse([0, 0, W - 1, W - 1], fill=255)
    else:
        d.rounded_rectangle([0, 0, W - 1, W - 1], radius=int(W * 0.22), fill=255)
    return m.resize((size, size), Image.LANCZOS)


def legacy_icon(size, kind):
    """带背景的完整图标（Android 7.x 用，7.1+ 走自适应图标）"""
    bg = background(size).convert("RGBA")
    roll = draw_roll(size, CX, CY, ROLL_R * 0.99)
    out = Image.alpha_composite(bg, roll)
    out.putalpha(shape_mask(size, kind))
    return out


def adaptive_foreground(size):
    """
    自适应图标前景：108dp 画布里只有中间 66dp 是安全区，
    所以内容半径要缩到约 66/108 ≈ 0.61 倍，避免被系统裁掉。
    """
    return draw_roll(size, CX, CY, ROLL_R * 0.61)


DENSITIES = {
    "mdpi": 1,
    "hdpi": 1.5,
    "xhdpi": 2,
    "xxhdpi": 3,
    "xxxhdpi": 4,
}


def main():
    for dpi, scale in DENSITIES.items():
        d = os.path.join(RES, f"mipmap-{dpi}")
        os.makedirs(d, exist_ok=True)

        # 1) Android 7.x 的普通图标（7.1+ 走 mipmap-anydpi-v26 的自适应图标）
        for kind, name in (("square", "ic_launcher"), ("round", "ic_launcher_round")):
            size = int(48 * scale)
            legacy_icon(size, kind).save(os.path.join(d, f"{name}.png"))
            old_file = os.path.join(d, f"{name}.webp")
            if os.path.exists(old_file):
                os.remove(old_file)

        # 2) 自适应图标的前景/背景：108dp × 密度，各放各的 mipmap 目录
        fg_size = int(108 * scale)
        adaptive_foreground(fg_size).save(
            os.path.join(d, "ic_launcher_foreground.png")
        )
        background(fg_size).save(os.path.join(d, "ic_launcher_background.png"))
        print(f"{dpi}: legacy {int(48*scale)}px, adaptive {fg_size}px")

    print("done")


if __name__ == "__main__":
    main()
