#!/usr/bin/env python3
"""顶栏两条判据的像素工具：①收起后空白带 ②深色下顶栏透底。

为什么不用 uiautomator 的节点 y：网格页的卡片封面没有文本节点，第一个**文字**在封面
下面，量出来的 y 会比卡片顶边深几十像素，空隙就被人为放大（码匠实测 hitomi 空隙 2px，
按文字量出来是 92px）。用户看到的是「卡片顶边」离状态栏多远，所以必须按像素扫。

子命令：
  gap  <截图.png> [--from 63] [--to 900]
       从状态栏底往下扫，第一行「像内容」的像素就是内容顶边；打印 CONTENT_TOP / GAP。
  band <截图.png> <y1> <y2> [--bg 121114]
       在顶栏区域内取 10 个采样点，打印各自 RGB 与「彩色像素」个数。
       顶栏不透底 = 10 个点都接近 background（误差 ≤ 容差），且没有彩色像素。

「像内容」= 该行里有相当比例的像素与背景色明显不同。背景色取整张图的众数颜色。
"""
import sys
from collections import Counter

from PIL import Image


def bg_color(img):
    small = img.resize((img.width // 4 or 1, img.height // 4 or 1))
    px = list(small.convert("RGB").getdata())
    return Counter(px).most_common(1)[0][0]


def dist(a, b):
    return abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2])


def content_top(img, y_from, y_to, tol=12, frac=0.02):
    bg = bg_color(img)
    px = img.load()
    step_x = 3
    for y in range(y_from, min(y_to, img.height)):
        hit = 0
        total = 0
        for x in range(0, img.width, step_x):
            total += 1
            if dist(px[x, y], bg) > tol:
                hit += 1
        if total and hit / total >= frac:
            return y, bg
    return None, bg


def cmd_gap(args):
    png = args[0]
    y_from, y_to = 63, 900
    for i, a in enumerate(args):
        if a == "--from":
            y_from = int(args[i + 1])
        if a == "--to":
            y_to = int(args[i + 1])
    img = Image.open(png).convert("RGB")
    top, bg = content_top(img, y_from, y_to)
    if top is None:
        print("CONTENT_TOP=none")
        print("GAP=none")
        return 1
    print("BG=%02x%02x%02x" % bg)
    print("CONTENT_TOP=%d" % top)
    print("GAP=%d" % (top - y_from))
    return 0


def cmd_band(args):
    png = args[0]
    y1, y2 = int(args[1]), int(args[2])
    bg = None
    for i, a in enumerate(args):
        if a == "--bg":
            h = args[i + 1]
            bg = tuple(int(h[j:j + 2], 16) for j in (0, 2, 4))
    img = Image.open(png).convert("RGB")
    if bg is None:
        bg = bg_color(img)
    px = img.load()
    xs = [int(img.width * (i + 0.5) / 10) for i in range(10)]
    ys = [(y1 + y2) // 2] * 10
    print("BG=%02x%02x%02x" % bg)
    colorful = 0
    far = 0
    for x, y in zip(xs, ys):
        c = px[x, y]
        d = dist(c, bg)
        sat = max(c) - min(c)
        if sat > 40:
            colorful += 1
        if d > 24:
            far += 1
        print("SAMPLE x=%d y=%d rgb=%02x%02x%02x dist=%d sat=%d" % (x, y, c[0], c[1], c[2], d, sat))
    print("COLORFUL=%d" % colorful)
    print("FAR=%d" % far)
    return 0 if (colorful == 0 and far == 0) else 1


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    cmd = sys.argv[1]
    args = sys.argv[2:]
    if cmd == "gap":
        return cmd_gap(args)
    if cmd == "band":
        return cmd_band(args)
    print("unknown cmd", cmd)
    return 2


if __name__ == "__main__":
    sys.exit(main())
