"""Fixed-stride scale patch records and private CPU evaluation views (little endian)."""
import hashlib
import mmap
import struct

import numpy as np
import overlay


RECORD = struct.Struct("<BBBB32s16384s")
STRIDE = 344064


def coefficients(raw):
    if len(raw) != STRIDE:
        raise ValueError("Invalid Q2_K matrix")
    return np.frombuffer(raw, np.uint8).reshape(-1, 84)[:, 80:].tobytes()


def record(layer, expert, part, raw, fitted):
    overlay.key_ok(layer, expert)
    if part not in range(3) or len(raw) != STRIDE or len(fitted) != STRIDE:
        raise ValueError("Invalid scale patch")
    if not np.array_equal(np.frombuffer(raw, np.uint8).reshape(-1, 84)[:, :80],
                          np.frombuffer(fitted, np.uint8).reshape(-1, 84)[:, :80]):
        raise ValueError("Changing subcodes is not supported")
    return RECORD.pack(layer, expert, part, 0, overlay.digest(raw), coefficients(fitted))


def parse(payload, expected):
    if not payload or len(payload) % RECORD.size or hashlib.sha256(payload).hexdigest() != expected:
        raise ValueError("Invalid scale manifest")
    groups = {}
    for layer, expert, part, reserved, digest, scales in RECORD.iter_unpack(payload):
        overlay.key_ok(layer, expert)
        group = groups.setdefault((layer, part), {})
        if reserved or part >= 3 or expert in group or not np.isfinite(np.frombuffer(scales, "<f2")).all():
            raise ValueError("Invalid coefficient entry")
        group[expert] = digest, scales
    return groups


def replace(raw, digest, scales):
    if len(raw) != STRIDE or overlay.digest(raw) != digest or len(scales) != 16384:
        raise ValueError("Incompatible source matrix")
    out = np.frombuffer(raw, np.uint8).reshape(-1, 84).copy()
    out[:, 80:] = np.frombuffer(scales, np.uint8).reshape(-1, 4)
    return out.tobytes()


def copy_view(file, start, group):
    """Caller closes the private mapping after graph synchronization. No file writes."""
    offset = start % mmap.ALLOCATIONGRANULARITY
    view = mmap.mmap(file.fileno(), offset + 256*STRIDE, access=mmap.ACCESS_COPY, offset=start-offset)
    try:
        for expert, (digest, scales) in group.items():
            overlay.key_ok(0, expert)
            pos = offset + expert*STRIDE
            view[pos:pos+STRIDE] = replace(view[pos:pos+STRIDE], digest, scales)
        return view, offset
    except BaseException:
        view.close()
        raise
