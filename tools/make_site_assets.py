# 生成官网配图：APP 界面示意图（按 activity_main.xml 布局 1:1 渲染）+ 功能原理图
# v2：修正文字锚点（左对齐/右对齐）、按钮固定底部（与真实布局一致）、补充第三台设备
import os
import shutil
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
DOCS = os.path.normpath(os.path.join(HERE, "..", "docs"))
ASSETS = os.path.join(DOCS, "assets")
os.makedirs(ASSETS, exist_ok=True)

FONT_BOLD = "C:/Windows/Fonts/msyhbd.ttc"
FONT_REG = "C:/Windows/Fonts/msyh.ttc"

def font(size, bold=True):
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size)

BLUE = (25, 118, 210)
BLUE_BG = (227, 242, 253)
SEL_BG = (187, 222, 251)
TEAL = (0, 137, 123)
RED = (211, 47, 47)
ORANGE = (245, 124, 0)
DARK = (34, 34, 34)
GRAY = (136, 136, 136)
LIGHT_GRAY = (224, 224, 224)
GREEN = (46, 125, 50)

def text_l(d, xy, s, f, fill):  # 左对齐
    d.text(xy, s, font=f, fill=fill, anchor="lm")

def text_r(d, xy, s, f, fill):  # 右对齐
    d.text(xy, s, font=f, fill=fill, anchor="rm")

def text_c(d, xy, s, f, fill):  # 居中
    d.text(xy, s, font=f, fill=fill, anchor="mm")

# ---------------- 1. APP 界面示意图（375x860 逻辑 @2x = 750x1720） ----------------
# 与 activity_main.xml 一致：标题顶部、ListView 弹性占中、2x2 按钮+提示固定底部

W, H = 750, 1720
img = Image.new("RGB", (W, H), (255, 255, 255))
d = ImageDraw.Draw(img)
PAD = 24

# 状态栏
d.rectangle([0, 0, W, 50], fill=(245, 245, 245))
text_l(d, (36, 25), "12:30", font(26, False), DARK)
# 电池（外框+电量+正极凸头）
d.rounded_rectangle([W - 84, 15, W - 40, 37], radius=5, outline=DARK, width=3)
d.rectangle([W - 80, 19, W - 56, 33], fill=DARK)
d.rectangle([W - 38, 21, W - 32, 31], fill=DARK)
text_r(d, (W - 96, 26), "5G", font(22, False), DARK)

# 标题
text_c(d, (W // 2, 110), "电脑遥控锁", font(44), BLUE)

# 状态行（左文字 + 右两个按钮）
y0 = 178
text_l(d, (PAD + 4, y0 + 32), "共 2 台在线 / 3 台已保存", font(26, False), (102, 102, 102))
bx = W - PAD
for label, w in [("扫描", 132), ("添加IP", 148)]:
    d.rounded_rectangle([bx - w, y0, bx, y0 + 64], radius=8, fill=LIGHT_GRAY)
    text_c(d, (bx - w // 2, y0 + 32), label, font(26, False), DARK)
    bx -= w + 16

# 设备列表（3 行）
rows = [
    ("G32", "Administrator · 192.168.168.199", True, True),    # 选中+在线
    ("DESKTOP-9F8K2", "未知用户 · 192.168.1.105", False, False),
    ("OFFICE-PC", "administrator · 192.168.168.230", False, True),
]
y = y0 + 92
row_h = 128
for name, sub, selected, online in rows:
    if selected:
        d.rectangle([0, y, W, y + row_h], fill=SEL_BG)
    # 圆点（在线实心绿 / 离线空心灰）
    dot_c = (y + 44, )
    if online:
        d.ellipse([PAD, y + 33, PAD + 22, y + 55], fill=GREEN)
    else:
        d.ellipse([PAD, y + 33, PAD + 22, y + 55], outline=(153, 153, 153), width=3)
    text_l(d, (PAD + 34, y + 44), name, font(34), DARK)
    text_l(d, (PAD + 34, y + 98), sub, font(24, False), GRAY)
    text_r(d, (W - PAD, y + 64), "在线" if online else "离线", font(26, False), GREEN if online else (153, 153, 153))
    d.line([0, y + row_h, W, y + row_h], fill=(221, 221, 221), width=2)
    y += row_h

# 当前选择条（紧跟列表）
y3 = y + 12
d.rectangle([PAD, y3, W - PAD, y3 + 76], fill=BLUE_BG)
text_l(d, (PAD + 16, y3 + 38), "当前选择：G32（Administrator）192.168.168.199 在线", font(24, False), DARK)

# ===== 底部固定区（与真实布局一致）=====
# 底部提示文字
hint_y = H - 46
text_c(d, (W // 2, hint_y), "提示：电脑需与手机在同一 WiFi；电脑端运行 PCRemoteLock.exe", font(22, False), (153, 153, 153))

# 2x2 按钮（64dp @2x = 128px 高，行间距 20px）
bh = 128
row2_bottom = hint_y - 40
row1_top = row2_bottom - bh * 2 - 20
bw = (W - PAD * 2 - 20) // 2
buttons = [("锁屏", BLUE), ("睡眠", TEAL), ("关机", RED), ("重启", ORANGE)]
for i, (label, color) in enumerate(buttons):
    r, c = divmod(i, 2)
    x = PAD + c * (bw + 20)
    yy = row1_top + r * (bh + 20)
    d.rounded_rectangle([x, yy, x + bw, yy + bh], radius=8, fill=color)
    text_c(d, (x + bw // 2, yy + bh // 2), label, font(38), (255, 255, 255))

img.save(os.path.join(ASSETS, "app-ui.png"))
print("OK app-ui.png", img.size)

# ---------------- 2. 功能原理图（1500x750） ----------------

DW, DH = 1500, 750
img2 = Image.new("RGB", (DW, DH), (255, 255, 255))
d2 = ImageDraw.Draw(img2)

cy = 330

# 手机
px, pw, ph = 130, 150, 260
d2.rounded_rectangle([px, cy - ph // 2, px + pw, cy + ph // 2], radius=24, fill=(26, 26, 26))
d2.rounded_rectangle([px + 10, cy - ph // 2 + 12, px + pw - 10, cy + ph // 2 - 12], radius=14, fill=(240, 244, 248))
icon_r = 34
icx, icy = px + pw // 2, cy - 40
d2.ellipse([icx - icon_r, icy - icon_r, icx + icon_r, icy + icon_r], fill=BLUE)
d2.rounded_rectangle([icx - 15, icy - 2, icx + 15, icy + 20], radius=3, fill=(255, 255, 255))
d2.arc([icx - 10, icy - 16, icx + 10, icy + 2], 180, 360, fill=(255, 255, 255), width=5)
for i in range(2):
    d2.rounded_rectangle([px + 22, cy + 20 + i * 34, px + 66, cy + 46 + i * 34], radius=5, fill=BLUE if i == 0 else TEAL)
    d2.rounded_rectangle([px + 84, cy + 20 + i * 34, px + 128, cy + 46 + i * 34], radius=5, fill=RED if i == 0 else ORANGE)
text_c(d2, (px + pw // 2, cy + ph // 2 + 46), "手机 APP", font(40), DARK)
text_c(d2, (px + pw // 2, cy + ph // 2 + 100), "电脑遥控锁", font(30, False), GRAY)

# WiFi 路由
wx, wr = 750, 95
d2.ellipse([wx - wr, cy - wr, wx + wr, cy + wr], fill=BLUE_BG)
for rr in [66, 44, 22]:
    d2.arc([wx - rr, cy - rr, wx + rr, cy + rr], 215, 325, fill=BLUE, width=9)
d2.ellipse([wx - 7, cy - 7, wx + 7, cy + 7], fill=BLUE)
text_c(d2, (wx, cy + wr + 46), "同一 WiFi 局域网", font(40), DARK)
text_c(d2, (wx, cy + wr + 100), "UDP 47474 广播发现 · TCP 47475 命令", font(28, False), GRAY)

# 电脑
cx = 1180
d2.rounded_rectangle([cx - 115, cy - 90, cx + 115, cy + 50], radius=10, fill=(26, 26, 26))
d2.rounded_rectangle([cx - 103, cy - 78, cx + 103, cy + 38], radius=4, fill=(240, 244, 248))
d2.rectangle([cx - 22, cy + 50, cx + 22, cy + 78], fill=(26, 26, 26))
d2.rounded_rectangle([cx - 62, cy + 78, cx + 62, cy + 92], radius=6, fill=(26, 26, 26))
text_c(d2, (cx, cy - 22), "PCRemoteLock.exe", font(28), BLUE)
text_c(d2, (cx, cy + 14), "后台服务运行中", font(24, False), GRAY)
text_c(d2, (cx, cy + 132), "Windows 电脑", font(40), DARK)
text_c(d2, (cx, cy + 186), "开机自启 · 防火墙已放行", font(28, False), GRAY)

def arrow(x1, x2, y, color, width=8):
    d2.line([x1, y, x2, y], fill=color, width=width)
    d2.polygon([(x2, y), (x2 - 22, y - 13), (x2 - 22, y + 13)], fill=color)
    d2.polygon([(x1, y), (x1 + 22, y - 13), (x1 + 22, y + 13)], fill=color)

arrow(px + pw + 30, wx - wr - 30, cy - 60, BLUE)
text_c(d2, ((px + pw + wx) // 2, cy - 100), "广播扫描 / 回应", font(30, False), BLUE)
arrow(wx + wr + 30, cx - 140, cy - 60, BLUE)
arrow(cx - 140, wx + wr + 30, cy + 60, ORANGE)
text_c(d2, ((wx + cx) // 2, cy + 108), "锁屏 · 睡眠 · 关机 · 重启", font(30, False), ORANGE)

img2.save(os.path.join(ASSETS, "how-it-works.png"))
print("OK how-it-works.png", img2.size)

# ---------------- 3. favicon（复用启动图标 192px） ----------------
src = os.path.normpath(os.path.join(HERE, "..", "android", "app", "res", "mipmap-xxxhdpi", "ic_launcher.png"))
shutil.copy(src, os.path.join(ASSETS, "icon.png"))
print("OK icon.png")
