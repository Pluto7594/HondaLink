# -*- coding: utf-8 -*-
"""
手机端模拟器(PC 侧): 用于验证真实车机端 App 的配对与数据发送, 同时可作为协议抓包工具。

用法:
  python tools/sim_phone.py --code 123456            # 广播搜索 -> 自动选第一台 -> 配对 -> 打印收到的数据
  python tools/sim_phone.py --code 123456 --ip 192.168.1.50   # 直接单播到指定车机 IP
  python tools/sim_phone.py --seconds 20 --freeze-check        # 显示 20 秒后退出
"""
import argparse
import json
import os
import secrets
import socket
import sys
import time

PORT = 47811
DISC = "HHLINK1:DISC"


def broadcast_addrs():
    out = ["255.255.255.255"]
    try:
        for ip in set(socket.gethostbyname_ex(socket.gethostname())[2]):
            if not ip.startswith("127."):
                out.append(ip.rsplit(".", 1)[0] + ".255")
    except Exception:
        pass
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--code", required=True, help="车机屏幕上的 6 位配对码")
    ap.add_argument("--ip", default="", help="车机 IP(不填则靠广播发现)")
    ap.add_argument("--seconds", type=int, default=0, help="运行秒数, 0=一直运行")
    args = ap.parse_args()

    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.bind(("0.0.0.0", PORT))
    s.settimeout(0.3)

    token = secrets.token_hex(16)
    phone_id = "PC-SIM-" + secrets.token_hex(3).upper()
    head = {"id": None, "name": None, "ip": None}
    start = time.time()
    last_disc = 0.0
    last_hello = 0.0
    paired = False
    last_seq = None
    count = 0

    def send(ip, obj):
        try:
            s.sendto(json.dumps(obj, separators=(",", ":")).encode("utf-8"), (ip, PORT))
        except Exception as e:
            print("[send-err]", e)

    print("sim_phone id=%s token=%s..." % (phone_id, token[:8]))
    while True:
        now = time.time()
        if args.seconds and now - start > args.seconds:
            print("done, packets=%d" % count)
            return

        # 发现 / hello
        if not paired:
            if now - last_disc > 1.5:
                last_disc = now
                targets = [args.ip] if args.ip else broadcast_addrs()
                for t in targets:
                    try:
                        s.sendto(DISC.encode("utf-8"), (t, PORT))
                    except Exception:
                        pass
        else:
            if now - last_hello > 5.0:
                last_hello = now
                send(head["ip"], {"t": "hello", "tk": token})

        try:
            data, addr = s.recvfrom(4096)
        except socket.timeout:
            continue
        except Exception as e:
            print("[recv-err]", e)
            break
        ip = addr[0]
        msg = data.decode("utf-8", "replace").strip()
        if not msg.startswith("{"):
            continue
        try:
            j = json.loads(msg)
        except Exception:
            continue
        t = j.get("t")
        if t == "offer":
            if head["id"] is None or head["ip"] != ip:
                print("[offer]", ip, j.get("name"), j.get("id"), "paired=", j.get("paired"))
            head = {"id": j.get("id"), "name": j.get("name"), "ip": ip}
            if not paired:
                # 收到 offer 即发起配对
                send(ip, {"t": "pair", "code": args.code, "tk": token, "id": phone_id, "name": "PC-SIM"})
                print("[pair] -> %s code=%s" % (ip, args.code))
        elif t == "paired":
            if j.get("ok"):
                paired = True
                head["id"] = j.get("id", head["id"])
                head["name"] = j.get("name", head["name"])
                last_hello = 0.0
                print("[paired] OK head=%s (%s) ip=%s" % (head["name"], head["id"], head["ip"]))
            else:
                print("[paired] FAILED why=%s" % j.get("why"))
                return
        elif t == "here":
            print("[here] %s %s" % (j.get("name"), j.get("id")))
        elif t == "data":
            if j.get("tk") != token or j.get("id") != head["id"]:
                print("[data] token/id mismatch, ignored")
                continue
            count += 1
            age = time.time() - start
            seq = j.get("seq")
            gap = "" if last_seq is None else (" gap=%d" % (seq - last_seq - 1) if seq - last_seq != 1 else "")
            last_seq = seq
            d = j.get("d", {})
            print("[data #%d t=%.1fs seq=%s%s] %s" % (count, age, seq, gap, json.dumps(d, ensure_ascii=False)))


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
