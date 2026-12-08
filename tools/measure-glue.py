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
    # macOS 的 `sips -s format bmp` 写的是 BI_BITFIELDS（=3）的 32 位 BMP：
    # 数据没压缩，只是颜色通道用掩码描述，按掩码取就行（上一轮就是卡在这个 3 上）。
    if compression not in (0, 3):
        raise SystemExit("unsupported bmp compression=%d" % compression)
    if bpp not in (8, 24, 32):
        raise SystemExit("unsupported bpp=%d" % bpp)
    masks = None
    if compression == 3:
        if bpp != 32:
            raise SystemExit("bitfields bmp with bpp=%d not supported" % bpp)
        masks = struct.unpack_from("<III", data, 54)
    bottom_up = height > 0
    height = abs(height)
    palette = read_palette(data, bpp)
    stride = ((width * bpp // 8) + 3) // 4 * 4
    return data, offset, width, height, bpp, stride, bottom_up, palette, masks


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


def mask_shift(mask):
    shift = 0
    while shift < 32 and not (mask >> shift) & 1:
        shift += 1
    return shift, (mask >> shift) or 0


def scan(data, offset, width, height, bpp, stride, bottom_up, palette=None, masks=None):
    """一遍扫完，返回每个颜色的 bbox：name -> (x0, x1, y0, y1, count)。"""
    step = max(bpp // 8, 1)
    if masks:
        r_shift, r_max = mask_shift(masks[0])
        g_shift, g_max = mask_shift(masks[1])
        b_shift, b_max = mask_shift(masks[2])
        r_scale = 255.0 / r_max if r_max else 0.0
        g_scale = 255.0 / g_max if g_max else 0.0
        b_scale = 255.0 / b_max if b_max else 0.0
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
            elif masks:
                value = data[i] | (data[i + 1] << 8) | (data[i + 2] << 16) | (data[i + 3] << 24)
                r = int(((value & masks[0]) >> r_shift) * r_scale)
                g = int(((value & masks[1]) >> g_shift) * g_scale)
                b = int(((value & masks[2]) >> b_shift) * b_scale)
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

    data, offset, width, height, bpp, stride, bottom_up, palette, masks = read_bmp(path)
    bounds = scan(data, offset, width, height, bpp, stride, bottom_up, palette, masks)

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
