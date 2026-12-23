import json
import struct

import numpy as np


class Checkpoint:
    def __init__(self, root):
        self.tensors = {}
        for path in sorted(root.glob("model-0000?-of-00002.safetensors")):
            if path.stat().st_size < 8:
                continue
            with path.open("rb") as f:
                size, = struct.unpack("<Q", f.read(8))
                if not 1 <= size <= 4_000_000:
                    raise ValueError("invalid weight index")
                meta = json.loads(f.read(size))
            for name, item in meta.items():
                if name != "__metadata__":
                    self.tensors[name] = (path, size + 8, item)

    def read(self, name, shape, start=0, stop=None):
        path, base, info = self.tensors[name + ".weight"]
        a, b = info["data_offsets"]
        if info["dtype"] != "BF16" or tuple(info["shape"]) != shape or b-a != 2*np.prod(shape):
            raise ValueError(name)
        stop = shape[0] if stop is None else stop
        if not 0 <= start < stop <= shape[0]:
            raise ValueError("invalid row interval")
        stride = (b-a)//shape[0]
        data = np.memmap(path, dtype="<u2", mode="r", offset=base+a+start*stride,
                         shape=(stop-start, *shape[1:]))
        words = data.astype("<u4")
        words <<= 16
        return words.view("<f4")
