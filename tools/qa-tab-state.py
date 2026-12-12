#!/usr/bin/env python3
"""从 uiautomator 的节点坐标 + 截图，判断源标签条里哪个标签是选中态。

为什么需要它：`SourceTabStrip` 的选中态只体现为底色/描边/字重，**不进无障碍树**，
uiautomator 的 text/bounds 里读不到。只比「内容变没变」会把「点了没切」当成通过，
「内容变了但标签高亮没跟」也看不出假绿。所以用截图像素判。

两个坑（都是实测踩出来的）：
1. 页面标题也叫「禁漫」或「E-Hentai」——同名字的节点会混进来，必须按 y 分带取标签那一行。
2. uiautomator 给的是**文字**的 bounds，选中底色画在更大的胶囊上；直接裁文字框会把
   字形像素算进去，差异被冲淡。所以采样点在胶囊的内边距上（文字左右各外移一段）。

用法：
    qa-tab-state.py 截图.png tabs.tsv [阈值]

tabs.tsv 每行：label<TAB>x1<TAB>y1<TAB>x2<TAB>y2

输出：
    SELECTED=<label>
    AMBIGUOUS  （附每格距离，便于调阈值）
"""
import sys

from PIL import Image

PAD_X = 12      # 文字左右各外移多少像素去采胶囊底色（12dp 内边距，1080p 下约 33px）
PATCH = 3       # 采样小块边长
BAND = 24       # 同一行标签的 y 中心允许偏差


def patch_mean(img, cx, cy):
    x1, y1 = max(0, cx - PATCH), max(0, cy - PATCH)
    x2, y2 = min(img.width, cx + PATCH), min(img.height, cy + PATCH)
    if x2 <= x1 or y2 <= y1:
        return None
    crop = img.crop((x1, y1, x2, y2)).convert("RGB")
    px = list(crop.getdata())
    n = len(px)
    return (sum(p[0] for p in px) / n, sum(p[1] for p in px) / n, sum(p[2] for p in px) / n)


def sample_tab(img, box):
    x1, y1, x2, y2 = box
    yc = (y1 + y2) // 2
    pts = [
        (x1 - PAD_X, yc),          # 胶囊左内边距
        (x2 + PAD_X, yc),          # 胶囊右内边距
        ((x1 + x2) // 2, y1 + 3),  # 文字上沿、胶囊内
    ]
    vals = [v for v in (patch_mean(img, px, py) for px, py in pts) if v]
    if not vals:
        return None
    return tuple(sum(v[c] for v in vals) / len(vals) for c in range(3))


def main():
    if len(sys.argv) < 3:
        print("usage: qa-tab-state.py <screenshot.png> <tabs.tsv> [threshold]", file=sys.stderr)
        return 2
    shot, tsv = sys.argv[1], sys.argv[2]
    threshold = float(sys.argv[3]) if len(sys.argv) > 3 else 5.0

    img = Image.open(shot).convert("RGB")

    rows = []
    with open(tsv, encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) != 5:
                continue
            label = parts[0]
            box = tuple(int(v) for v in parts[1:])
            rows.append((label, box))

    if not rows:
        print("AMBIGUOUS")
        print("# 没有读到任何标签节点")
        return 0

    # 按 y 中心分带：标签条是同一行，标题/列表里的同名文字在别的带
    rows.sort(key=lambda r: (r[1][1] + r[1][3]) // 2)
    bands = []
    for label, box in rows:
        yc = (box[1] + box[3]) // 2
        for band in bands:
            if abs(band["yc"] - yc) <= BAND:
                band["items"].append((label, box))
                break
        else:
            bands.append({"yc": yc, "items": [(label, box)]})

    # 取标签最多的那一带（真正的标签条至少有 3 个标签）
    bands.sort(key=lambda b: len(b["items"]), reverse=True)
    tab_band = bands[0]["items"]

    tabs = []
    for label, box in tab_band:
        color = sample_tab(img, box)
        if color:
            tabs.append((label, box, color))

    print("# 选中判断基于 y≈%d 这一行，共 %d 个标签" % (bands[0]["yc"], len(tabs)))
    if len(tabs) < 2:
        print("AMBIGUOUS")
        print("# 这一行只有 %d 个标签，没法比较" % len(tabs))
        return 0

    med = []
    for ch in range(3):
        vals = sorted(t[2][ch] for t in tabs)
        med.append(vals[len(vals) // 2])

    scored = []
    for label, _box, color in tabs:
        dist = sum((color[ch] - med[ch]) ** 2 for ch in range(3)) ** 0.5
        scored.append((dist, label, color))
    scored.sort(reverse=True)

    for dist, label, color in scored:
        print("# %-10s dist=%5.1f mean=(%3.0f,%3.0f,%3.0f)" % (label, dist, color[0], color[1], color[2]))

    best_dist, best_label, _ = scored[0]
    if best_dist < threshold:
        print("AMBIGUOUS")
        print("# 最大差异 %.1f < 阈值 %.1f" % (best_dist, threshold))
        return 0
    if len(scored) > 1 and scored[1][0] > best_dist * 0.8:
        print("AMBIGUOUS")
        print("# 前两名接近（%.1f vs %.1f）" % (best_dist, scored[1][0]))
        return 0

    print("SELECTED=%s" % best_label)
    return 0


if __name__ == "__main__":
    sys.exit(main())
