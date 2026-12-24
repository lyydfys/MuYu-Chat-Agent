"""Offline checks for current MCA guides. Historical notes retain their own versions."""
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[2]
PAGES = ["README.md", "CONTRIBUTING.md", "IMPLEMENTATION_STATUS.md", "THIRD_PARTY_NOTICES.md"]
PAGES += [f"docs/{name}.md" for name in (
    "README", "AGENT_GUIDE", "ARCHITECTURE", "BENCHMARKS", "BUILD", "INFERENCE_ENGINE",
    "MODEL_COMPATIBILITY", "MODEL_OPTIMIZATION", "RELEASE", "SPECULATIVE_DECODING",
    "TROUBLESHOOTING", "WEB_SEARCH", "PERMISSIONS", "CLOUD_API",
)]
LINK = re.compile(r'\]\(([^\s)]+)|<img\s[^>]*?src="([^"]+)"')


def read(name):
    return (ROOT / name).read_text(encoding="utf-8-sig")


def main():
    gradle = read("app/build.gradle.kts")
    version = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', gradle, re.M)[1]
    code = re.search(r'^\s*versionCode\s*=\s*(\d+)', gradle, re.M)[1]
    engine = read("core/engine/build.gradle.kts")
    litert = re.search(r'litertlm-android:([\d.]+)', engine)[1]
    release = f"docs/releases/v{version}.md"
    requirements = {
        "README.md": [release, f"LiteRT-LM {litert}"],
        "docs/README.md": [Path(release).relative_to("docs").as_posix()],
        "IMPLEMENTATION_STATUS.md": [f"v{version} / versionCode {code}"],
        "docs/BUILD.md": [f"LiteRT-LM {litert}", "JAVA_25_HOME"],
        "docs/RELEASE.md": ["MCA_HEXAGON_SDK_ROOT", "release.ps1"],
        release: [f"versionCode {code}", f"MCA-v{version}-arm64-v8a.apk.sha256"],
    }
    errors = []
    links = 0
    for name in [*PAGES, release]:
        if not (ROOT / name).is_file():
            errors.append(f"Missing page {name}")
            continue
        text = read(name)
        for required in requirements.get(name, []):
            if required not in text:
                errors.append(f"{name} missing {required}")
        for target, src in LINK.findall(text):
            url = urlsplit(target or src)
            if url.scheme or url.netloc or not url.path:
                continue
            links += 1
            dest = ((ROOT / name).parent / unquote(url.path)).resolve()
            if not dest.is_relative_to(ROOT) or not dest.exists():
                errors.append(f"{name} broken path {url.path}")
    if errors:
        raise SystemExit("\n".join(errors))
    print(f"PASS v{version} ({code}), {len(PAGES)+1} pages, {links} local links, LiteRT-LM {litert}")


if __name__ == "__main__":
    main()
