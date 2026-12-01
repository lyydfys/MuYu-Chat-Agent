"""Test the 19 user-supplied accelerator hosts.

For each host this checks, against the real v0.4.3 asset:

  1. does `host + full-github-url` resolve and serve the asset (1-byte range)
  2. does a 1 MB range download match our verified bytes exactly
  3. does the response advertise the full 642500040-byte object
  4. throughput in MB/s
  5. CORS: is `Access-Control-Allow-Origin` present on a GET carrying an Origin header?
     This decides whether the browser can time each mirror itself and pick the fastest per
     user, instead of the server doing health checks (which the user explicitly wants to avoid).

Everything is measured from this machine, which sits in the domestic network the audience uses.
"""

import hashlib
import json
import subprocess
from pathlib import Path

TAG = "v0.4.3"
ASSET = "MCA-v0.4.3-arm64-v8a.apk"
SIZE = 642500040
GH = f"https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/{TAG}/{ASSET}"
OWN = "https://mca.mac-api.xyz/downloads/" + ASSET
WORK = Path(r"E:\MAC\.dsh-tmp\m19")
CHUNK = 1024 * 1024

HOSTS = [
    "https://git.yylx.win/",
    "https://ghproxy.felicity.land/",
    "https://gh.acmsz.top/",
    "https://ghproxy.icu/",
    "https://github.tbap.top/",
    "https://fastgit.cc/",
    "https://cdn.akaere.online/",
    "https://gh-proxy.com/",
    "https://gh.catmak.name/",
    "https://ghproxy.net/",
    "https://gh.monlor.com/",
    "https://g.blfrp.cn/",
    "https://tvv.tw/",
    "https://gh.chjina.com/",
    "https://gh.nxnow.top/",
    "https://ghproxy.monkeyray.net/",
    "https://github.ikgy.top/",
    "https://jiashu.1win.eu.org/",
    "https://github.ednovas.xyz/",
]


def curl(url, rng, out, timeout=30, headers=None, dump=None):
    if out is not None and Path(out).exists():
        Path(out).unlink()
    if dump and Path(dump).exists():
        Path(dump).unlink()
    cmd = ["curl.exe", "-sS", "-L", "--max-time", str(timeout),
           "-o", str(out) if out else "NUL",
           "-w", "%{http_code} %{time_total} %{size_download} %{time_starttransfer}",
           "-A", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) MCA-Mirror-Probe/1.0"]
    if headers:
        for h in headers:
            cmd += ["-H", h]
    if dump:
        cmd += ["-D", str(dump)]
    if rng:
        cmd += ["-r", rng]
    cmd.append(url)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    p = (r.stdout or "").strip().split()
    if len(p) >= 4 and p[0].isdigit():
        return int(p[0]), float(p[1]), int(p[2]), float(p[3])
    return 0, 0.0, 0, 0.0


def cors_of(dump):
    if not dump or not Path(dump).exists():
        return None
    txt = Path(dump).read_text(encoding="utf-8", errors="replace").lower()
    for line in txt.splitlines():
        if line.startswith("access-control-allow-origin:"):
            return line.split(":", 1)[1].strip()
    return None


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    ref = WORK / "ref.bin"
    curl(OWN, f"0-{CHUNK-1}", ref, 60)
    if ref.stat().st_size != CHUNK:
        raise SystemExit("cannot build reference")
    ref_sha = hashlib.sha256(ref.read_bytes()).hexdigest()

    rows = []
    print(f"{'host':34s} {'MB/s':>5s} {'hash':>6s} {'size':>6s} {'CORS':>22s}")
    print("-" * 78)

    for host in HOSTS:
        url = host + GH
        probe = WORK / "p.bin"
        hdr = WORK / "h.txt"
        st, t, n, ttfb = curl(url, f"0-{CHUNK-1}", probe, 35,
                              headers=["Origin: https://mca.mac-api.xyz"], dump=hdr)
        sha_ok = (probe.exists() and probe.stat().st_size == CHUNK
                  and hashlib.sha256(probe.read_bytes()).hexdigest() == ref_sha)

        size_ok = False
        if sha_ok:
            h2 = WORK / "h2.txt"
            curl(url, "0-0", None, 25, dump=h2)
            if h2.exists():
                txt = h2.read_text(encoding="utf-8", errors="replace")
                for line in txt.splitlines():
                    low = line.lower()
                    if low.startswith("content-range:") and f"/{SIZE}" in line:
                        size_ok = True
                    if low.startswith("content-length:") and line.split(":")[1].strip() == str(SIZE):
                        size_ok = True

        cors = cors_of(hdr)
        mb = (n / 1024 / 1024 / t) if t and n else 0.0

        print(f"{host[:33]:34s} {mb:>5.2f} {'OK' if sha_ok else 'FAIL':>6s} "
              f"{'full' if size_ok else '?':>6s} {str(cors)[:22]:>22s}")

        if sha_ok and size_ok:
            rows.append({"host": host, "mb_s": round(mb, 2), "cors": cors,
                         "ttfb_s": round(ttfb, 3)})

    rows.sort(key=lambda x: -x["mb_s"])
    print("\nusable (verified bytes + full size):")
    for r in rows:
        print(f"  {r['mb_s']:>5.2f} MB/s  ttfb {r['ttfb_s']:>5.2f}s  cors={r['cors']}  {r['host']}")

    out = Path(r"E:\MAC\.dsh-tmp\mirrors19.json")
    out.write_text(json.dumps(rows, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\n{len(rows)}/{len(HOSTS)} usable -> {out}")
    for f in WORK.glob("*"):
        if f.suffix in (".bin", ".txt"):
            f.unlink()


if __name__ == "__main__":
    main()
