"""Mobile-facing independent V3 draft assembly for the baseline programs.

The five-layer baseline deliberately keeps the existing ``PrefixGRU`` and
``TransitionGRU`` parameter layouts and MCAPFX01/MCAPFX02 export layouts
unchanged.  This module only adds:

* ``MobileTransitionGRU`` / ``MobilePrefixGRU`` subclasses with identical
  parameters, state_dict keys and forward behaviour (so a checkpoint produced
  here is loadable by ``export_prefix.py`` and by the existing host/native
  reference readers without a new format);
* strict validation of the training configuration document;
* deterministic initial-parameter, vocabulary and deployment configuration
  manifests used by ``fit_v3_mobile.py`` and ``export_v3_mobile.py``.

No existing module is modified.  A future architecture that adds parameters
or changes the export layout must bump the exported format (for example
MCAPFX03) and refuse to be read by the MCAPFX02 loader.
"""

from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

import numpy as np
import torch

TRAINING = Path(__file__).resolve().parent
V3 = TRAINING.parent
for _entry in (str(V3), str(TRAINING)):
    if _entry not in sys.path:
        sys.path.insert(0, _entry)

from export_prefix import ORDER, TRANSITION, VOCAB as GLOBAL_VOCAB
from induction import TransitionGRU
from prefix_model import BLOCK, LOOKBACK, MATCH, TEMPERATURE, PrefixGRU
from prefix_objective import folded_weights

FEATURE_DIM = 10240
TAPS = (20, 24, 28, 32, 36)
TRAIN_CONFIG_FORMAT = "MCAV3MOBILE_CONFIG01"
INIT_FORMAT = "MCAV3MOBILE_INIT01"
VOCAB_FORMAT = "MCAV3MOBILE_VOCAB01"
DEPLOY_CONFIG_FORMAT = "MCAV3MOBILE_DEPLOY_CONFIG01"
LAST_FORMAT = "MCAV3MOBILE_LAST01"
TRAIN_CARD_FORMAT = "MCAV3MOBILE_TRAINCARD01"
DEV_FORMAT = "MCAV3MOBILE_DEV01"
TRAINING_FORMAT = "MCAV3MOBILE_TRAINING01"
SELECTION_FORMAT = "MCAV3MOBILE_SELECTION01"

TRANSITION_ARCH = "MCA-TransitionGRU-V3"
PREFIX_ARCH = "MCA-PrefixGRU-V3"
SUPPORTED_ARCHITECTURES = (TRANSITION_ARCH, PREFIX_ARCH)
EXPORT_FORMATS = {TRANSITION_ARCH: "MCAPFX02", PREFIX_ARCH: "MCAPFX01"}

INITIALIZATION_TEXT = "random from seed; no parent model"
PRIMARY_METRIC = "mean_task_delivery"

HISTORICAL_RECEIPTS = {
    "status": "MISSING",
    "missing_paths": [
        ".verify/qwen4-mobile/exp13",
        ".verify/qwen4-mobile/exp12",
    ],
    "note": (
        "The legacy receipt tree (.verify/qwen4-mobile/exp13 and exp12) is "
        "absent from disk.  Historical capture receipts, prompt manifests, "
        "teacher build receipts and target-asset hash cards are therefore "
        "unavailable and are not reconstructed or forged.  The new "
        "splits.json / init.json / training card record only files, byte "
        "sizes, SHA-256 digests, parsed rows and local logs that were "
        "actually read in this run."
    ),
}


class MobilePrefixGRU(PrefixGRU):
    """Mobile baseline: exact PrefixGRU parameter set (MCAPFX01 layout)."""


class MobileTransitionGRU(TransitionGRU):
    """Mobile baseline: exact TransitionGRU parameter set (MCAPFX02 layout).

    No late adapter, no extra parameters and no changed forward path; the
    state dict is byte-for-byte layout compatible with ``TransitionGRU`` and
    with the existing ``check-prefix-r4.exe`` reference reader.
    """


def _finite(value) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and np.isfinite(float(value))
    )


def _integer(value, low, high, name):
    if not isinstance(value, int) or isinstance(value, bool) or not low <= value <= high:
        raise ValueError(f"invalid {name}: {value!r}")
    return value


def _number(value, low, high, name, low_open=False):
    if not _finite(value):
        raise ValueError(f"invalid {name}: {value!r}")
    value = float(value)
    if (value <= low if low_open else value < low) or value > high:
        raise ValueError(f"invalid {name}: {value!r}")
    return value


def validate_training_config(raw: dict) -> dict:
    """Validate and normalize a mobile training config; reject unknown shapes."""
    if not isinstance(raw, dict):
        raise ValueError("training config must be an object")
    if raw.get("format") != TRAIN_CONFIG_FORMAT:
        raise ValueError("unsupported mobile config format")
    architecture = raw.get("architecture")
    if architecture not in SUPPORTED_ARCHITECTURES:
        raise ValueError(f"unsupported mobile architecture: {architecture!r}")
    if raw.get("initialization") != {
        "mode": "random",
        "parent_checkpoint": None,
    }:
        raise ValueError("only random initialization without a parent is supported")

    model = raw.get("model")
    if not isinstance(model, dict) or set(model) != {
        "vocab",
        "width",
        "embedding",
        "key_dim",
        "dropout",
    }:
        raise ValueError("invalid model section")
    _integer(model["vocab"], 32, GLOBAL_VOCAB, "model.vocab")
    _integer(model["width"], 32, 768, "model.width")
    _integer(model["embedding"], 8, 512, "model.embedding")
    _integer(model["key_dim"], 8, 256, "model.key_dim")
    _number(model["dropout"], 0.0, 1.0, "model.dropout")
    if float(model["dropout"]) >= 1.0:
        raise ValueError("model.dropout must be < 1")

    features = raw.get("features")
    if not isinstance(features, dict):
        raise ValueError("missing features section")
    if (
        features.get("taps") != list(TAPS)
        or features.get("hidden") != 2048
        or features.get("layers") != 5
        or features.get("input_dim") != FEATURE_DIM
    ):
        raise ValueError("only the verified five-tap P02 feature layout is supported")

    copy = raw.get("copy")
    if not isinstance(copy, dict) or (
        copy.get("block"),
        copy.get("lookback"),
        copy.get("match"),
        copy.get("temperature"),
    ) != (BLOCK, LOOKBACK, MATCH, TEMPERATURE):
        raise ValueError("copy semantics do not match the MCAPFX baseline")

    train = raw.get("train")
    if not isinstance(train, dict):
        raise ValueError("missing train section")
    train = dict(train)
    _integer(train.get("epochs"), 1, 256, "train.epochs")
    _number(train.get("lr"), 0.0, 1.0, "train.lr", low_open=True)
    _number(train.get("weight_decay"), 0.0, 10.0, "train.weight_decay")
    _number(train.get("gradient_clip"), 0.0, 100.0, "train.gradient_clip", low_open=True)
    if not isinstance(train.get("fused"), bool):
        raise ValueError("train.fused must be boolean")
    if train.get("schedule") != "cosine":
        raise ValueError("only cosine learning-rate decay is supported")
    _number(train.get("eta_min_ratio"), 0.0, 1.0, "train.eta_min_ratio")
    _number(train.get("renewal"), 0.0, 100.0, "train.renewal")
    _integer(train.get("renewal_warmup_epochs"), 0, 256, "train.renewal_warmup_epochs")
    _integer(train.get("renewal_ramp_epochs"), 1, 256, "train.renewal_ramp_epochs")
    _number(train.get("anchor_weight"), 0.0, 2.0, "train.anchor_weight")
    if not isinstance(train.get("center"), bool):
        raise ValueError("train.center must be boolean")
    if train.get("tf32") is not False:
        raise ValueError("FP32 training with TF32 disabled is required")
    _integer(train.get("num_threads"), 1, 64, "train.num_threads")
    if train["renewal_warmup_epochs"] > train["epochs"]:
        raise ValueError("renewal warmup exceeds configured epochs")
    allowed_train = {
        "epochs",
        "lr",
        "weight_decay",
        "gradient_clip",
        "fused",
        "schedule",
        "eta_min_ratio",
        "renewal",
        "renewal_warmup_epochs",
        "renewal_ramp_epochs",
        "anchor_weight",
        "center",
        "tf32",
        "num_threads",
        "batch",
        "precision",
    }
    extra = set(train) - allowed_train
    if extra:
        raise ValueError(f"unexpected train keys: {sorted(extra)}")

    early = raw.get("early_stopping")
    if not isinstance(early, dict):
        raise ValueError("missing early_stopping section")
    if not isinstance(early.get("enabled"), bool):
        raise ValueError("early_stopping.enabled must be boolean")
    if early.get("metric") != PRIMARY_METRIC:
        raise ValueError("early stopping metric must be mean_task_delivery")
    _integer(early.get("patience"), 1, 1000, "early_stopping.patience")
    _number(early.get("min_delta"), 0.0, 100.0, "early_stopping.min_delta")
    _integer(early.get("min_epoch"), 1, train["epochs"], "early_stopping.min_epoch")

    selection = raw.get("selection")
    if not isinstance(selection, dict) or selection.get("metric") != PRIMARY_METRIC:
        raise ValueError("selection metric must be mean_task_delivery")

    seeds = raw.get("seeds")
    if (
        not isinstance(seeds, list)
        or not seeds
        or any(not isinstance(s, int) or isinstance(s, bool) or s < 0 for s in seeds)
        or len(set(seeds)) != len(seeds)
    ):
        raise ValueError("invalid seeds list")

    data = raw.get("data")
    if (
        not isinstance(data, dict)
        or not isinstance(data.get("train"), list)
        or not isinstance(data.get("dev"), list)
        or not data["train"]
        or not data["dev"]
        or any(not isinstance(name, str) or not name for name in data["train"] + data["dev"])
        or len(set(data["train"])) != len(data["train"])
        or len(set(data["dev"])) != len(data["dev"])
    ):
        raise ValueError("invalid data split selection")
    if data.get("exclude_blind") is not True or data.get("exclude_holdout") is not True:
        raise ValueError("blind and holdout data must be excluded")
    if data.get("manifest") != "splits.json":
        raise ValueError("data.manifest must name splits.json")

    loss_doc = raw.get("loss")
    if not isinstance(loss_doc, dict):
        raise ValueError("missing loss section")
    if loss_doc.get("anchor_weight") != train["anchor_weight"]:
        raise ValueError("loss.anchor_weight disagrees with train.anchor_weight")
    if loss_doc.get("renewal") != train["renewal"]:
        raise ValueError("loss.renewal disagrees with train.renewal")
    expected_weights = [2.4, 1.25, 0.75, 0.5, 0.35]
    if train["anchor_weight"] and loss_doc.get("position_weights") != expected_weights:
        raise ValueError("anchor position weights changed")

    vocab = raw.get("vocab")
    if (
        not isinstance(vocab, dict)
        or vocab.get("size") != model["vocab"]
        or vocab.get("source") != "train"
    ):
        raise ValueError("vocab selection must use the train split only")

    return json.loads(json.dumps(raw, allow_nan=False))


def model_config(cfg: dict, actual_vocab: int) -> dict:
    """Return the constructor config stored in best.pt / export cards."""
    model = cfg["model"]
    _integer(actual_vocab, 32, GLOBAL_VOCAB, "actual_vocab")
    if actual_vocab > model["vocab"]:
        raise ValueError("actual shortlist exceeds configured vocabulary cap")
    return {
        "vocab": int(actual_vocab),
        "width": int(model["width"]),
        "embedding": int(model["embedding"]),
        "key_dim": int(model["key_dim"]),
        "dropout": float(model["dropout"]),
    }


def build_model(config: dict, architecture: str = TRANSITION_ARCH) -> torch.nn.Module:
    """Build a baseline model from its stored constructor config."""
    if architecture == TRANSITION_ARCH:
        return MobileTransitionGRU(**config)
    if architecture == PREFIX_ARCH:
        return MobilePrefixGRU(**config)
    raise ValueError(f"unsupported mobile architecture: {architecture!r}")


def tensor_layout(architecture: str) -> tuple[str, ...]:
    """Full state_dict key order (includes PrefixGRU's unexported ``align``)."""
    if architecture == TRANSITION_ARCH:
        return ORDER + TRANSITION
    if architecture == PREFIX_ARCH:
        return ORDER + ("align.weight", "align.bias")
    raise ValueError(f"unsupported mobile architecture: {architecture!r}")


def exported_tensors(architecture: str) -> tuple[str, ...]:
    """Tensor order written by export_prefix.encode for the format version."""
    if architecture == TRANSITION_ARCH:
        return ORDER + TRANSITION
    if architecture == PREFIX_ARCH:
        return ORDER
    raise ValueError(f"unsupported mobile architecture: {architecture!r}")


def _raw_state(state: dict) -> dict:
    return {
        name: value.detach().to(device="cpu", dtype=torch.float32, copy=True)
        for name, value in state.items()
    }


def parameter_summary(state: dict, prefix: str = "MCAV3MOBILE_PARAMS01") -> dict:
    """SHA-256 table and combined digest over float32 parameter values."""
    if not isinstance(state, dict) or not state:
        raise ValueError("empty parameter state")
    digest = hashlib.sha256()
    digest.update((prefix + "\n").encode("utf-8"))
    table = []
    for name in sorted(state):
        value = state[name]
        if not isinstance(value, torch.Tensor):
            raise ValueError(f"non-tensor parameter {name}")
        raw = value.detach().to(device="cpu", dtype=torch.float32).contiguous().numpy()
        encoded = raw.tobytes()
        digest.update(name.encode("utf-8") + b"\n")
        digest.update(str(tuple(raw.shape)).encode("utf-8") + b"\n")
        digest.update(encoded)
        table.append(
            {
                "name": name,
                "shape": list(raw.shape),
                "dtype": "float32",
                "numel": int(raw.size),
                "sha256": hashlib.sha256(encoded).hexdigest(),
            }
        )
    return {
        "digest_sha256": digest.hexdigest(),
        "prefix": prefix,
        "parameter_count": int(sum(item["numel"] for item in table)),
        "tensor_count": len(table),
        "tensors": table,
    }


def parameter_digest(state: dict) -> str:
    return parameter_summary(state)["digest_sha256"]


def initial_state_summary(model: torch.nn.Module) -> dict:
    return parameter_summary(_raw_state(model.state_dict()))


def vocab_digest(ids: np.ndarray) -> str:
    array = np.asarray(ids, dtype="<i4")
    return hashlib.sha256(array.tobytes()).hexdigest()


def folded_payload(
    model: torch.nn.Module,
    ids: np.ndarray,
    config: dict,
    epoch: int,
    seed: int,
    architecture: str,
) -> dict:
    """Build the deployable checkpoint payload (folded FP16 tensors)."""
    if architecture not in SUPPORTED_ARCHITECTURES:
        raise ValueError(f"unsupported mobile architecture: {architecture!r}")
    if set(config) != {"vocab", "width", "embedding", "key_dim", "dropout"}:
        raise ValueError("deployment model config keys changed")
    if int(config["vocab"]) != len(ids):
        raise ValueError("vocab size disagrees with model config")
    folded = folded_weights(model)
    if set(folded) != set(tensor_layout(architecture)):
        raise ValueError("folded state keys disagree with the export layout")
    return {
        "model": folded,
        "vocab_ids": torch.from_numpy(np.asarray(ids, dtype="<i4").copy()),
        "config": dict(config),
        "epoch": int(epoch),
        "architecture": architecture,
        "seed": int(seed),
    }


def deployment_config(
    architecture: str,
    model_cfg: dict,
    ids_sha256: str,
    vocab_cap: int,
    tensor_shapes: dict | None = None,
) -> dict:
    """Operator-facing structure, shape, precision and normalization contract."""
    if architecture not in SUPPORTED_ARCHITECTURES:
        raise ValueError(f"unsupported mobile architecture: {architecture!r}")
    layout = list(exported_tensors(architecture))
    return {
        "format": DEPLOY_CONFIG_FORMAT,
        "architecture": architecture,
        "export_format": EXPORT_FORMATS[architecture],
        "model_class": (
            "MobileTransitionGRU (identical state_dict/layout to induction.TransitionGRU)"
            if architecture == TRANSITION_ARCH
            else "MobilePrefixGRU (identical state_dict/layout to prefix_model.PrefixGRU)"
        ),
        "vocab": {
            "shortlist_size": int(model_cfg["vocab"]),
            "configured_cap": int(vocab_cap),
            "global_vocab": int(GLOBAL_VOCAB),
            "reserved_oov_local_index": int(model_cfg["vocab"]),
            "ids_sha256": str(ids_sha256),
            "ids_location": "vocab.json",
            "ids_order": "ascending global token IDs",
        },
        "shapes": {
            "width": int(model_cfg["width"]),
            "embedding": int(model_cfg["embedding"]),
            "key_dim": int(model_cfg["key_dim"]),
            "dropout_training_only": float(model_cfg["dropout"]),
        },
        "context": {
            "proposal_block": int(BLOCK),
            "lookback": int(LOOKBACK),
            "match": int(MATCH),
            "temperature": float(TEMPERATURE),
            "feature_taps": list(TAPS),
            "features_per_tap": 2048,
            "feature_input_dim": int(FEATURE_DIM),
            "layer_count": 5,
        },
        "normalization": {
            "tap_norm": "per-tap F.normalize(taps, dim=-1) * sqrt(2048), then flatten 5x2048",
            "channel_center_gain": (
                "computed from training examples only; FOLDED into encode.weight "
                "and encode.bias when the checkpoint is saved.  The deployed "
                "reader must not re-apply center/gain."
            ),
            "folded_weights": True,
            "layer_norm": [
                "norm: LayerNorm(width)",
                "post: LayerNorm(width)",
            ],
            "generation_softmax": "logits / (0.6 * scale); default scale 1.0",
            "copy_merge": (
                "q[global] = generation[local] * choice[null] + sum over copy "
                "slots whose token maps to global; shortlist slots are addressed "
                "by local index, unseen prefix tokens by reserved index = shortlist_size"
            ),
        },
        "precision": {
            "training": "FP32 with TF32 disabled",
            "checkpoint": "folded FP16 tensors (best.pt / candidate.pt)",
            "export": "FP32 little-endian tensors (candidate.mca)",
            "export_validation_powers": [1.0, 1.0, 1.0, 1.0, 1.0],
        },
        "copy": {
            "shortlist": "generation * null/choice mass plus every copy-slot mass for shortlist IDs",
            "oov": (
                "any prefix token outside the shortlist is embedded by the "
                "reserved row (local index = shortlist_size); copied mass is "
                "emitted under its original global token ID and repeated OOV "
                "tokens aggregate by global ID"
            ),
        },
        "weights_layout": layout,
        "tensor_shapes": tensor_shapes or {},
        "target_model_fingerprint": None,
        "tokenizer_fingerprint": None,
        "fingerprint_note": (
            "Historical target-asset hash cards and prompt manifests are "
            "missing from .verify; no target/tokenizer fingerprint is claimed."
        ),
    }


def load_best(path: Path, architecture: str | None = None) -> tuple[torch.nn.Module, dict, np.ndarray]:
    """Strict read-only loader for a saved best.pt (folded FP16 weights)."""
    state = torch.load(Path(path), map_location="cpu", weights_only=True)
    required = {"model", "vocab_ids", "config", "epoch", "architecture", "seed"}
    if not isinstance(state, dict) or not required <= set(state):
        raise ValueError("malformed mobile checkpoint")
    architecture = architecture or state["architecture"]
    model = build_model(state["config"], architecture).eval()
    model.feature_source = state.get("feature_source", "stream_mean")
    if model.feature_source not in ("stream_mean", "attn_mix"):
        raise ValueError("invalid checkpoint feature source")
    if set(state["model"]) != set(tensor_layout(architecture)):
        raise ValueError("checkpoint tensor layout mismatch")
    model.load_state_dict(state["model"])
    ids = state["vocab_ids"].numpy()
    if ids.dtype != np.int32 or ids.ndim != 1:
        raise ValueError("invalid checkpoint vocabulary")
    return model, state, ids
