# -*- coding: utf-8 -*-
"""从 ICO/PNG 源图生成双端 App 图标(纯标准库, 无第三方依赖)。

用法:
  python tools/make_icons.py [源图路径]
默认源图: assets/icon.ico（仓库自带，换图标时替换它或传入自己的 ICO/PNG 路径）

产物(每个 app 的 res/drawable* 下):
  - drawable/ic_launcher.png            应用图标(原尺寸/128)
  - drawable-mdpi|hdpi|xhdpi|xxhdpi/ic_launcher.png  多密度图标
  - drawable/ic_stat.png                通知栏小图标(白色剪影, 48x48)
"""
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_SRC = os.path.join(ROOT, "assets", "icon.ico")


# ------------------------------------------------------------------ PNG 编解码


def _paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def read_png(data):
    """返回 (w, h, rows), rows[y][x] = (r, g, b, a)。支持 8bit RGBA/RGB, 非隔行。"""
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG"
    pos = 8
    w = h = bd = ct = im = 0
    idat = b""
    while pos + 8 <= len(data):
        ln, = struct.unpack_from(">I", data, pos)
        tag = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if tag == b"IHDR":
            w, h, bd, ct, _, _, im = struct.unpack_from(">IIBBBBB", chunk, 0)
        elif tag == b"IDAT":
            idat += chunk
        elif tag == b"IEND":
            break
    assert bd == 8 and im == 0, "unsupported png (bitdepth=%d interlace=%d)" % (bd, im)
    bpp = {6: 4, 2: 3, 0: 1, 4: 2}[ct]
    stride = w * bpp
    raw = zlib.decompress(idat)
    rows = []
    prev = bytearray(stride)
    p = 0
    for _ in range(h):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 255
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + _paeth(a, b, c)) & 255
        prev = line
        if bpp == 4:
            rows.append([(line[x * 4], line[x * 4 + 1], line[x * 4 + 2], line[x * 4 + 3]) for x in range(w)])
        elif bpp == 3:
            rows.append([(line[x * 3], line[x * 3 + 1], line[x * 3 + 2], 255) for x in range(w)])
        elif bpp == 2:
            rows.append([(line[x * 2], line[x * 2], line[x * 2], line[x * 2 + 1]) for x in range(w)])
        else:
            rows.append([(line[x], line[x], line[x], 255) for x in range(w)])
    return w, h, rows


def write_png(path, w, h, rows):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            raw.extend(rows[y][x])
    def chunk(tag, d):
        return struct.pack(">I", len(d)) + tag + d + struct.pack(">I", zlib.crc32(tag + d) & 0xFFFFFFFF)
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    png += chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


# ------------------------------------------------------------------ ICO / 缩放


def load_source(path):
    """读 ICO(取最大尺寸图像块, 内嵌 PNG 或 BMP)或 PNG, 返回 (w, h, rows) RGBA。"""
    d = open(path, "rb").read()
    if d[:8] == b"\x89PNG\r\n\x1a\n":
        return read_png(d)
    _res, typ, n = struct.unpack_from("<HHH", d, 0)
    assert typ == 1, "not an ICO"
    best = None
    for i in range(n):
        w, h, _c, _r, _p, bpp, size, off = struct.unpack_from("<BBBBHHII", d, 6 + 16 * i)
        w = w or 256
        h = h or 256
        if d[off:off + 8] == b"\x89PNG\r\n\x1a\n":
            cand = (w * h, off, size)
            if best is None or cand > best:
                best = cand
    assert best is not None, "ICO 中没有内嵌 PNG 图像块"
    return read_png(d[best[1]:best[1] + best[2]])


def resize(rows, w, h, nw, nh):
    """区域平均缩放(降采样) / 双线性(放大), 预乘 alpha 避免黑边。"""
    out = []
    sx = w / float(nw)
    sy = h / float(nh)
    for y in range(nh):
        row = []
        y0 = y * sy
        y1 = min(h, (y + 1) * sy)
        ya = int(y0)
        yb = max(ya + 1, int(y1 + 0.9999))
        for x in range(nw):
            x0 = x * sx
            x1 = min(w, (x + 1) * sx)
            xa = int(x0)
            xb = max(xa + 1, int(x1 + 0.9999))
            sr = sg = sb = sa = wt = 0.0
            for yy in range(ya, min(yb, h)):
                for xx in range(xa, min(xb, w)):
                    r, g, b, a = rows[yy][xx]
                    k = a / 255.0
                    sr += r * k
                    sg += g * k
                    sb += b * k
                    sa += a
                    wt += 1.0
            if wt <= 0 or sa <= 0:
                row.append((0, 0, 0, 0))
            else:
                a_avg = sa / wt
                ksum = sa / 255.0
                row.append((int(sr / ksum + 0.5), int(sg / ksum + 0.5), int(sb / ksum + 0.5), int(a_avg + 0.5)))
        out.append(row)
    return out


def white_silhouette(rows, w, h):
    return [[(255, 255, 255, a) for (_r, _g, _b, a) in row] for row in rows]


def build(src=DEFAULT_SRC):
    w, h, rows = load_source(src)
    targets = {
        os.path.join(ROOT, "headunit", "res"): True,
        os.path.join(ROOT, "phone", "res"): True,
    }
    for res in targets:
        # 基准 drawable(128x128, 保持原图)
        write_png(os.path.join(res, "drawable", "ic_launcher.png"), w, h, rows)
        for d, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144)):
            small = resize(rows, w, h, size, size)
            write_png(os.path.join(res, "drawable-" + d, "ic_launcher.png"), size, size, small)
        stat = white_silhouette(resize(rows, w, h, 48, 48), 48, 48)
        write_png(os.path.join(res, "drawable", "ic_stat.png"), 48, 48, stat)
        write_png(os.path.join(res, "drawable-xhdpi", "ic_stat.png"), 96, 96,
                  white_silhouette(resize(rows, w, h, 96, 96), 96, 96))
        print("icons ->", res)


if __name__ == "__main__":
    build(sys.argv[1] if len(sys.argv) > 1 else DEFAULT_SRC)
