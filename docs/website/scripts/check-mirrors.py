"""Re-verify every accelerator in data/mirrors.json and update its measurements.

Maintenance loop for the mirror list. These third-party relays come and go, so the list has to be
refreshable with one command rather than hand-edited.

For each host, against the release recorded in mirrors.json:
  * does `host + github-url` serve the asset
  * class: does it honour Range (resumable) or stream the whole file regardless
  * speed in MB/s
  * CORS: can a browser read the response (required for the on-page race)
  * correctness: the bytes must match the SHA-256 prefix of the known-good file

Hosts that fail are marked `dead: true` rather than deleted, so the history of what was tried
survives; the page renderer skips them.

Usage:
    python docs/website/scripts/check-mirrors.py            # verify, update mirrors.json
    python docs/website/scripts/check-mirrors.py --dry      # report only
"""

import argparse
import datetime
import hashlib
import json
import subprocess
from pathlib import Path

SITE = Path(__file__).resolve().parents[1]
MIRRORS = SITE / "data" / "mirrors.json"
WORK = SITE.parent.parent / ".dsh-tmp" / "mirror-check"

SLICE = 1024 * 1024
CMP = 192 * 1024


def curl(url, rng, out, timeout, dump=None):
    for f in (out, dump):
        if f and Path(f).exists():
            Path(f).unlink()
    cmd = ["curl", "-sS", "-L", "--max-time", str(timeout),
           "-A", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) MCA-Mirror-Check/1.0",
           "-o", str(out) if out else "/dev/null",
           "-w", "%{http_code} %{time_total} %{size_download}"]
    if dump:
        cmd += ["-D", str(dump)]
    if rng:
        cmd += ["-r", rng]
    cmd.append(url)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    p = (r.stdout or "").strip().split()
    if len(p) >= 3 and p[0].isdigit():
        return int(p[0]), float(p[1]), int(p[2])
    return 0, 0.0, 0


def cors(dump):
    if not dump or not Path(dump).exists():
        return False
    txt = Path(dump).read_text(encoding="utf-8", errors="replace").lower()
    return "access-control-allow-origin: *" in txt


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry", action="store_true", help="report without writing")
    args = ap.parse_args()

    conf = json.loads(MIRRORS.read_text(encoding="utf-8"))
    gh = conf["gh_url"]
    fallback = conf["fallback_url"]
    WORK.mkdir(parents=True, exist_ok=True)

    # Build the reference from our own copy (it is SHA-verified at deploy time).
    ref = WORK / "ref.bin"
    st, t, n = curl(fallback, f"0-{SLICE - 1}", ref, 90)
    if not ref.exists() or ref.stat().st_size != SLICE:
        raise SystemExit("cannot fetch a reference slice from the fallback URL")
    ref_sha = hashlib.sha256(ref.read_bytes()).hexdigest()
    ref_cmp = hashlib.sha256(ref.read_bytes()[:CMP]).hexdigest()

    changed = 0
    for s in conf["sources"]:
        host = s["host"]
        out = WORK / "o.bin"
        dump = WORK / "h.txt"
        st, t, n = curl(host + gh, "0-0", out, 25, dump=dump)
        has_cors = cors(dump)
        honours_range = st == 206

        if honours_range:
            st2, t2, n2 = curl(host + gh, f"0-{SLICE - 1}", out, 40)
            ok = (out.exists() and out.stat().st_size == SLICE
                  and hashlib.sha256(out.read_bytes()).hexdigest() == ref_sha)
            mb = (n2 / 1024 / 1024 / t2) if t2 and n2 else 0.0
        else:
            st2, t2, n2 = curl(host + gh, None, out, 5)
            got = out.stat().st_size if out.exists() else 0
            head = out.read_bytes()[:CMP] if got >= CMP else (out.read_bytes() if got else b"")
            ok = got >= CMP and hashlib.sha256(head).hexdigest() == ref_cmp
            mb = (got / 1024 / 1024 / t2) if t2 and got else 0.0

        before = (s.get("mb_s"), s.get("cors"), s.get("resume"), s.get("dead"))
        s["mb_s"] = round(mb, 2)
        s["cors"] = has_cors
        s["resume"] = honours_range
        s["dead"] = not ok
        if before != (s["mb_s"], s["cors"], s["resume"], s["dead"]):
            changed += 1

        flag = "OK  " if ok else "DEAD"
        print(f"  {flag} {mb:5.2f} MB/s  {'range' if honours_range else 'whole'}  "
              f"cors={'Y' if has_cors else 'N'}  {host}")

    alive = [s for s in conf["sources"] if not s["dead"]]
    conf["sources"].sort(key=lambda x: (-x["mb_s"], x["host"]))
    print(f"\n{len(alive)}/{len(conf['sources'])} alive, {changed} changed")

    if not args.dry:
        conf["checked_at"] = datetime.date.today().isoformat()
        MIRRORS.write_text(json.dumps(conf, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"updated {MIRRORS}")
        print("next: python render-mirrors.py (or the site build) to redraw the download block")
    else:
        print("dry run: nothing written")

    for f in WORK.glob("*"):
        if f.suffix in (".bin", ".txt"):
            f.unlink()


if __name__ == "__main__":
    main()
