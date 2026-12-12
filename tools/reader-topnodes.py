"""量详情页顶部 inset 的小工具：从 uiautomator dump 里按 y 排出最上面的文本节点。

用法：
    adb -s emulator-5562 shell uiautomator dump /sdcard/ui.xml
    adb -s emulator-5562 pull /sdcard/ui.xml ui.xml
    python tools/reader-topnodes.py ui.xml | head -6

判据：第一个 y1 是顶栏标题；最上内容（封面/标题）的 y1 要 ≥ 状态栏底（本机 63）。
"""
import io
import re
import sys

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

p = sys.argv[1]
s = io.open(p, encoding="utf-8").read()
nodes = re.findall(r"<node[^>]*?/?>", s)
rows = []
for n in nodes:
    m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    t = re.search(r'text="([^"]*)"', n)
    d = re.search(r'content-desc="([^"]*)"', n)
    text = (t.group(1) if t else "") or (d.group(1) if d else "")
    if not text.strip():
        continue
    rows.append((y1, x1, y2, x2, text.strip().replace("\n", " ")))
rows.sort()
for y1, x1, y2, x2, text in rows[:12]:
    print(f"y1={y1:4d} y2={y2:4d} x1={x1:4d} | {text[:40]}")
