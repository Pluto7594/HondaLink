# -*- coding: utf-8 -*-
"""
从 HondaLink 工程一键克隆出新的双端 Android 项目（换包名 / 应用名 / 协议前缀 / 端口 / 版本）。

用法:
  python tools/new_project.py <目标目录> --package com.example.newapp --app "NewApp"
      [--port 47900] [--prefix NEWAPP1] [--version 1.0] [--no-build] [--selftest]

做的事:
  1) 复制 headunit/ phone/ tools/ build.py build.bat run_selftest.bat（不含 build/ out/ keystore/ 旧文档）
  2) 重排 Java 包目录 java/com/workbuddy/hondalink -> java/<新包路径>
  3) 全量替换: 包名、HHLINK1、47811、HHLink(日志 tag)、hhl-/hhl_(prefs/线程名)、HondaLink(应用名)
  4) 重置版本号（build.py 的 vc/vn/APK 文件名 + 两端 Manifest + 字符串 about_version）
  5) 重新生成 keystore（旧 keystore 不复制）
  6) 构建并校验（可加 --selftest 跑协议回环）

脚本只保证“能编译、能跑通协议”；换数据源 / 图标 / 默认图 / 免责声明见 PROJECT_SUMMARY.md 第 7 章。
"""
import argparse
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OLD_PKG = "com.workbuddy.hondalink"
TEXT_EXT = (".java", ".xml", ".py", ".bat", ".md", ".properties", ".txt", ".json", ".gradle")
IGNORE_NAMES = {"build", "out", "keystore", "README.md", "PROJECT_SUMMARY.md", ".workbuddy", ".git",
                "__pycache__", "local.properties"}


def parse_args():
    ap = argparse.ArgumentParser(description="clone honda_link into a new dual-app project")
    ap.add_argument("target", help="目标目录（建议与原工程同级，如 ../my_new_app）")
    ap.add_argument("--package", required=True, help="新包名，如 com.example.newapp（两端会加 .head/.phone）")
    ap.add_argument("--app", required=True, help="新应用名，如 MyNewApp（用于 label / 关于 / 日志 / APK 名）")
    ap.add_argument("--port", type=int, default=47900, help="UDP 端口（默认 47900）")
    ap.add_argument("--prefix", default="", help="协议发现魔数（默认取应用名前 6 位大写+1，如 MYNEWA1）")
    ap.add_argument("--version", default="1.0", help="版本名（默认 1.0）")
    ap.add_argument("--no-build", action="store_true", help="只克隆不构建")
    ap.add_argument("--selftest", action="store_true", help="克隆后执行协议回环自测")
    return ap.parse_args()


def slugify(app):
    s = re.sub(r"[^A-Za-z0-9]", "", app).lower()
    return s or "newapp"


def derive_tag(app):
    s = re.sub(r"[^A-Za-z0-9]", "", app).upper()
    return s[:6] or "NEWAPP"


def is_text(path):
    return path.lower().endswith(TEXT_EXT)


def copy_tree(dst):
    def ignore(_dir, names):
        return [n for n in names if n in IGNORE_NAMES or n.endswith(".idsig")]

    os.makedirs(dst, exist_ok=True)
    for name in ("headunit", "phone", "tools", "assets", "build.py", "build.bat", "run_selftest.bat"):
        src = os.path.join(ROOT, name)
        if not os.path.exists(src):
            raise SystemExit("源工程缺少: " + src)
        d = os.path.join(dst, name)
        if os.path.isdir(src):
            shutil.copytree(src, d, ignore=ignore)
        else:
            shutil.copy2(src, d)


def move_package(dst, pkg):
    old_parts = OLD_PKG.split(".")
    new_parts = pkg.split(".")
    for side in ("headunit", "phone"):
        java_dir = os.path.join(dst, side, "java")
        old = os.path.join(java_dir, *old_parts)
        new = os.path.join(java_dir, *new_parts)
        if not os.path.isdir(old):
            continue
        os.makedirs(os.path.dirname(new), exist_ok=True)
        if os.path.exists(new):
            shutil.rmtree(new)
        shutil.move(old, new)
        # 清理空掉的父目录
        cur = os.path.dirname(old)
        while os.path.normpath(cur) != os.path.normpath(java_dir) and os.path.isdir(cur) and not os.listdir(cur):
            os.rmdir(cur)
            cur = os.path.dirname(cur)


def iter_text_files(dst):
    for root, dirs, files in os.walk(dst):
        dirs[:] = [d for d in dirs if d not in ("build", "out", "keystore", "__pycache__", ".git")]
        for f in files:
            p = os.path.join(root, f)
            if is_text(p):
                yield p


def replace_all(dst, pairs):
    changed = 0
    for p in iter_text_files(dst):
        with open(p, "r", encoding="utf-8", newline="") as fp:
            s = fp.read()
        o = s
        for a, b in pairs:
            if a and a != b:
                s = s.replace(a, b)
        if s != o:
            with open(p, "w", encoding="utf-8", newline="") as fp:
                fp.write(s)
            changed += 1
    return changed


def reset_versions(dst, ver, slug):
    # build.py: vc/vn/APK 名/dname
    p = os.path.join(dst, "build.py")
    with open(p, "r", encoding="utf-8", newline="") as fp:
        s = fp.read()
    s = re.sub(r'"vc": \d+', '"vc": 1', s)
    s = re.sub(r'"vn": "[^"]*"', '"vn": "%s"' % ver, s)
    s = re.sub(r'-\d+\.\d+\.apk', "-%s.apk" % ver, s)
    s = re.sub(r'"CN=[^"]*"', '"CN=%s, OU=WorkBuddy, O=%s, L=Local, C=CN"' % (slug, slug), s)
    with open(p, "w", encoding="utf-8", newline="") as fp:
        fp.write(s)

    # 两端 Manifest
    for side in ("headunit", "phone"):
        p = os.path.join(dst, side, "AndroidManifest.xml")
        with open(p, "r", encoding="utf-8", newline="") as fp:
            s = fp.read()
        s = re.sub(r'android:versionCode="\d+"', 'android:versionCode="1"', s)
        s = re.sub(r'android:versionName="[^"]*"', 'android:versionName="%s"' % ver, s)
        with open(p, "w", encoding="utf-8", newline="") as fp:
            fp.write(s)

    # 手机端 about_version 里的版本号（"... 手机端 v1.x"）
    p = os.path.join(dst, "phone", "res", "values", "strings.xml")
    with open(p, "r", encoding="utf-8", newline="") as fp:
        s = fp.read()
    s = re.sub(r'(手机端 v)[0-9.]+', lambda m: m.group(1) + ver, s)
    with open(p, "w", encoding="utf-8", newline="") as fp:
        fp.write(s)


def main():
    args = parse_args()
    pkg = args.package.strip()
    app = args.app.strip()
    ver = args.version.strip()
    port = args.port
    if not re.match(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$", pkg):
        raise SystemExit("非法包名: " + pkg)
    if not app or re.search(r'[<>&"\']', app):
        raise SystemExit("非法应用名（不能含 < > & 引号，且不能为空）")
    if not (1024 <= port <= 65535):
        raise SystemExit("非法端口: %d" % port)
    prefix = (args.prefix or (derive_tag(app) + "1")).upper()
    if not re.match(r"^[A-Z0-9]{2,16}$", prefix):
        raise SystemExit("非法协议前缀（2~16 位大写字母数字）: " + prefix)

    dst = os.path.abspath(args.target)
    if os.path.exists(dst) and os.listdir(dst):
        raise SystemExit("目标目录已存在且非空: " + dst)
    if os.path.normcase(dst) == os.path.normcase(ROOT):
        raise SystemExit("目标目录不能是源工程本身")

    slug = slugify(app)
    tag = derive_tag(app)

    print("克隆源:", ROOT)
    print("目标  :", dst)
    print("包名  :", OLD_PKG, "->", pkg)
    print("应用名:", "HondaLink ->", app)
    print("端口  : 47811 ->", port, "| 前缀: HHLINK1 ->", prefix, "| tag: HHLink ->", tag)
    print("版本  : 源版本 ->", ver)

    copy_tree(dst)
    move_package(dst, pkg)
    pairs = [
        (OLD_PKG, pkg),
        ("HHLINK1", prefix),
        ("47811", str(port)),
        ("HHLink", tag),
        ("hhl-", slug + "-"),
        ("hhl_", slug + "_"),
        ("HondaLink", app),
    ]
    n = replace_all(dst, pairs)
    reset_versions(dst, ver, slug)
    print("已改写文本文件:", n)

    # 复用源的 sdk.dir / jdk.dir 到新工程 local.properties(不复制签名口令), 保证克隆后可直接构建
    src_props = os.path.join(ROOT, "local.properties")
    dst_props = os.path.join(dst, "local.properties")
    if os.path.isfile(src_props) and not os.path.exists(dst_props):
        keep = []
        with open(src_props, "r", encoding="utf-8") as fp:
            for line in fp:
                k = line.split("=", 1)[0].strip()
                if k in ("sdk.dir", "jdk.dir"):
                    keep.append(line.strip())
        if keep:
            with open(dst_props, "w", encoding="utf-8", newline="\n") as fp:
                fp.write("# 本机配置(勿提交到 git), 从源工程复制工具链路径\n")
                fp.write("\n".join(keep) + "\n")
            print("已复制工具链路径到 local.properties (sdk.dir / jdk.dir)")

    # 复用源的 sdk.dir / jdk.dir 到新工程 local.properties(不复制签名口令), 保证克隆后可直接构建
    src_props = os.path.join(ROOT, "local.properties")
    dst_props = os.path.join(dst, "local.properties")
    if os.path.isfile(src_props) and not os.path.exists(dst_props):
        keep = []
        with open(src_props, "r", encoding="utf-8") as fp:
            for line in fp:
                k = line.split("=", 1)[0].strip()
                if k in ("sdk.dir", "jdk.dir"):
                    keep.append(line.strip())
        if keep:
            with open(dst_props, "w", encoding="utf-8", newline="\n") as fp:
                fp.write("# 本机配置(勿提交到 git), 从源工程复制工具链路径\n")
                fp.write("\n".join(keep) + "\n")
            print("已复制工具链路径到 local.properties (sdk.dir / jdk.dir)")

    if args.no_build:
        print("已跳过构建（--no-build）")
        return

    print("\n>>> 构建新工程 ...")
    rc = subprocess.run([sys.executable, os.path.join(dst, "build.py")], cwd=dst).returncode
    if rc != 0:
        raise SystemExit("构建失败（退出码 %d）" % rc)
    if args.selftest:
        print("\n>>> 协议回环自测 ...")
        rc = subprocess.run([sys.executable, os.path.join(dst, "tools", "selftest.py")], cwd=dst).returncode
        if rc != 0:
            raise SystemExit("自测失败（退出码 %d）" % rc)

    print("\n=== 克隆完成: %s ===" % dst)
    print("产物: out/%s-Head-%s.apk, out/%s-Phone-%s.apk" % (app, ver, app, ver))
    print("待手工替换（见 PROJECT_SUMMARY.md 第 7 章）:")
    print("  1) 图标: python tools/make_icons.py <新图标.ico>")
    print("  2) 默认核心图: 改 tools/make_core_default.py 的源图路径后执行")
    print("  3) 数据源: SharedFilesReader / AidlVehicleClient / GpsWatcher + VehicleState + SyncService.collectOnce")
    print("  4) 关于与免责声明: phone/res/values/strings.xml 的 about_* 与 MainActivity 的 showAbout")


if __name__ == "__main__":
    main()
