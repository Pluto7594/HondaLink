# -*- coding: utf-8 -*-
"""
HondaLink 双端 APK 离线构建脚本 (不依赖 Gradle / 网络):
  aapt2 compile -> aapt2 link -> javac -> d8 -> 打包 classes.dex -> zipalign -> apksigner

用法:
  python build.py            # 构建车机端 + 手机端
  python build.py headunit   # 只构建车机端
  python build.py phone      # 只构建手机端

工具链定位顺序:
  1) 环境变量: ANDROID_HOME / ANDROID_SDK_ROOT (需含 build-tools/34.0.0 与 platforms/android-34)、JAVA_HOME (JDK 17)
  2) 仓库根目录 local.properties (sdk.dir=... / jdk.dir=...; 本机文件, 不提交)
  3) 常见安装路径 (~/AppData/Local/Android/Sdk、~/Android/Sdk、~/Library/Android/sdk、/usr/local/lib/android/sdk)

签名:
  默认使用 keystore/hhl-debug.jks (不提交到仓库)。keystore 不存在时用随机口令新建,
  口令与 alias 写入 local.properties (不提交)。也可用环境变量 HHL_KS_PASS / HHL_KS_ALIAS 覆盖。
  正式发布请换成自己的 release keystore。
"""
import glob
import os
import secrets
import shutil
import string
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
BUILD = os.path.join(ROOT, "build")
OUT = os.path.join(ROOT, "out")
KEYSTORE = os.path.join(ROOT, "keystore", "hhl-debug.jks")
LOCAL_PROPS = os.path.join(ROOT, "local.properties")
KS_ALIAS_DEFAULT = "hhl"
EXE = ".exe" if os.name == "nt" else ""

BT_VERSION = "34.0.0"
PLATFORM = "android-34"

APPS = {
    "headunit": {"dir": "headunit", "min_sdk": 17, "name": "HondaLink-Head-1.5.apk", "vc": 5, "vn": "1.5"},
    "phone": {"dir": "phone", "min_sdk": 21, "name": "HondaLink-Phone-1.5.apk", "vc": 6, "vn": "1.5"},
}


# ------------------------------------------------------------------ 本机配置(local.properties)


def load_local_props():
    props = {}
    if os.path.isfile(LOCAL_PROPS):
        with open(LOCAL_PROPS, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                props[k.strip()] = v.strip()
    return props


def save_local_props(props):
    with open(LOCAL_PROPS, "w", encoding="utf-8", newline="\n") as f:
        f.write("# 本机配置(勿提交到 git), 由 build.py 维护\n")
        for k in sorted(props):
            f.write("%s=%s\n" % (k, props[k]))


PROPS = load_local_props()


# ------------------------------------------------------------------ 工具链定位


def find_sdk():
    cands = []
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(env)
        if v:
            cands.append(v)
    if PROPS.get("sdk.dir"):
        cands.append(PROPS["sdk.dir"])
    cands += [
        os.path.expanduser("~/AppData/Local/Android/Sdk"),
        os.path.expanduser("~/Android/Sdk"),
        os.path.expanduser("~/Library/Android/sdk"),
        "/usr/local/lib/android/sdk",
        "/opt/android-sdk",
    ]
    for c in cands:
        if os.path.isdir(os.path.join(c, "build-tools", BT_VERSION)) and \
                os.path.isfile(os.path.join(c, "platforms", PLATFORM, "android.jar")):
            return c
    return cands[0] if cands else ""


def _jdk_ok(path):
    return bool(path) and os.path.isfile(os.path.join(path, "bin", "javac" + EXE))


def find_jdk():
    cands = []
    v = os.environ.get("JAVA_HOME")
    if v:
        cands.append(v)
    if PROPS.get("jdk.dir"):
        cands.append(PROPS["jdk.dir"])
    javac = shutil.which("javac")
    if javac:
        cands.append(os.path.dirname(os.path.dirname(javac)))
    cands += [
        "/usr/lib/jvm/default-java",
        "/usr/local/opt/openjdk@17",
        os.path.expanduser("~/AppData/Local/Android/Sdk/jbr"),
    ]
    for c in cands:
        if _jdk_ok(c):
            return c
    # Windows: Adoptium jdk-17* 目录
    base = os.path.expanduser("~/AppData/Local/Programs/Eclipse Adoptium")
    if os.path.isdir(base):
        for name in sorted(os.listdir(base)):
            c = os.path.join(base, name)
            if name.lower().startswith("jdk-17") and _jdk_ok(c):
                return c
    return cands[0] if cands else ""


SDK = find_sdk()
JDK = find_jdk()
BT = os.path.join(SDK, "build-tools", BT_VERSION)
ANDROID_JAR = os.path.join(SDK, "platforms", PLATFORM, "android.jar")
JAVA = os.path.join(JDK, "bin", "java" + EXE)
JAVAC = os.path.join(JDK, "bin", "javac" + EXE)
KEYTOOL = os.path.join(JDK, "bin", "keytool" + EXE)
AAPT2 = os.path.join(BT, "aapt2" + EXE)
ZIPALIGN = os.path.join(BT, "zipalign" + EXE)
D8_JAR = os.path.join(BT, "lib", "d8.jar")
APKSIGNER_JAR = os.path.join(BT, "lib", "apksigner.jar")


def run(cmd, cwd=None):
    print(">>", " ".join('"%s"' % c if " " in c else c for c in cmd))
    p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                       encoding="utf-8", errors="replace")
    if p.stdout.strip():
        print(p.stdout.rstrip())
    if p.returncode != 0:
        raise SystemExit("FAILED (%d): %s" % (p.returncode, " ".join(cmd)))
    return p.stdout


# ------------------------------------------------------------------ 调试签名


def ensure_keystore():
    """返回 (ks_pass, ks_alias); keystore 不存在时随机口令新建并写入 local.properties。"""
    ks_pass = os.environ.get("HHL_KS_PASS") or PROPS.get("ks.pass")
    ks_alias = os.environ.get("HHL_KS_ALIAS") or PROPS.get("ks.alias") or KS_ALIAS_DEFAULT
    if os.path.isfile(KEYSTORE):
        if not ks_pass:
            raise SystemExit("keystore/hhl-debug.jks 已存在但缺少口令: 设置环境变量 HHL_KS_PASS, "
                             "或在 local.properties 写入 ks.pass=...")
        return ks_pass, ks_alias
    if not ks_pass:
        alphabet = string.ascii_letters + string.digits
        ks_pass = "".join(secrets.choice(alphabet) for _ in range(16))
        PROPS["ks.pass"] = ks_pass
        PROPS["ks.alias"] = ks_alias
        save_local_props(PROPS)
        print("new debug keystore: random password saved to local.properties (git-ignored)")
    os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
    run([KEYTOOL, "-genkeypair", "-keystore", KEYSTORE, "-alias", ks_alias,
         "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
         "-storepass", ks_pass, "-keypass", ks_pass,
         "-dname", "CN=HondaLink, OU=WorkBuddy, O=HondaLink, L=Local, C=CN"])
    return ks_pass, ks_alias


def build_app(key):
    cfg = APPS[key]
    src_dir = os.path.join(ROOT, cfg["dir"])
    work = os.path.join(BUILD, cfg["dir"])
    if os.path.isdir(work):
        shutil.rmtree(work)
    gen = os.path.join(work, "gen")
    classes = os.path.join(work, "classes")
    dex = os.path.join(work, "dex")
    for d in (gen, classes, dex):
        os.makedirs(d)

    # 1) 资源编译 + 链接, 同时生成 R.java
    res_zip = os.path.join(work, "res.zip")
    run([AAPT2, "compile", "--dir", os.path.join(src_dir, "res"), "-o", res_zip])
    base_apk = os.path.join(work, "base.apk")
    run([AAPT2, "link", "-o", base_apk,
         "-I", ANDROID_JAR,
         "--manifest", os.path.join(src_dir, "AndroidManifest.xml"),
         "--java", gen,
         "--min-sdk-version", str(cfg["min_sdk"]),
         "--target-sdk-version", "17" if key == "headunit" else "28",
         "--version-code", str(cfg.get("vc", 1)), "--version-name", cfg.get("vn", "1.0"),
         res_zip])

    # 2) javac (Java 8 语法, 针对 android.jar 编译)
    java_files = glob.glob(os.path.join(src_dir, "java", "**", "*.java"), recursive=True)
    java_files += glob.glob(os.path.join(gen, "**", "*.java"), recursive=True)
    run([JAVAC, "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-bootclasspath", ANDROID_JAR, "-classpath", ANDROID_JAR,
         "-Xlint:-options", "-d", classes] + java_files)

    # 3) d8 -> classes.dex (通过 jar 传参, 避免命令行过长)
    cls_jar = os.path.join(work, "classes.jar")
    with zipfile.ZipFile(cls_jar, "w", zipfile.ZIP_DEFLATED) as z:
        for root, _, files in os.walk(classes):
            for f in files:
                if f.endswith(".class"):
                    full = os.path.join(root, f)
                    z.write(full, os.path.relpath(full, classes).replace("\\", "/"))
    run([JAVA, "-Xmx1024m", "-cp", D8_JAR, "com.android.tools.r8.D8",
         "--release", "--min-api", str(cfg["min_sdk"]), "--lib", ANDROID_JAR,
         "--output", dex, cls_jar])
    dex_file = os.path.join(dex, "classes.dex")
    if not os.path.isfile(dex_file):
        raise SystemExit("d8 did not produce classes.dex")

    # 4) 把 classes.dex 写进 APK
    unsigned = os.path.join(work, "unsigned.apk")
    shutil.copyfile(base_apk, unsigned)
    with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
        z.write(dex_file, "classes.dex")

    # 5) zipalign + 签名
    aligned = os.path.join(work, "aligned.apk")
    run([ZIPALIGN, "-f", "4", unsigned, aligned])
    os.makedirs(OUT, exist_ok=True)
    final_apk = os.path.join(OUT, cfg["name"])
    ks_pass, ks_alias = ensure_keystore()
    run([JAVA, "-jar", APKSIGNER_JAR, "sign",
         "--ks", KEYSTORE, "--ks-key-alias", ks_alias,
         "--ks-pass", "pass:" + ks_pass, "--key-pass", "pass:" + ks_pass,
         "--min-sdk-version", str(cfg["min_sdk"]),
         "--v1-signing-enabled", "true", "--v2-signing-enabled", "true",
         "--out", final_apk, aligned])
    # 6) 校验
    run([JAVA, "-jar", APKSIGNER_JAR, "verify", "--min-sdk-version", str(cfg["min_sdk"]), "--verbose", final_apk])
    run([AAPT2, "dump", "badging", final_apk])
    print("\n=== %s built: %s (%d bytes) ===" % (key, final_apk, os.path.getsize(final_apk)))
    return final_apk


def main():
    print("SDK:", SDK or "<not found>")
    print("JDK:", JDK or "<not found>")
    missing = [p for p in (JAVA, JAVAC, AAPT2, ZIPALIGN, D8_JAR, APKSIGNER_JAR, ANDROID_JAR) if not os.path.exists(p)]
    if missing:
        print("\n缺少工具链文件:")
        for p in missing:
            print("  -", p)
        print("\n请设置 ANDROID_HOME (SDK 需含 build-tools/%s 与 platforms/%s) 和 JAVA_HOME (JDK 17),"
              % (BT_VERSION, PLATFORM))
        print("或在仓库根目录创建 local.properties:  sdk.dir=<SDK路径>   jdk.dir=<JDK路径>")
        raise SystemExit(2)
    targets = sys.argv[1:] or list(APPS.keys())
    for t in targets:
        if t not in APPS:
            raise SystemExit("unknown target: %s (use headunit / phone)" % t)
        build_app(t)


if __name__ == "__main__":
    main()
