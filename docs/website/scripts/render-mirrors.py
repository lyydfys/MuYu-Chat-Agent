"""Render the multi-mirror download block into index.html.

Replaces the single hardcoded button with:

  * a primary button that runs a browser-side speed race and navigates to the winning mirror
    (no server involvement at all — the user asked to keep server load off)
  * a visible list of every verified source with its measured speed and whether it can resume
  * a JSON block the page script reads, so the source list lives in one place

All mirror URLs are `host + <github release url>`, which means a single global replacement of that
GitHub URL retargets every mirror at once when a new release ships (sync-release.sh does exactly
that).
"""

import json
import re
from pathlib import Path

SITE = Path(r"E:\MAC\docs\website")
INDEX = SITE / "index.html"
DATA = SITE / "data" / "mirrors.json"

BEGIN = "<!--mirrors:begin-->"
END = "<!--mirrors:end-->"


def human(mb_s: float) -> str:
    if mb_s >= 1:
        return f"{mb_s:.1f} MB/s"
    return f"{mb_s:.2f} MB/s"


def build_block(d: dict) -> str:
    gh = d["gh_url"]
    sources = [s for s in d["sources"] if not s.get("dead")]

    # Static href for the primary button: the fastest source that supports resume, so a visitor
    # with JavaScript disabled still gets a sensible, restartable download.
    resumable = [s for s in sources if s["resume"]]
    static_best = resumable[0] if resumable else sources[0]

    rows = []
    for i, s in enumerate(sources):
        badges = []
        if not s["resume"]:
            badges.append('<span class="mirror-badge is-warn">不可续传</span>')
        if s["cors"]:
            badges.append('<span class="mirror-badge">可测速</span>')
        if i == 0:
            badges.append('<span class="mirror-badge is-best">最快</span>')
        tag = "".join(badges)
        rows.append(
            f'        <li><a href="{s["host"]}{gh}" target="_blank" rel="noopener noreferrer">'
            f'<span class="mirror-name">{s["host"].rstrip("/").replace("https://", "")}</span>'
            f'<span class="mirror-speed mono">{human(s["mb_s"])}</span>'
            f'<span class="mirror-badges">{tag}</span></a></li>'
        )

    payload = {
        "gh": gh,
        "sources": [{"h": s["host"], "cors": s["cors"], "mb": s["mb_s"]} for s in sources],
        "fallback": d["fallback_url"],
    }

    return f"""{BEGIN}
<div class="start-actions reveal">
  <a class="btn btn--primary btn--lg" id="dlPrimary"
     href="{static_best["host"]}{gh}" data-download>下载 Android 版</a>
  <span class="dl-probe mono" id="dlProbe" role="status" aria-live="polite"></span>
  <a class="btn btn--ghost btn--lg" href="https://github.com/lyydfys/MuYu-Chat-Agent/releases/latest" target="_blank" rel="noopener noreferrer">GitHub Releases <span class="btn-tag">上游</span></a>
  <a class="text-link" href="https://qm.qq.com/q/QpooZX8f0O" target="_blank" rel="noopener">加入交流群 1062951314 <span class="arrow">↗</span></a>
</div>

<div class="mirror-box reveal">
  <div class="mirror-head">
    <span class="mono">DOWNLOAD SOURCES · {len(sources)} 个国内加速源 · 实测 {d["checked_at"]}</span>
    <span class="mirror-hint">同一文件（SHA-256 一致）。点上面「下载」会在你设备上自动测速挑最快的；也可手动选。</span>
  </div>
  <ul class="mirror-list">
{chr(10).join(rows)}
        <li class="is-local"><a href="{d["fallback_url"]}" target="_blank" rel="noopener noreferrer">
          <span class="mirror-name">本站直连（备用）</span>
          <span class="mirror-speed mono">{human(d["fallback_mb_s"])}</span>
          <span class="mirror-badges"><span class="mirror-badge is-warn">慢</span></span></a></li>
  </ul>
  <p class="mirror-note">镜像都是第三方中转，任一失效属正常现象——换下一个即可。装前务必核对下方 SHA-256。</p>
</div>
<script type="application/json" id="mirrorData">{json.dumps(payload, separators=(",", ":"))}</script>
{END}"""


def main() -> None:
    d = json.loads(DATA.read_text(encoding="utf-8"))
    block = build_block(d)
    s = INDEX.read_text(encoding="utf-8")

    if BEGIN in s and END in s:
        a = s.index(BEGIN)
        b = s.index(END) + len(END)
        s = s[:a] + block + s[b:]
        print("mirror block replaced")
    else:
        # Replace the old single-button actions block.
        m = re.search(r'<div class="start-actions reveal">.*?</div>', s, re.S)
        if not m:
            raise SystemExit("start-actions block not found")
        s = s[:m.start()] + block + s[m.end():]
        print("mirror block inserted (old actions replaced)")

    # Delivery hint now has to describe mirrors, not "官网直供".
    s = s.replace(
        "官网直供，与 GitHub 发布源同一文件；安装前请核对下方 SHA-256",
        "国内加速源中转，与 GitHub 发布源同一文件；安装前请核对下方 SHA-256")

    INDEX.write_text(s, encoding="utf-8", newline="")
    print(f"index.html now {len(s)} bytes")


if __name__ == "__main__":
    main()
