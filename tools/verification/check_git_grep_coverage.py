#!/usr/bin/env python3
"""Report whether a source tree is safe to inspect with `git grep`.

## The trap this exists to prevent

`git grep` only searches **tracked** files. In this repository the working tree routinely carries
hundreds of untracked files (new modules, new projections, new tests). A scan that uses `git grep`
therefore answers "no references" for a file that plainly has them, and that false answer looks
exactly like a real finding.

That is not hypothetical: during the agent-chat merge the tool was used to look for consumers of
`ChatAgentStepUi.stepStatus` and reported **zero** references, while `AgentRunStatusText.kt` was in
fact reading it. The file was untracked, so `git grep` never looked at it. The conclusion drawn
from that scan ("this field is dead") was wrong.

## What to do instead

- `Select-String` / `rg` over the directory, which read the filesystem rather than the index;
- or this script first, to learn whether `git grep` is usable at all.

Exit code 0 means "tracked == working tree for the scoped directories"; 1 means untracked files
exist under them, so `git grep` results must not be trusted as a complete answer.
"""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]

# Directories whose untracked files have bitten us. Keep this list to source trees that are
# actually scanned for references; listing the whole repo would make the answer noisy and useless
# (build output, caches, .tmp logs are routinely untracked).
SCOPES = [
    "core/agent-contract/src",
    "core/agent-runtime/src",
    "core/chat-agent-surface/src",
    "feature/chat/src",
    "feature/agent-workspace/src",
    "app/src",
]


def untracked_under(scope: str) -> list[str]:
    """Untracked, non-ignored files under `scope`."""
    result = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard", "--", scope],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        return [f"<git failed for {scope}: {result.stderr.strip()}>"]
    return [line for line in result.stdout.splitlines() if line.strip()]


def main() -> int:
    print(f"=== git grep trustworthiness check ({REPO_ROOT}) ===")
    total = 0
    for scope in SCOPES:
        if not (REPO_ROOT / scope).is_dir():
            print(f"  [skip] {scope} does not exist")
            continue
        files = untracked_under(scope)
        total += len(files)
        if not files:
            print(f"  [ok]   {scope}: fully tracked")
            continue
        print(f"  [WARN] {scope}: {len(files)} untracked file(s) invisible to git grep")
        for path in files[:5]:
            print(f"           {path}")
        if len(files) > 5:
            print(f"           ... and {len(files) - 5} more")

    print()
    if total:
        print(f"RESULT: {total} untracked source file(s) under scanned scopes.")
        print("        `git grep` results are INCOMPLETE — use rg / Select-String instead.")
        print("        Any earlier 'zero references' finding from git grep must be re-checked.")
        return 1
    print("RESULT: every scoped source tree is fully tracked; `git grep` is usable.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
