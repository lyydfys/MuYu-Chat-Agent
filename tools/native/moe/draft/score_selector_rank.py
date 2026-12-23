"""Validate rank-128 traces independently, including all actual draws."""
from pathlib import Path
import numpy as np

from calibrate import require, digest
import rejection_trace as tr
from selector_rank import logits


def read_v6(path):
    with path.open("rb") as f:
        require(f.read(8) == b"MCADF2V6", "expected V6 rank-128 trace")
    size = path.stat().st_size - 8
    require(0 < size <= (128 << 20) and size % tr.RECORD.itemsize == 0, "bad trace length")
    rows = np.memmap(path, mode="r", dtype=tr.RECORD, offset=8)
    require(not np.any(rows["gate"][:, 128:]), "nonzero reserved gate lanes")
    require((rows["width"] == 5).all(), "wrong width")
    tr.validate(rows)
    return rows


def check_weights(rows, path, expected):
    import gguf
    require(digest(path) == expected, "candidate hash mismatch")
    model = gguf.GGUFReader(path)
    t = {v.name: v for v in model.tensors}
    require(model.get_field("dflash.selector_rank").contents() == 128, "wrong rank")
    p, s = [t["selector_" + name + ".weight"] for name in ("predecessor", "successor")]
    require(p.tensor_type.name == s.tensor_type.name == "Q4_0" and
            p.data.shape == s.data.shape == (248320, 72), "wrong quantization")
    require(np.isin(rows["tokens"], t["d2t"].data).all(), "off-list proposal")
    error = 0.
    for i in range(0, len(rows), 128):
        r = rows[i:i + 128]
        a = gguf.dequantize(p.data[r["pred"]], p.tensor_type)
        b = gguf.dequantize(s.data[r["tokens"]], s.tensor_type)
        score = logits(r, a, b, r["gate"][:, :128])
        require(np.isfinite(score).all(), "nonfinite logits")
        error = max(error, float(np.max(abs(score - r["score"]))))
    require(error < 1.e-4, "wrong proposal scores")
    return dict(rows=len(rows), candidates=16*len(rows), max_score_error=error)


def paired(a, b, seed=42):
    groups = np.unique(a["task"])
    require(np.array_equal(groups, np.unique(b["task"])) and len(groups) >= 2, "unpaired tasks")
    def measure(r):
        m = [tr.metrics(r[r["task"] == i]) for i in groups]
        require(all(row["width"] == 5 for row in m), "wrong width")
        return m, np.array([row["delivered_per_block"] for row in m])
    ma, x = measure(a)
    mb, y = measure(b)
    idx = np.random.default_rng(seed).integers(0, len(x), size=(50000, len(x)))
    dist = y[idx].mean(1) / x[idx].mean(1) - 1
    return dict(baseline=tr.metrics(a), candidate=tr.metrics(b),
                per_task_baseline=ma, per_task_candidate=mb,
                macro_gain=float(y.mean()/x.mean()-1), wins=int((y > x).sum()),
                paired_ci95=np.percentile(dist, [2.5, 97.5]).tolist(),
                real_device=False)
