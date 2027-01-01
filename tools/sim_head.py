# -*- coding: utf-8 -*-
"""
车机端模拟器(PC 侧): 用于在没有车机的情况下验证手机端 App 的配对与实时展示。
实现与车机端相同的 UDP 协议 (端口 47811):
  - 应答 DISC -> offer
  - 处理 pair(校验配对码) -> paired, 记录手机 IP + 令牌
  - 处理 hello -> here
  - 已配对后 1Hz 单播 data, 每 5 包额外广播一次

用法:
  python tools/sim_head.py                 # 配对码 123456, 模拟数据一直变化
  python tools/sim_head.py --code 654321 --name "SIM-HEAD" --id HU-SIM001
  python tools/sim_head.py --freeze        # 固定数值, 便于核对界面
"""
import argparse
import json
import math
import socket
import sys
import threading
import time

PORT = 47811
DISC = "HHLINK1:DISC"


def broadcast_addrs():
    out = ["255.255.255.255"]
    try:
        host = socket.gethostname()
        ips = set(socket.gethostbyname_ex(host)[2])
        for ip in ips:
            if ip.startswith("127."):
                continue
            out.append(ip.rsplit(".", 1)[0] + ".255")
    except Exception:
        pass
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--code", default="123456", help="6 位配对码")
    ap.add_argument("--name", default="SIM-HEAD", help="设备名称")
    ap.add_argument("--id", default="HU-SIM001", help="设备 ID")
    ap.add_argument("--freeze", action="store_true", help="固定数值")
    ap.add_argument("--bcast-always", action="store_true", help="每个数据包都额外广播一份(仅测试用)")
    args = ap.parse_args()

    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.bind(("0.0.0.0", PORT))
    s.settimeout(0.3)

    lock = threading.Lock()
    state = {"token": None, "phone": None, "seq": 0}

    def send(ip, obj):
        try:
            s.sendto(json.dumps(obj, separators=(",", ":")).encode("utf-8"), (ip, PORT))
        except Exception as e:
            print("[send-err]", ip, e)

    def offer(ip):
        send(ip, {"t": "offer", "v": 1, "id": args.id, "name": args.name,
                  "paired": state["token"] is not None, "port": PORT})

    def build_data(t):
        if args.freeze:
            spd, cool, tripA, dte, avgF, volt, gear, gps, brg = 42, 88, 128, 456, 123, 1260, 2, 1, 135
        else:
            spd = int(50 + 45 * math.sin(t / 4.0))
            cool = int(86 + 4 * math.sin(t / 10.0))
            tripA = 100 + int(t // 3)
            dte = 520 - int(t // 5)
            avgF = 118 + int(10 * math.sin(t / 7.0))
            volt = 1250 + int(40 * math.sin(t / 3.0))
            gear = 2 if spd > 0 else 1
            gps, brg = 1, int((t * 8) % 360)
        return {"spd": spd, "cool": cool, "tripA": tripA, "tripU": 0, "dte": dte,
                "avgF": avgF, "avgFU": 0, "avgFA": 131, "avgFAU": 0,
                "volt": volt, "gear": gear, "gps": gps, "brg": brg}

    def rx_loop():
        while True:
            try:
                data, addr = s.recvfrom(4096)
            except socket.timeout:
                continue
            except Exception:
                break
            ip = addr[0]
            msg = data.decode("utf-8", "replace").strip()
            if msg == DISC:
                offer(ip)
                print("[disc] from", ip, "-> offer")
                continue
            if not msg.startswith("{"):
                continue
            try:
                j = json.loads(msg)
            except Exception:
                continue
            t = j.get("t")
            if t == "pair":
                if j.get("code") == args.code and len(str(j.get("tk", ""))) >= 16:
                    with lock:
                        state["token"] = j["tk"]
                        state["phone"] = ip
                    reply = {"t": "paired", "ok": True, "id": args.id, "name": args.name}
                    send(ip, reply)
                    for b in broadcast_addrs():
                        send(b, reply)
                    print("[pair] OK from", ip, "phone=", j.get("name"))
                else:
                    send(ip, {"t": "paired", "ok": False, "why": "code"})
                    print("[pair] REJECT from", ip, "code=", j.get("code"))
            elif t == "hello":
                with lock:
                    ok = state["token"] is not None and j.get("tk") == state["token"]
                    if ok:
                        state["phone"] = ip
                if ok:
                    send(ip, {"t": "here", "id": args.id, "name": args.name})
                    print("[hello] from", ip)

    threading.Thread(target=rx_loop, daemon=True).start()
    print("sim_head listening on UDP %d  code=%s  id=%s" % (PORT, args.code, args.id))
    t0 = time.time()
    while True:
        time.sleep(1.0)
        with lock:
            tok, phone = state["token"], state["phone"]
            if not tok:
                # 未配对: 每 2s 广播一次 offer
                if int(time.time() - t0) % 2 == 0:
                    for b in broadcast_addrs():
                        offer(b)
                continue
            state["seq"] += 1
            seq = state["seq"]
        pkt = {"t": "data", "v": 1, "id": args.id, "tk": tok, "seq": seq,
               "ts": int(time.time() * 1000), "d": build_data(time.time() - t0)}
        raw = json.dumps(pkt, separators=(",", ":")).encode("utf-8")
        try:
            s.sendto(raw, (phone, PORT))
        except Exception as e:
            print("[data-err]", e)
        if args.bcast_always or seq % 5 == 0:
            for b in broadcast_addrs():
                try:
                    s.sendto(raw, (b, PORT))
                except Exception:
                    pass
        d = pkt["d"]
        print("[data] seq=%d -> %s  spd=%s volt=%s gear=%s coolant=%s" % (seq, phone, d["spd"], d["volt"] / 100.0, d["gear"], d["cool"]))


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
