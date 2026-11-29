# 生成安卓启动图标（蓝色圆底 + 白色挂锁）
import os
from PIL import Image, ImageDraw

BASE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "app", "res")

def make_icon(size):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    blue = (25, 118, 210, 255)
    white = (255, 255, 255, 255)

    # 圆形底
    d.ellipse([0, 0, size - 1, size - 1], fill=blue)

    # 锁环（上半圆弧）
    w = max(2, int(size * 0.10))
    sx, sy = size * 0.32, size * 0.16
    sw, sh = size * 0.36, size * 0.36
    d.arc([sx, sy, sx + sw, sy + sh], start=180, end=360, fill=white, width=w)

    # 锁体
    bw, bh = size * 0.54, size * 0.34
    bx, by = (size - bw) / 2, size * 0.46
    d.rectangle([bx, by, bx + bw, by + bh], fill=white)

    # 锁孔
    kr = size * 0.07
    kcx, kcy = size / 2, by + bh * 0.30
    d.ellipse([kcx - kr, kcy - kr, kcx + kr, kcy + kr], fill=blue)
    kw = kr * 0.7
    d.rectangle([kcx - kw / 2, kcy, kcx + kw / 2, by + bh * 0.72], fill=blue)
    return img

sizes = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}
for folder, s in sizes.items():
    d = os.path.normpath(os.path.join(BASE, folder))
    os.makedirs(d, exist_ok=True)
    p = os.path.join(d, "ic_launcher.png")
    make_icon(s).save(p)
    print("OK", folder, s, "px ->", p)
