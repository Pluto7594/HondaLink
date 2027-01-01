# -*- coding: utf-8 -*-
"""生成手机端核心展示区默认背景图(纯标准库, 无第三方依赖)。

源图默认 assets/core_default_src.png（仓库自带，换默认图时替换它或传入自己的图片路径）。
按核心展示区实际宽高比(默认 1.7, 对应 340dp x 200dp)做中心裁剪, 不放大,
输出到 phone/res/drawable-nodpi/core_default.png; 同时移除旧的 drawable/core_default.png。

用法:
  python tools/make_core_default.py [源图路径] [宽高比]
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from make_icons import read_png, write_png  # noqa: E402

ROOT = os.path.dirname(HERE)
DEFAULT_SRC = os.path.join(ROOT, "assets", "core_default_src.png")
DEFAULT_ASPECT = 1.7
OUT_NODPI = os.path.join(ROOT, "phone", "res", "drawable-nodpi", "core_default.png")
OLD_DRAWABLE = os.path.join(ROOT, "phone", "res", "drawable", "core_default.png")


def build(src=DEFAULT_SRC, aspect=DEFAULT_ASPECT):
    with open(src, "rb") as f:
        w, h, rows = read_png(f.read())
    # 中心裁剪出宽高比 = aspect 的区域(优先保留中部主体)
    if w / float(h) > aspect:
        cw = int(round(h * aspect))
        ch = h
        x0 = (w - cw) // 2
        y0 = 0
    else:
        cw = w
        ch = int(round(w / aspect))
        x0 = 0
        y0 = (h - ch) // 2
    cropped = [row[x0:x0 + cw] for row in rows[y0:y0 + ch]]
    write_png(OUT_NODPI, cw, ch, cropped)
    # 删除旧默认图, 避免同名资源冲突
    if os.path.isfile(OLD_DRAWABLE):
        os.remove(OLD_DRAWABLE)
    print("core default ->", OUT_NODPI, "%dx%d" % (cw, ch), os.path.getsize(OUT_NODPI), "bytes")


if __name__ == "__main__":
    s = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_SRC
    a = float(sys.argv[2]) if len(sys.argv) > 2 else DEFAULT_ASPECT
    build(s, a)
