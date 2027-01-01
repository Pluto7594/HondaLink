import subprocess, sys, time, os
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
py = sys.executable
head = subprocess.Popen([py, "-u", os.path.join(ROOT, "tools", "sim_head.py"), "--code", "123456", "--name", "SIM-HEAD", "--bcast-always", "--freeze"],
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
time.sleep(0.8)
phone = subprocess.run([py, "-u", os.path.join(ROOT, "tools", "sim_phone.py"), "--code", "123456", "--ip", "127.0.0.1", "--seconds", "5"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", timeout=20)
time.sleep(0.5)
head.terminate()
try:
    hout, _ = head.communicate(timeout=5)
except Exception:
    head.kill(); hout, _ = head.communicate()
print("========== sim_phone ==========")
print(phone.stdout)
print("========== sim_head ==========")
print(hout)
