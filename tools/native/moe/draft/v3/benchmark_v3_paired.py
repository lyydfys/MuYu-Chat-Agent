"""Paired P2 vs independent V3 host benchmark on the frozen Wave-4 holdout.

Scope and honesty contract
--------------------------
* This is the Windows CPU ``contest_wide`` harness (width 5, seed 42, limit 192,
  six threads, 16,384 context, fixed sampler). It is NOT Android throughput.
* The Wave-4 holdout prompt text must not be read unless the caller either
  passes ``--frozen <freeze.json>`` (hash-checked freeze) or explicitly opts
  into ``--allow-holdout`` for development. The opt-in is recorded in the
  summary and never yields a blind-holdout claim.
* Native rows are never fabricated. If no runner can be found the script exits
  with an error and writes no summary.
* Per-task rows keep the native accounting:
  ``L_host = (generated - 1) / rounds`` and ``full_tps = generated / total``.
  EOG tasks are included; no task is dropped to make the comparison look better.
* Bootstrap resamples tasks (the paired unit) 10,000 times with RNG seed 42 and
  reports percentile 95% CIs for the two mean differences.

Outputs (none are overwritten)
------------------------------
``--out summary.json``
    final summary (this file is created exclusively).
``<stem>.jsonl``
    one paired row per task with both baselines' metrics and differences.
``<stem>.p2.jsonl`` / ``<stem>.v3.jsonl``
    merged native rows per model, in task order (tokens included).
``<stem>.<model>.<begin>-<end>.native.jsonl``
    raw per-process native output retained as evidence.
``<stem>.<model>.<begin>-<end>.stderr.log`` / ``.stdout.log``
    native process logs.

Exit codes: 0 valid paired result produced (read ``verdict``); 1 error/invalid
data; 2 argument error; 3 holdout locked (no --frozen/--allow-holdout);
4 --require-win was set and the pre-registered rule did not pass.
"""

from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import json
import math
import os
import random
import re
import subprocess
import sys
import time
from pathlib import Path

# Frozen host protocol (handoff 08 sections 5C/6B). Do not tune per dataset.
WIDTH = 5
LIMIT = 192
SEED = 42
CONTEXT = 16384
THREADS = 6
SAMPLING = {
    "temperature": 0.6,
    "top_k": 20,
    "top_p": 0.9,
    "min_p": 0.0,
    "repeat_penalty": 1.05,
    "repeat_last_n": 64,
    "seed": SEED,
}
BOOTSTRAP_RESAMPLES = 10000
BOOTSTRAP_SEED = 42
BOOTSTRAP_ALPHA = 0.05

P2_RAW_SHA256 = "ba43e1c6c960162b23119a2f2d05908bac73a9893eaf15af233469685d2a7fe3"
P2_ADAPTED_SHA256 = "c0bdf44ced95cc7a6def516cae01365abe7e9c71238a4b08411da44c0606e59c"

FORMAT = "MCAV3PAIRED01"
ROW_FORMAT = "MCAV3PAIREDROW01"
HOLDOUT_LOCKED_EXIT = 3
REQUIRE_WIN_EXIT = 4


class PairedError(RuntimeError):
    """A protocol, data-integrity or runner failure (never silently skipped)."""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise PairedError(message)


def utc_now() -> str:
    return _dt.datetime.now(_dt.timezone.utc).isoformat()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        while True:
            chunk = stream.read(4 * 1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def load_json(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def file_info(path: Path) -> dict:
    path = Path(path)
    require(path.is_file(), f"missing input file: {path}")
    return {"path": str(path.resolve()), "bytes": path.stat().st_size, "sha256": sha256_file(path)}


def write_new_text(path: Path, text: str) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def write_new_json(path: Path, value) -> None:
    write_new_text(path, json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n")


# ---------------------------------------------------------------------------
# Prompts and task families
# ---------------------------------------------------------------------------


def read_prompt_binary(path: Path) -> list[str]:
    """Read the native prompt fixture: <i32 count>, then count * <i32 len><utf8>."""
    raw = Path(path).read_bytes()
    require(len(raw) >= 4, "prompt fixture is truncated (no count)")
    count = int.from_bytes(raw[:4], "little", signed=True)
    require(1 <= count <= 4096, f"invalid prompt count {count}")
    offset = 4
    prompts = []
    for index in range(count):
        require(offset + 4 <= len(raw), f"prompt fixture truncated at task {index}")
        size = int.from_bytes(raw[offset : offset + 4], "little", signed=True)
        offset += 4
        require(0 < size <= 8192, f"invalid prompt length {size} at task {index}")
        require(offset + size <= len(raw), f"prompt fixture truncated in task {index}")
        text = raw[offset : offset + size].decode("utf-8")
        offset += size
        require("<|" not in text, f"task {index} prompt contains reserved '<|'")
        prompts.append(text)
    require(offset == len(raw), "prompt fixture has trailing bytes")
    return prompts


def _manifest_tasks(manifest) -> list[dict]:
    if isinstance(manifest, dict):
        tasks = manifest.get("tasks")
        if tasks is None and isinstance(manifest.get("prompts"), list):
            tasks = manifest["prompts"]
    else:
        tasks = manifest
    require(isinstance(tasks, list) and tasks, "prompt manifest has no tasks")
    result = []
    for index, item in enumerate(tasks):
        if isinstance(item, str):
            result.append({"prompt": item})
        elif isinstance(item, dict) and isinstance(item.get("prompt"), str):
            result.append(item)
        else:
            raise PairedError(f"prompt manifest task {index} has no prompt text")
    return result


def family_of(prompt: str, explicit: str | None = None) -> str:
    if explicit:
        value = str(explicit).strip().lower()
        if "pelican" in value or "鹈鹕" in value:
            return value
        return value
    low = prompt.lower()
    if ("pelican" in low or "鹈鹕" in prompt) and (
        "bicycl" in low or "cycling" in low or "bike" in low or "自行车" in prompt
    ):
        return "english_pelican" if prompt.isascii() else "chinese_pelican"
    return "other"


def load_prompts(path: Path, manifest_path: Path | None = None) -> dict:
    """Load prompts from the native binary, or from a JSON manifest directly."""
    path = Path(path)
    require(path.is_file(), f"missing prompts: {path}")
    manifest = None
    if manifest_path is not None:
        manifest_path = Path(manifest_path)
        require(manifest_path.is_file(), f"missing prompt manifest: {manifest_path}")
        manifest = load_json(manifest_path)
    if path.suffix.lower() == ".json":
        manifest = load_json(path) if manifest is None else manifest
        items = _manifest_tasks(manifest)
        prompts = [item["prompt"] for item in items]
        explicit_families = [
            item.get("family") or item.get("group") or item.get("family_id") for item in items
        ]
    else:
        prompts = read_prompt_binary(path)
        explicit_families = [None] * len(prompts)
    if manifest is not None:
        items = _manifest_tasks(manifest)
        require(len(items) == len(prompts), "prompt manifest count differs from prompts")
        for index, item in enumerate(items):
            if isinstance(item.get("sha256"), str):
                actual = hashlib.sha256(prompts[index].encode("utf-8")).hexdigest()
                require(actual == item["sha256"].lower(), f"prompt {index} sha256 differs from manifest")
            if explicit_families[index] is None:
                explicit_families[index] = item.get("family") or item.get("group") or item.get("family_id")
    families = [family_of(text, explicit_families[i]) for i, text in enumerate(prompts)]
    return {
        "prompts": prompts,
        "families": families,
        "binary": path.suffix.lower() != ".json",
        "manifest": str(Path(manifest_path).resolve()) if manifest_path else None,
    }


# ---------------------------------------------------------------------------
# Native row accounting and metrics
# ---------------------------------------------------------------------------


def _finite(value) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def row_metrics(row: dict, *, expected_kind: str, task: int) -> dict:
    """Validate one native contest_wide row and return host metrics."""
    require(isinstance(row, dict), f"task {task}: row is not an object")
    for key in ("task", "kind", "seed", "limit", "width"):
        require(key in row, f"task {task}: missing {key}")
    require(row["task"] == task, f"task {task}: row task index differs ({row['task']})")
    require(row["kind"] == expected_kind, f"task {task}: kind {row['kind']!r} != {expected_kind!r}")
    require(row["width"] == WIDTH, f"task {task}: width {row['width']} != {WIDTH}")
    require(row["limit"] == LIMIT, f"task {task}: limit {row['limit']} != {LIMIT}")
    require(row["seed"] == SEED, f"task {task}: seed {row['seed']} != {SEED}")

    generated = row.get("generated")
    rounds = row.get("rounds")
    accepted = row.get("accepted")
    drafted = row.get("drafted")
    eog = row.get("eog")
    hist = row.get("hist")
    tokens = row.get("tokens")
    for name, value in (("generated", generated), ("rounds", rounds), ("accepted", accepted),
                        ("drafted", drafted), ("eog", eog)):
        require(isinstance(value, int) and not isinstance(value, bool), f"task {task}: {name} must be an integer")
    require(isinstance(hist, list) and len(hist) == WIDTH + 1, f"task {task}: hist must have {WIDTH + 1} bins")
    require(all(isinstance(v, int) and v >= 0 for v in hist), f"task {task}: invalid hist")
    require(isinstance(tokens, list) and all(isinstance(t, int) and t >= 0 for t in tokens),
            f"task {task}: invalid tokens")
    require(eog in (0, 1), f"task {task}: eog must be 0 or 1")
    require(generated > 1 and rounds > 0, f"task {task}: empty generation/rounds")
    require(len(tokens) == generated, f"task {task}: token count {len(tokens)} != generated {generated}")
    require(generated == 1 + rounds + accepted - eog,
            f"task {task}: generated accounting mismatch")
    require(rounds == sum(hist), f"task {task}: rounds != sum(hist)")
    require(sum(i * value for i, value in enumerate(hist)) == accepted,
            f"task {task}: accepted != sum(i*hist[i])")
    require(accepted <= drafted <= WIDTH * rounds, f"task {task}: accepted/drafted bounds violated")
    require(generated == LIMIT or eog == 1, f"task {task}: stopped before the limit without EOG")

    timing = {}
    for key in ("ttft", "decode", "total", "propose", "target", "injection", "sampling_and_rollback"):
        value = row.get(key)
        require(_finite(value) and value >= 0, f"task {task}: invalid timing {key}={value!r}")
        timing[key] = float(value)
    require(timing["total"] > 0 and timing["decode"] > 0, f"task {task}: non-positive timing")
    require(timing["total"] + 1e-9 >= timing["decode"], f"task {task}: total < decode")

    return {
        "task": task,
        "generated": generated,
        "rounds": rounds,
        "accepted": accepted,
        "drafted": drafted,
        "eog": bool(eog),
        "partial": row.get("partial"),
        "full": row.get("full"),
        "rollback": row.get("rollback"),
        # Host accounting: the first sampled token is not draft delivery.
        "delivery": (generated - 1) / rounds,
        "full_tokens_per_second": generated / timing["total"],
        "decode_tokens_per_second": (generated - 1) / timing["decode"],
        "draft_ms_per_round": timing["propose"] * 1000.0 / rounds,
        "commit_ms_per_round": timing["injection"] * 1000.0 / rounds,
        "target_ms_per_round": timing["target"] * 1000.0 / rounds,
        "ttft_s": timing["ttft"],
        "decode_s": timing["decode"],
        "total_s": timing["total"],
        "tokens_sha256": hashlib.sha256(
            (",".join(str(t) for t in tokens)).encode("ascii")
        ).hexdigest(),
    }


def parse_model_rows(text: str, kind: str, tasks: list[int]) -> list[dict]:
    rows = []
    for line_number, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            continue
        try:
            row = json.loads(line)
        except json.JSONDecodeError as error:
            raise PairedError(f"native row line {line_number} is not JSON: {error}") from error
        rows.append(row)
    require(len(rows) == len(tasks), f"native output has {len(rows)} rows, expected {len(tasks)}")
    require([row.get("task") for row in rows] == list(tasks), "native task order/indices differ")
    return rows


# ---------------------------------------------------------------------------
# Bootstrap and paired summary
# ---------------------------------------------------------------------------


def bootstrap_ci(values: list[float], *, resamples: int = BOOTSTRAP_RESAMPLES,
                 seed: int = BOOTSTRAP_SEED, alpha: float = BOOTSTRAP_ALPHA) -> dict:
    """Paired (task-level) bootstrap of the mean difference; percentile CI."""
    require(values, "bootstrap needs at least one task")
    require(resamples >= 100, "bootstrap resamples too small")
    rng = random.Random(seed)
    sample = [float(v) for v in values]
    size = len(sample)
    means = []
    total = 0.0
    for _ in range(resamples):
        subtotal = 0.0
        for _ in range(size):
            subtotal += sample[rng.randrange(size)]
        mean = subtotal / size
        means.append(mean)
        total += mean
    means.sort()
    low_index = int(math.floor(alpha / 2.0 * resamples))
    high_index = min(resamples - 1, int(math.ceil((1.0 - alpha / 2.0) * resamples)) - 1)
    mean_of_means = total / resamples
    variance = sum((value - mean_of_means) ** 2 for value in means) / max(1, resamples - 1)
    point = sum(sample) / size
    return {
        "method": "task-level paired percentile bootstrap",
        "resamples": resamples,
        "seed": seed,
        "alpha": alpha,
        "tasks": size,
        "point_mean_diff": point,
        "bootstrap_mean_diff": mean_of_means,
        "bootstrap_se": math.sqrt(variance),
        "ci95": [means[low_index], means[high_index]],
        "lower_gt_zero": means[low_index] > 0.0,
        "upper_lt_zero": means[high_index] < 0.0,
    }


def _model_summary(metrics: list[dict]) -> dict:
    count = len(metrics)
    generated = sum(m["generated"] for m in metrics)
    first_tokens = sum(m["generated"] - 1 for m in metrics)
    rounds = sum(m["rounds"] for m in metrics)
    total_s = sum(m["total_s"] for m in metrics)
    decode_s = sum(m["decode_s"] for m in metrics)
    require(count > 0 and rounds > 0, "empty metrics")
    return {
        "tasks": count,
        "generated_tokens": generated,
        "delivery_tokens": first_tokens,
        "rounds": rounds,
        "eog_tasks": sum(1 for m in metrics if m["eog"]),
        "mean_delivery": sum(m["delivery"] for m in metrics) / count,
        "pooled_delivery": first_tokens / rounds,
        "mean_full_tokens_per_second": sum(m["full_tokens_per_second"] for m in metrics) / count,
        "pooled_full_tokens_per_second": generated / total_s,
        "mean_decode_tokens_per_second": sum(m["decode_tokens_per_second"] for m in metrics) / count,
        "mean_draft_ms_per_round": sum(m["draft_ms_per_round"] for m in metrics) / count,
        "mean_target_ms_per_round": sum(m["target_ms_per_round"] for m in metrics) / count,
        "mean_commit_ms_per_round": sum(m["commit_ms_per_round"] for m in metrics) / count,
        "mean_total_s": sum(m["total_s"] for m in metrics) / count,
    }


def _paired_block(p2: list[dict], v3: list[dict]) -> dict:
    require(len(p2) == len(v3) and p2, "model task sets differ")
    delivery_diffs = [b["delivery"] - a["delivery"] for a, b in zip(p2, v3)]
    speed_diffs = [
        b["full_tokens_per_second"] - a["full_tokens_per_second"] for a, b in zip(p2, v3)
    ]
    p2_summary = _model_summary(p2)
    v3_summary = _model_summary(v3)
    delivery_boot = bootstrap_ci(delivery_diffs)
    speed_boot = bootstrap_ci(speed_diffs)

    def wins(diffs: list[float]) -> dict:
        return {
            "v3": sum(1 for d in diffs if d > 0),
            "p2": sum(1 for d in diffs if d < 0),
            "tie": sum(1 for d in diffs if d == 0),
        }

    mean_delivery_diff = sum(delivery_diffs) / len(delivery_diffs)
    mean_speed_diff = sum(speed_diffs) / len(speed_diffs)
    pooled_delivery_diff = v3_summary["pooled_delivery"] - p2_summary["pooled_delivery"]
    pooled_speed_diff = v3_summary["pooled_full_tokens_per_second"] - p2_summary["pooled_full_tokens_per_second"]
    per_task = []
    for index, (a, b) in enumerate(zip(p2, v3)):
        per_task.append(
            {
                "task": index,
                "p2_delivery": a["delivery"],
                "v3_delivery": b["delivery"],
                "delivery_diff": b["delivery"] - a["delivery"],
                "p2_full_tokens_per_second": a["full_tokens_per_second"],
                "v3_full_tokens_per_second": b["full_tokens_per_second"],
                "speed_diff": b["full_tokens_per_second"] - a["full_tokens_per_second"],
                "p2_generated": a["generated"],
                "v3_generated": b["generated"],
                "p2_rounds": a["rounds"],
                "v3_rounds": b["rounds"],
                "p2_accepted": a["accepted"],
                "v3_accepted": b["accepted"],
                "p2_eog": a["eog"],
                "v3_eog": b["eog"],
                "p2_tokens_sha256": a["tokens_sha256"],
                "v3_tokens_sha256": b["tokens_sha256"],
            }
        )
    return {
        "p2": p2_summary,
        "v3": v3_summary,
        "mean_delivery_diff": mean_delivery_diff,
        "mean_speed_diff": mean_speed_diff,
        "pooled_delivery_diff": pooled_delivery_diff,
        "pooled_speed_diff": pooled_speed_diff,
        "delivery_bootstrap": delivery_boot,
        "speed_bootstrap": speed_boot,
        "per_task_wins": {"delivery": wins(delivery_diffs), "speed": wins(speed_diffs)},
        "per_task": per_task,
        "means_and_pooled_both_higher": (
            mean_delivery_diff > 0 and mean_speed_diff > 0
            and pooled_delivery_diff > 0 and pooled_speed_diff > 0
        ),
        "both_ci95_lower_gt_zero": delivery_boot["lower_gt_zero"] and speed_boot["lower_gt_zero"],
    }


def _verdict(paired: dict) -> tuple[str, str]:
    point = paired["means_and_pooled_both_higher"]
    ci = paired["both_ci95_lower_gt_zero"]
    if point and ci:
        return (
            "STABLE_ADVANTAGE",
            "Both task-mean differences and both pooled metrics are > 0, and the "
            "95% task-bootstrap CIs for both mean differences lie above 0 on this set. "
            "Requires correctness review; do not generalize beyond this frozen set.",
        )
    if (
        paired["mean_delivery_diff"] > 0
        or paired["mean_speed_diff"] > 0
        or paired["pooled_delivery_diff"] > 0
        or paired["pooled_speed_diff"] > 0
    ):
        return (
            "IMPROVEMENT_INSUFFICIENT_EVIDENCE",
            "At least one point estimate improved, but the pre-registered rule "
            "(two task-mean differences > 0, pooled metrics higher, both CI lower "
            "bounds > 0) is not satisfied. Report as insufficient evidence.",
        )
    return (
        "NO_IMPROVEMENT",
        "The pre-registered advantage rule is not satisfied; V3 does not win this paired run.",
    )


def _pelican_indices(families: list[str]) -> list[int]:
    return [i for i, family in enumerate(families) if "pelican" in family.lower() or "鹈鹕" in family]


def analyze(p2_rows: list[dict], v3_rows: list[dict], families: list[str],
            *, kind_p2: str = "dflash2", kind_v3: str = "prefix") -> dict:
    """Validate native rows and build the paired analysis object."""
    require(len(p2_rows) == len(v3_rows) == len(families), "task counts differ")
    require(len(p2_rows) >= 1, "no tasks")
    p2 = [row_metrics(row, expected_kind=kind_p2, task=i) for i, row in enumerate(p2_rows)]
    v3 = [row_metrics(row, expected_kind=kind_v3, task=i) for i, row in enumerate(v3_rows)]
    paired = _paired_block(p2, v3)
    excluded = _pelican_indices(families)
    kept = [i for i in range(len(families)) if i not in set(excluded)]
    sensitivity = None
    if excluded and kept:
        sub_p2 = [p2[i] for i in kept]
        sub_v3 = [v3[i] for i in kept]
        sub = _paired_block(sub_p2, sub_v3)
        sensitivity = {
            "excluded_task_indices": excluded,
            "excluded_families": sorted({families[i] for i in excluded}),
            "remaining_tasks": len(kept),
            "mean_delivery_diff": sub["mean_delivery_diff"],
            "mean_speed_diff": sub["mean_speed_diff"],
            "pooled_delivery_diff": sub["pooled_delivery_diff"],
            "pooled_speed_diff": sub["pooled_speed_diff"],
            "delivery_bootstrap": sub["delivery_bootstrap"],
            "speed_bootstrap": sub["speed_bootstrap"],
            "means_and_pooled_both_higher": sub["means_and_pooled_both_higher"],
            "both_ci95_lower_gt_zero": sub["both_ci95_lower_gt_zero"],
            "verdict": _verdict(sub)[0],
        }
    else:
        sensitivity = {
            "excluded_task_indices": excluded,
            "excluded_families": sorted({families[i] for i in excluded}),
            "remaining_tasks": len(kept),
            "note": "no pelican-family task found; sensitivity equals the full set"
            if not excluded else "all tasks excluded; sensitivity not computable",
            "verdict": "NOT_APPLICABLE",
        }
    verdict, rationale = _verdict(paired)
    return {
        "verdict": verdict,
        "rationale": rationale,
        "paired": paired,
        "sensitivity_excluding_english_pelican": sensitivity,
    }


# ---------------------------------------------------------------------------
# Runner discovery and freeze verification
# ---------------------------------------------------------------------------


def runner_search_dirs() -> list[Path]:
    here = Path(__file__).resolve().parent
    temp = Path(os.environ.get("TEMP", os.environ.get("TMP", ""))) if (os.environ.get("TEMP") or os.environ.get("TMP")) else None
    roots = [
        here,
        Path.cwd(),
        Path("E:/MAC/.verify/qwen4-mobile/exp14-v3-20tps-20261219-145745/native"),
        Path("E:/model/artifacts"),
        Path("D:/mca-independent-v3-bench"),
        Path("C:/mca-independent-v3-bench"),
    ]
    if temp is not None:
        roots += [temp / "mca-independent-v3-wave2", temp / "mca-independent-v3-wave3"]
    return roots


RUNNER_NAMES = (
    "contest-prefix-r4.exe",
    "contest-prefix-r4cal.exe",
    "contest-prefix-r4",
    "contest-prefix-r4cal",
    "contest-wide.exe",
    "contest-wide",
    "contest_wide.exe",
    "contest_wide",
    "contest.exe",
    "contest",
)


def discover_runners() -> list[dict]:
    found = []
    seen = set()
    env = os.environ.get("MCA_V3_CONTEST_RUNNER")
    candidates = [Path(env)] if env else []
    for directory in runner_search_dirs():
        if not directory.is_dir():
            continue
        for name in RUNNER_NAMES:
            path = directory / name
            if path.is_file() and str(path.resolve()).lower() not in seen:
                seen.add(str(path.resolve()).lower())
                candidates.append(path)
    for path in candidates:
        if path.is_file() and str(path.resolve()).lower() not in {c["path"].lower() for c in found}:
            found.append({"path": str(path.resolve()), "bytes": path.stat().st_size,
                          "sha256": sha256_file(path)})
    return found


def resolve_runner(explicit: str | None) -> dict:
    if explicit:
        path = Path(explicit)
        require(path.is_file(), f"runner not found: {path}")
        return {"path": str(path.resolve()), "bytes": path.stat().st_size, "sha256": sha256_file(path)}
    found = discover_runners()
    require(bool(found), "no contest runner found; pass --runner <contest-prefix-r4.exe> (root provides it)")
    # Prefer the plain r4 prefix runner when several are present.
    found.sort(key=lambda item: RUNNER_NAMES.index(Path(item["path"]).name)
               if Path(item["path"]).name in RUNNER_NAMES else len(RUNNER_NAMES))
    return found[0]


def verify_runner_receipt(receipt_path: Path, runner: Path) -> dict:
    receipt = load_json(receipt_path)
    require(isinstance(receipt, list) and len(receipt) >= 2, "runner receipt is not a build record list")
    expected_stem = Path(receipt_path).name.removesuffix("-build.json")
    require(Path(receipt[1]["Path"]).stem == expected_stem, "runner receipt path/binary mismatch")
    require(Path(receipt[1]["Path"]).resolve() == Path(runner).resolve(),
            "runner does not match the binary in its build receipt")
    for record in receipt:
        path = Path(record["Path"])
        require(path.is_file(), f"receipt input missing: {path}")
        require(sha256_file(path) == str(record["Hash"]).lower(), f"receipt input changed: {path}")
    return {
        "path": str(Path(receipt_path).resolve()),
        "sha256": sha256_file(receipt_path),
        "runner_sha256": sha256_file(runner),
        "verified": True,
        "records": len(receipt),
        "powers": receipt[1].get("Powers"),
    }


def _norm_hash(value) -> str | None:
    if value is None:
        return None
    return str(value).strip().lower()


def _pick(mapping: dict, *names):
    """Accept the handoff's snake_case names and the test's camelCase aliases."""
    for name in names:
        if name in mapping:
            return mapping[name]
    return None


def verify_frozen(freeze_path: Path, *, target: Path, draft_p2: Path, draft_v3: Path,
                  runner: Path, prompts_path: Path, manifest_path: Path | None,
                  protocol_path: Path | None, p2_source: Path | None) -> dict:
    """Validate a freeze.json against the actual inputs before reading holdout."""
    freeze_path = Path(freeze_path)
    require(freeze_path.is_file(), f"freeze file not found: {freeze_path}")
    freeze = load_json(freeze_path)
    require(isinstance(freeze, dict), "freeze must be a JSON object")
    checks: list[dict] = []

    def check(name: str, expected, actual) -> None:
        checks.append({"name": name, "expected": expected, "actual": actual,
                       "ok": expected == actual})
        require(expected == actual, f"frozen {name} mismatch: expected {expected!r}, got {actual!r}")

    draft_sha = _pick(freeze, "draft_sha256", "draftSha256", "draftSha")
    target_sha = _pick(freeze, "target_sha256", "targetSha256")
    require(draft_sha is not None, "freeze lacks required draft_sha256")
    require(target_sha is not None, "freeze lacks required target_sha256")
    require("width" in freeze, "freeze lacks required width")
    check("draft_sha256", _norm_hash(draft_sha), sha256_file(draft_v3))
    check("target_sha256", _norm_hash(target_sha), sha256_file(target))

    p2_sha = _pick(freeze, "p2_sha256", "p2Sha256", "p2_adapted_sha256")
    if p2_sha is not None:
        check("p2_sha256", _norm_hash(p2_sha), sha256_file(draft_p2))
    p2_source_sha = _pick(freeze, "p2_source_sha256", "p2SourceSha256")
    if p2_source_sha is not None:
        require(p2_source is not None and Path(p2_source).is_file(),
                "freeze pins p2_source_sha256 but --p2-source was not provided")
        check("p2_source_sha256", _norm_hash(p2_source_sha), sha256_file(p2_source))
    runner_sha = _pick(freeze, "runner_sha256", "runnerSha256")
    if runner_sha is not None:
        check("runner_sha256", _norm_hash(runner_sha), sha256_file(runner))
    prompts_sha = _pick(freeze, "prompts_sha256", "promptsSha256", "holdout_prompts_sha256")
    if prompts_sha is not None:
        check("prompts_sha256", _norm_hash(prompts_sha), sha256_file(prompts_path))
    prompts_manifest_sha = _pick(freeze, "prompts_manifest_sha256", "promptsManifestSha256")
    if prompts_manifest_sha is not None:
        require(manifest_path is not None and Path(manifest_path).is_file(),
                "freeze pins prompts_manifest_sha256 but --prompt-manifest was not provided")
        check("prompts_manifest_sha256", _norm_hash(prompts_manifest_sha),
              sha256_file(manifest_path))
    holdout_manifest_sha = _pick(freeze, "holdout_manifest_sha256", "holdoutManifestSha256")
    if holdout_manifest_sha is not None:
        if manifest_path is not None and Path(manifest_path).is_file():
            check("holdout_manifest_sha256", _norm_hash(holdout_manifest_sha),
                  sha256_file(manifest_path))
        elif prompts_path.suffix.lower() == ".json":
            check("holdout_manifest_sha256", _norm_hash(holdout_manifest_sha),
                  sha256_file(prompts_path))
        else:
            raise PairedError("freeze pins holdout_manifest_sha256 but no prompt manifest was given")
    # Host comparison protocol: prefer the explicit comparison block. The device
    # freeze's own width/cache/limit are allowed to differ from the 192-token host
    # limit (device limit is 8192), so only comparison.* governs host 5/42/192.
    comparison = freeze.get("comparison") or freeze.get("paired") or freeze.get("host_comparison") or {}
    require(isinstance(comparison, dict), "freeze comparison block is not an object")
    host_width = comparison.get("width", freeze.get("width"))
    check("width", WIDTH, int(host_width))
    if "seed" in freeze:
        check("seed", SEED, int(freeze["seed"]))
    if "seed" in comparison:
        check("comparison.seed", SEED, int(comparison["seed"]))
    if "limit" in comparison:
        check("comparison.limit", LIMIT, int(comparison["limit"]))
    elif "output_limit" in freeze:
        check("output_limit", LIMIT, int(freeze["output_limit"]))
    if "threads" in comparison:
        check("comparison.threads", THREADS, int(comparison["threads"]))
    if "context" in comparison:
        check("comparison.context", CONTEXT, int(comparison["context"]))
    if "cache_mib" in freeze:
        require(isinstance(freeze["cache_mib"], int) and freeze["cache_mib"] > 0,
                "freeze cache_mib is not a positive integer")
    draft_kind = _pick(freeze, "draft_kind", "draftKind")
    if draft_kind is not None:
        require(draft_kind in ("draft-mca-v3", "mca-v3"), "freeze draft_kind is not V3")
    spec_type = _pick(freeze, "spec_type", "specType")
    if spec_type is not None:
        check("spec_type", "draft-mca-v3", spec_type)
    if "model" in freeze and isinstance(freeze["model"], dict):
        if "sha256" in freeze["model"]:
            check("model.sha256", _norm_hash(freeze["model"]["sha256"]), sha256_file(target))

    protocol = None
    protocol_sha = _pick(freeze, "protocol_sha256", "protocolSha256")
    if protocol_sha is not None:
        candidate = Path(protocol_path) if protocol_path else freeze_path.parent / "protocol.json"
        require(candidate.is_file(), f"freeze pins protocol_sha256 but protocol file is missing: {candidate}")
        protocol = {"path": str(candidate.resolve()), "sha256": sha256_file(candidate)}
        check("protocol_sha256", _norm_hash(protocol_sha), protocol["sha256"])
    elif protocol_path and Path(protocol_path).is_file():
        protocol = {"path": str(Path(protocol_path).resolve()), "sha256": sha256_file(protocol_path)}

    return {
        "mode": "frozen",
        "blind_eligible": True,
        "freeze_path": str(freeze_path.resolve()),
        "freeze_sha256": sha256_file(freeze_path),
        "protocol": protocol,
        "checks": checks,
    }


# ---------------------------------------------------------------------------
# Execution
# ---------------------------------------------------------------------------


def execution_plan(task_count: int, order: str) -> list[tuple[str, int, int]]:
    require(task_count >= 1, "no tasks")
    if order == "p2-v3":
        return [("p2", 0, task_count), ("v3", 0, task_count)]
    if order == "v3-p2":
        return [("v3", 0, task_count), ("p2", 0, task_count)]
    require(order == "alternating", f"unknown order {order}")
    half = task_count // 2
    groups = [(0, half), (half, task_count)] if half else [(0, task_count)]
    plan: list[tuple[str, int, int]] = []
    for group_index, (begin, end) in enumerate(groups):
        if group_index % 2 == 0:
            plan += [("p2", begin, end), ("v3", begin, end)]
        else:
            plan += [("v3", begin, end), ("p2", begin, end)]
    return plan


def runner_argv(runner: Path, kind: str, target: Path, draft: Path, prompts_path: Path,
                output: Path, begin: int, end: int) -> list[str]:
    args = [
        kind, str(target), str(draft), str(prompts_path), str(output),
        str(WIDTH), str(LIMIT), str(SEED), str(begin), str(end), "-1",
    ]
    if Path(runner).suffix.lower() == ".py":
        return [sys.executable, str(runner), *args]
    return [str(runner), *args]


def run_native(argv: list[str], stdout_log: Path, stderr_log: Path) -> float:
    started = time.perf_counter()
    with stdout_log.open("xb") as out_stream, stderr_log.open("xb") as err_stream:
        result = subprocess.run(argv, stdout=out_stream, stderr=err_stream, check=False)
    elapsed = time.perf_counter() - started
    require(result.returncode == 0,
            f"native runner exited {result.returncode}; see {stderr_log} / {stdout_log}")
    return elapsed


def _stderr_tail(path: Path, limit: int = 800) -> str:
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""
    return text[-limit:]


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Paired P2 vs V3 host benchmark (contest_wide, width 5, seed 42, limit 192).",
        epilog="Holdout prompts are locked unless --frozen or --allow-holdout is supplied.",
    )
    parser.add_argument("--target", help="first target shard (.gguf)")
    parser.add_argument("--draft-p2", help="P2 adapted DFlash2 draft (.gguf)")
    parser.add_argument("--draft-v3", help="independent V3 candidate (.mca, MCAPFX02)")
    parser.add_argument("--runner", help="compiled contest_wide runner (default: discover known builds)")
    parser.add_argument("--runner-receipt", help="optional compile_wide build receipt to verify the runner")
    parser.add_argument("--prompts", help="holdout prompt fixture (.bin) or manifest (.json)")
    parser.add_argument("--prompt-manifest", help="optional manifest to verify prompt hashes/families")
    parser.add_argument("--out", help="summary output path (its stem is used for .jsonl artifacts)")
    parser.add_argument("--frozen", help="freeze.json authorising the holdout; hashes are verified")
    parser.add_argument("--allow-holdout", action="store_true",
                        help="explicit development override; marks the result non-blind")
    parser.add_argument("--allow-holdout-reason", default="", help="short reason recorded with the override")
    parser.add_argument("--protocol", help="protocol.json to verify against freeze.protocol_sha256")
    parser.add_argument("--p2-source", help="original (unadapted) P2 file for raw SHA-256 lineage")
    parser.add_argument("--order", choices=("alternating", "p2-v3", "v3-p2"), default="alternating",
                        help="process order; alternating rotates P2/V3 by half of the tasks")
    parser.add_argument("--v3-kind", choices=("prefix", "gru"), default="prefix",
                        help="contest_wide draft kind for V3 (prefix = MCAPFX01/02)")
    parser.add_argument("--find-runner", action="store_true",
                        help="print discovered contest runners and exit (does not read holdout)")
    parser.add_argument("--require-win", action="store_true",
                        help="exit 3 unless the pre-registered STABLE_ADVANTAGE rule passes")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)

    if args.find_runner:
        print(json.dumps({"format": "MCAV3RUNNERDISCOVERY01", "candidates": discover_runners()},
                         ensure_ascii=False, indent=2))
        return 0

    for name in ("target", "draft_p2", "draft_v3", "prompts", "out"):
        if not getattr(args, name):
            parser.error(f"--{name.replace('_', '-')} is required")

    # Holdout lock: checked before any prompt text is opened.
    if bool(args.frozen) == bool(args.allow_holdout):
        print("HOLDOUT_LOCKED: refusing to read holdout or run without exactly one of "
              "--frozen <freeze.json> or --allow-holdout (development override).", file=sys.stderr)
        return HOLDOUT_LOCKED_EXIT

    target = Path(args.target)
    draft_p2 = Path(args.draft_p2)
    draft_v3 = Path(args.draft_v3)
    prompts_path = Path(args.prompts)
    manifest_path = Path(args.prompt_manifest) if args.prompt_manifest else None
    protocol_path = Path(args.protocol) if args.protocol else None
    p2_source = Path(args.p2_source) if args.p2_source else None
    out = Path(args.out)
    if out.suffix.lower() == ".json":
        summary_path = out
        stem = out.with_suffix("")
    else:
        stem = out
        summary_path = out.with_suffix(".summary.json")
    paired_path = stem.with_suffix(".jsonl")
    p2_path = stem.with_suffix(".p2.jsonl")
    v3_path = stem.with_suffix(".v3.jsonl")

    try:
        for path in (target, draft_p2, draft_v3, prompts_path):
            require(Path(path).is_file(), f"missing input: {path}")
        if manifest_path is not None:
            require(manifest_path.is_file(), f"missing prompt manifest: {manifest_path}")
        if p2_source is not None:
            require(p2_source.is_file(), f"missing P2 source: {p2_source}")
        for path in (summary_path, paired_path, p2_path, v3_path):
            require(not Path(path).exists(), f"output already exists (refusing to overwrite): {path}")
        summary_path.parent.mkdir(parents=True, exist_ok=True)

        inputs = {
            "target": file_info(target),
            "draft_p2": file_info(draft_p2),
            "draft_v3": file_info(draft_v3),
        }
        if p2_source is not None:
            inputs["p2_source"] = file_info(p2_source)

        runner = resolve_runner(args.runner)
        runner_path = Path(runner["path"])
        receipt = None
        if args.runner_receipt:
            receipt = verify_runner_receipt(Path(args.runner_receipt), runner_path)
        if p2_source is not None:
            require(inputs["p2_source"]["sha256"] == P2_RAW_SHA256,
                    "P2 source does not match the documented raw P2 SHA-256")
        p2_lineage = {
            "adapted_sha256": inputs["draft_p2"]["sha256"],
            "adapted_matches_documented": inputs["draft_p2"]["sha256"] == P2_ADAPTED_SHA256,
            "raw_p2_sha256": inputs["p2_source"]["sha256"] if p2_source is not None else None,
            "raw_matches_documented": (
                inputs["p2_source"]["sha256"] == P2_RAW_SHA256 if p2_source is not None else None
            ),
        }

        if args.frozen:
            release = verify_frozen(
                Path(args.frozen), target=target, draft_p2=draft_p2, draft_v3=draft_v3,
                runner=runner_path, prompts_path=prompts_path, manifest_path=manifest_path,
                protocol_path=protocol_path, p2_source=p2_source,
            )
            require(release["blind_eligible"], "frozen release is not blind-eligible")
        else:
            release = {
                "mode": "development_override",
                "blind_eligible": False,
                "reason": args.allow_holdout_reason or "explicit --allow-holdout",
                "note": "Not a frozen holdout conclusion; use --frozen <freeze.json> for the published comparison.",
            }

        # Holdout file contents are hashed/read only after the release gate above.
        inputs["prompts"] = file_info(prompts_path)
        if manifest_path is not None:
            inputs["prompt_manifest"] = file_info(manifest_path)
        loaded = load_prompts(prompts_path, manifest_path)
        prompts = loaded["prompts"]
        families = loaded["families"]
        task_count = len(prompts)
        inputs["prompts"]["count"] = task_count

        plan = execution_plan(task_count, args.order)
        commands = []
        artifacts = []
        raw_groups: dict[str, list[dict]] = {"p2": [], "v3": []}
        native_seconds = 0.0
        started = time.perf_counter()
        for step_index, (model, begin, end) in enumerate(plan):
            kind = "dflash2" if model == "p2" else args.v3_kind
            draft = draft_p2 if model == "p2" else draft_v3
            group_path = stem.with_name(f"{stem.name}.{model}.{begin}-{end}.native.jsonl")
            stdout_log = stem.with_name(f"{stem.name}.{model}.{begin}-{end}.stdout.log")
            stderr_log = stem.with_name(f"{stem.name}.{model}.{begin}-{end}.stderr.log")
            for path in (group_path, stdout_log, stderr_log):
                require(not path.exists(), f"output already exists (refusing to overwrite): {path}")
            argv = runner_argv(runner_path, kind, target, draft, prompts_path, group_path, begin, end)
            commands.append({
                "step": step_index, "model": model, "kind": kind, "begin": begin, "end": end,
                "argv": argv,
            })
            print(f"[{step_index + 1}/{len(plan)}] {model} tasks {begin}..{end - 1} ...", flush=True)
            seconds = run_native(argv, stdout_log, stderr_log)
            native_seconds += seconds
            text = group_path.read_text(encoding="utf-8")
            rows = parse_model_rows(text, kind, list(range(begin, end)))
            raw_groups[model].extend(rows)
            for path in (group_path, stdout_log, stderr_log):
                artifacts.append({"role": f"{model}.{begin}-{end}.native", "path": str(path.resolve()),
                                  "bytes": path.stat().st_size, "sha256": sha256_file(path)})
            print(f"    {model} {begin}..{end - 1} done in {seconds:.2f}s", flush=True)

        p2_rows = sorted(raw_groups["p2"], key=lambda row: row["task"])
        v3_rows = sorted(raw_groups["v3"], key=lambda row: row["task"])
        require([r["task"] for r in p2_rows] == list(range(task_count)), "P2 task coverage incomplete")
        require([r["task"] for r in v3_rows] == list(range(task_count)), "V3 task coverage incomplete")
        p2_text = "".join(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n" for row in p2_rows)
        v3_text = "".join(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n" for row in v3_rows)
        write_new_text(p2_path, p2_text)
        write_new_text(v3_path, v3_text)

        analysis = analyze(p2_rows, v3_rows, families, kind_p2="dflash2", kind_v3=args.v3_kind)
        paired_lines = []
        for index, item in enumerate(analysis["paired"]["per_task"]):
            paired_lines.append(json.dumps({
                "format": ROW_FORMAT,
                "task": index,
                "family": families[index],
                "p2": {
                    "generated": item["p2_generated"], "rounds": item["p2_rounds"],
                    "accepted": item["p2_accepted"], "eog": item["p2_eog"],
                    "delivery": item["p2_delivery"],
                    "full_tokens_per_second": item["p2_full_tokens_per_second"],
                    "tokens_sha256": item["p2_tokens_sha256"],
                },
                "v3": {
                    "generated": item["v3_generated"], "rounds": item["v3_rounds"],
                    "accepted": item["v3_accepted"], "eog": item["v3_eog"],
                    "delivery": item["v3_delivery"],
                    "full_tokens_per_second": item["v3_full_tokens_per_second"],
                    "tokens_sha256": item["v3_tokens_sha256"],
                },
                "delivery_diff": item["delivery_diff"],
                "speed_diff": item["speed_diff"],
            }, ensure_ascii=False, allow_nan=False))
        write_new_text(paired_path, "\n".join(paired_lines) + "\n")
        for path in (paired_path, p2_path, v3_path):
            artifacts.append({"role": path.name, "path": str(path.resolve()),
                              "bytes": path.stat().st_size, "sha256": sha256_file(path)})

        summary = {
            "format": FORMAT,
            "created_at_utc": utc_now(),
            "scope": "Windows CPU contest_wide host harness; not Android app throughput",
            "blind_eligible": release["blind_eligible"],
            "holdout_release": release,
            "protocol": {
                "width": WIDTH, "seed": SEED, "limit": LIMIT, "threads": THREADS,
                "context": CONTEXT, "sampling": SAMPLING,
                "eog_tasks_included": True, "all_tasks_included": True,
                "host_delivery": "(generated - 1) / rounds",
                "host_full_speed": "generated / total_seconds",
                "protocol_compliant": True,
            },
            "inputs": inputs,
            "p2_lineage": p2_lineage,
            "runner": {**runner, "receipt": receipt},
            "execution": {
                "order": args.order,
                "plan": [{"model": m, "begin": b, "end": e} for m, b, e in plan],
                "commands": commands,
                "native_process_seconds": native_seconds,
                "wall_seconds": time.perf_counter() - started,
            },
            "task_families": families,
            "verdict": analysis["verdict"],
            "rationale": analysis["rationale"],
            "paired": analysis["paired"],
            "sensitivity_excluding_english_pelican": analysis["sensitivity_excluding_english_pelican"],
            "artifacts": [{"role": "summary", "path": str(summary_path.resolve())}] + artifacts,
            "quality_review_required": True,
            "notes": [
                "Native target-token traces may differ between drafter types for the same fixed seed; token identity is not required.",
                "Per-task rows include normally terminated EOG tasks; none are filtered out.",
                "Host milliseconds are not transferable to the phone; this is a draft-preference comparison only.",
            ],
        }
        write_new_json(summary_path, summary)
        print(json.dumps({
            "verdict": summary["verdict"],
            "blind_eligible": summary["blind_eligible"],
            "mean_delivery_diff": summary["paired"]["mean_delivery_diff"],
            "mean_speed_diff": summary["paired"]["mean_speed_diff"],
            "delivery_ci95": summary["paired"]["delivery_bootstrap"]["ci95"],
            "speed_ci95": summary["paired"]["speed_bootstrap"]["ci95"],
            "sensitivity_verdict": summary["sensitivity_excluding_english_pelican"]["verdict"],
            "summary": str(summary_path.resolve()),
        }, ensure_ascii=False, indent=2), flush=True)
        if args.require_win and summary["verdict"] != "STABLE_ADVANTAGE":
            return REQUIRE_WIN_EXIT
        return 0
    except PairedError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
