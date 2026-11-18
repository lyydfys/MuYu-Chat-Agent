import socket, base64, json, sys

HOST, PORT = "127.0.0.1", 39001
TOKEN = "testtoken-1234567890"

def connect(token=TOKEN):
    s = socket.create_connection((HOST, PORT), timeout=10)
    f = s.makefile("rwb")
    f.write(("AUTH " + token + "\n").encode()); f.flush()
    return s, f

def send(f, line):
    f.write((line + "\n").encode()); f.flush()
    return f.readline().decode().strip()

def argv_cmd(argv):
    payload = base64.b64encode(json.dumps(argv).encode()).decode()
    return "EXEC " + payload

ok = 0; fail = 0
def check(name, cond, detail=""):
    global ok, fail
    if cond: ok += 1; print(f"  PASS  {name}")
    else: fail += 1; print(f"  FAIL  {name}  {detail}")

# 1) 错误 token
s, f = connect("wrong-token")
line = f.readline().decode().strip()
check("错误 token 被拒", line.startswith("ERR auth-failed"), line)
s.close()

# 2) 正确 token
s, f = connect()
line = f.readline().decode().strip()
check("正确 token 通过", line == "OK authenticated", line)

# 3) PING
check("PING", send(f, "PING") == "OK pong")

# 4) id
resp = send(f, argv_cmd(["id"]))
body = json.loads(base64.b64decode(resp[3:]).decode()) if resp.startswith("OK ") else {}
check("id 以 shell 身份运行", resp.startswith("OK ") and "uid=2000" in body.get("stdout",""), str(body)[:120])

# 5) 白名单外命令
resp = send(f, argv_cmd(["ls", "/"]))
check("白名单外命令被拒", resp.startswith("ERR command-not-allowed"), resp)

# 6) input 注入（真实点击）
resp = send(f, argv_cmd(["input", "keyevent", "KEYCODE_WAKEUP"]))
check("input keyevent 可执行", resp.startswith("OK ") and json.loads(base64.b64decode(resp[3:]).decode()).get("code") == 0, resp[:100])

# 7) screencap
resp = send(f, argv_cmd(["screencap", "-p", "/data/local/tmp/mca-shield.png"]))
check("screencap 可执行", resp.startswith("OK "), resp[:100])

# 8) 未知命令
check("未知命令被拒", send(f, "FOO").startswith("ERR unknown-command"))
s.close()
print(f"  结果: {ok} 通过, {fail} 失败")
sys.exit(0 if fail == 0 else 1)