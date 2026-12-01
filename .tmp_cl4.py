import subprocess, pathlib, re
base = "HEAD"
base_files = set(subprocess.run(["git","ls-tree","-r","--name-only",base], capture_output=True, text=True).stdout.splitlines())
staged = [l.split("\t")[2] for l in subprocess.run(["git","diff","--cached","--numstat"], capture_output=True, text=True).stdout.splitlines()]
known = set(base_files) | set(staged)
def content(path):
    if path in staged:
        p = pathlib.Path(path)
        return p.read_text(encoding="utf-8") if p.exists() else ""
    r = subprocess.run(["git","show",f"{base}:{path}"], capture_output=True)
    return r.stdout.decode("utf-8","replace") if r.returncode==0 else ""
def declared(cls):
    pat = re.compile(rf"(class|object|interface|typealias|fun|enum class|annotation class) {re.escape(cls)}\b")
    for k in known:
        if not k.endswith((".kt",".java",".aidl")): continue
        if pat.search(content(k)): return k
    return None
missing=[]
for f in staged:
    if not f.endswith((".kt",".java")): continue
    for m in re.finditer(r"import (com\.muyuchat\.[\w.]+)", pathlib.Path(f).read_text(encoding="utf-8")):
        fq=m.group(1); cls=fq.split(".")[-1]
        if declared(cls): continue
        missing.append((pathlib.Path(f).name, fq))
print("  未解析:", len(missing))
for a,b in sorted(set(missing))[:12]: print("   ", a, "->", b)
