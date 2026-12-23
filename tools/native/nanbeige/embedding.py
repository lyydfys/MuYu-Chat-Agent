"""Derive host lookup data for the isolated run and the packed decoder."""
from pathlib import Path
import sys
import numpy as np

from decoder import Checkpoint


def prepare(root):
    cp = Checkpoint(root)
    cp.read("model.norm",(3072,)).tofile(root/"normalization.f32")
    with (root/"embed.u8").open("wb") as raw, (root/"embed.scales").open("wb") as scales:
        for start in range(0,166144,512):
            w = cp.read("model.embed_tokens",(166144,3072),start,min(166144,start+512))
            scale = np.abs(w).max(axis=1).clip(min=1e-12)/127
            scale.tofile(scales)
            (np.rint(w/scale[:,None])+128).astype(np.uint8).tofile(raw)


if __name__ == "__main__":
    prepare(Path(sys.argv[1]))
