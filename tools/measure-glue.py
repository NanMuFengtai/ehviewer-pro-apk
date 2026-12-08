#!/usr/bin/env python3
"""量一张 iOS 截图里两页的相对位置：等高、贴中线。

用法：python3 tools/measure-glue.py <screenshot.bmp> [label]

图是 24/32 位未压缩 BMP（由 `sips -s format bmp` 从 png 转出来），
两页是工作流生成的三张纯色 PNG（见 ios-hitomi-smoke.yml 的「贴中线夹具」段）：

    A 红 (200,60,60)      → 1080×1520（竖，窄）
    B 绿 (40,160,90)      → 1080×700 （横一点）
    C 蓝 (60,90,200)      → 1080×508 （很宽，走回退）

判据（贴中线成功）：
    - 两页都在；
    - 高度差 ≤ 2px；
    - 两页水平相邻（gap ≤ 1px，允许抗锯齿吃掉一列）；
    - 顶/底对齐（top_diff / bottom_diff ≤ 2px）。

回退（HalfAndHalf）时两页各自 Fit 居中，所以高度差很大、顶底不对齐 —— 这是预期结果，
脚本照样输出 `verdict=HALF`，不当失败。
"""

import struct
import sys

COLORS = {
    "A": (200, 60, 60),
    "B": (40, 160, 90),
    "C": (60, 90, 200),
}
TOL = 36
MIN_PIXELS = 800


def read_bmp(path):
    data = open(path, "rb").read()
    if len(data) < 54 or data[:2] != b"BM":
        raise SystemExit("not a bmp: %s" % path)
    offset = struct.unpack_from("<I", data, 10)[0]
    palette = None
    width, height = struct.unpack_from("<ii", data, 18)
    bpp = struct.unpack_from("<H", data, 28)[0]
    compression = struct.unpack_from("<I", data, 30)[0]
    if compression != 0:
        raise SystemExit("compressed bmp not supported (compression=%d)" % compression)
    if bpp not in (8, 24, 32):
        raise SystemExit("unsupported bpp=%d" % bpp)
    bottom_up = height > 0
    height = abs(height)
    palette = read_palette(data, bpp)
    stride = ((width * bpp // 8) + 3) // 4 * 4
    return data, offset, width, height, bpp, stride, bottom_up, palette


def read_palette(data, bpp):
    """8 位 BMP 的调色板：每个表项 4 字节 BGRA，紧跟在 14 字节文件头 + 40 字节信息头之后。"""
    if bpp != 8:
        return None
    count = struct.unpack_from("<I", data, 46)[0] or 256
    colors = []
    for i in range(count):
        base = 54 + i * 4
        if base + 3 >= len(data):
            break
        b, g, r = data[base], data[base + 1], data[base + 2]
        colors.append((r, g, b))
    return colors


def scan(data, offset, width, height, bpp, stride, bottom_up, palette=None):
    """一遍扫完，返回每个颜色的 bbox：name -> (x0, x1, y0, y1, count)。"""
    step = max(bpp // 8, 1)
    bounds = {name: [1 << 30, -1, 1 << 30, -1, 0] for name in COLORS}
    targets = list(COLORS.items())
    for y in range(height):
        row = y if not bottom_up else (height - 1 - y)
        base = offset + row * stride
        for x in range(width):
            i = base + x * step
            if bpp == 8:
                idx = data[i]
                if palette and idx < len(palette):
                    r, g, b = palette[idx]
                else:
                    r = g = b = 0
            else:
                r = data[i + 2]
                g = data[i + 1]
                b = data[i]
            for name, (tr, tg, tb) in targets:
                if abs(r - tr) <= TOL and abs(g - tg) <= TOL and abs(b - tb) <= TOL:
                    box = bounds[name]
                    box[4] += 1
                    if x < box[0]:
                        box[0] = x
                    if x > box[1]:
                        box[1] = x
                    if y < box[2]:
                        box[2] = y
                    if y > box[3]:
                        box[3] = y
                    break
    return bounds


def main():
    if len(sys.argv) < 2:
        raise SystemExit("usage: measure-glue.py <screenshot.bmp> [label]")
    path = sys.argv[1]
    label = sys.argv[2] if len(sys.argv) > 2 else "shot"

    data, offset, width, height, bpp, stride, bottom_up, palette = read_bmp(path)
    bounds = scan(data, offset, width, height, bpp, stride, bottom_up, palette)

    boxes = {}
    for name, (x0, x1, y0, y1, count) in bounds.items():
        if count < MIN_PIXELS:
            continue
        boxes[name] = (x0, x1, y0, y1)
        print(
            "MEASURE %s page=%s x0=%d x1=%d y0=%d y1=%d w=%d h=%d px=%d"
            % (label, name, x0, x1, y0, y1, x1 - x0 + 1, y1 - y0 + 1, count)
        )

    if len(boxes) < 2:
        print("MEASURE %s verdict=SINGLE pages=%d screen=%dx%d" % (label, len(boxes), width, height))
        return

    # 左右两页按 x 排序（反向阅读时 A 也可能在右边，所以不假设谁是左）
    ordered = sorted(boxes.items(), key=lambda kv: kv[1][0])
    left_name, left = ordered[0]
    right_name, right = ordered[-1]
    height_diff = abs((left[3] - left[2]) - (right[3] - right[2]))
    top_diff = abs(left[2] - right[2])
    bottom_diff = abs(left[3] - right[3])
    gap = right[0] - left[1] - 1
    mid = (left[0] + right[1]) / 2.0
    screen_mid = width / 2.0
    glued = height_diff <= 2 and gap <= 1 and top_diff <= 2 and bottom_diff <= 2
    print(
        "MEASURE %s verdict=%s left=%s right=%s gap=%d height_diff=%d top_diff=%d bottom_diff=%d "
        "mid=%.1f screen_mid=%.1f mid_off=%.1f screen=%dx%d"
        % (
            label,
            "GLUED" if glued else "HALF",
            left_name,
            right_name,
            gap,
            height_diff,
            top_diff,
            bottom_diff,
            mid,
            screen_mid,
            mid - screen_mid,
            width,
            height,
        )
    )


if __name__ == "__main__":
    main()
