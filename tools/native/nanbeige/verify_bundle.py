"""Read-only verification of the packed model and its shared AOT ranges."""
import hashlib
from pathlib import Path
import sys

from flatbuffers import flexbuffers
import schema_py_generated as t


def check(condition, message):
    if not condition:
        raise ValueError(message)


def verify_bundle(path):
    size = path.stat().st_size
    base = 3407872
    with path.open("rb") as f:
        check(f.read(8)==b"LITERTLM", "magic")
        f.seek(96)
        check(int.from_bytes(f.read(8),"little")==size, "section size")
        f.seek(base)
        graph = t.ModelT.InitFromPackedBuf(f.read(2**21))
        check([s.signatureKey for s in graph.signatureDefs]==[b"prefill_1",b"decode"],"signatures")
        blocks = {}
        layers = []
        for sig in graph.signatureDefs:
            g = graph.subgraphs[sig.subgraphIndex]
            src = {x.name:x.tensorIndex for x in sig.inputs}
            dst = {x.name:x.tensorIndex for x in sig.outputs}
            keys = {f"kv_cache_{c}_{i}".encode() for c in "kv" for i in range(44)}
            check(set(src)==keys|{b"tokens",b"input_pos"} and len(set(src.values()))==90, "inputs")
            check(set(dst)==keys|({b"logits"} if sig.signatureKey==b"decode" else set()),"outputs")
            check(len(set(dst.values()))==len(dst), "cache aliasing")
            offsets=[]
            for op in g.operators:
                if graph.operatorCodes[op.opcodeIndex].customCode!=b"DISPATCH_OP":
                    continue
                meta=flexbuffers.Loads(bytearray(op.customOptions))
                offset=meta["bytecode_offset"]
                count=meta["bytecode_size"]
                check(offset%16384==0 and count>0 and base+offset+count<=size,"range")
                check(blocks.setdefault(offset,count)==count,"inconsistent bytecode length")
                offsets.append(offset)
            check(len(offsets)==(55 if sig.signatureKey==b"decode" else 44),"dispatch count")
            check(offsets[:22]==offsets[22:44] and len(set(offsets[:22]))==22,"loop weights")
            layers.append(offsets[:44])
        check(len(blocks)==33 and layers[0]==layers[1],"weight sharing")
        end=2**21+166144*3072
        for start in sorted(blocks):
            check(start>=end,"overlapping payload")
            end=start+blocks[start]
        f.seek(0)
        print("PASS 22 physical layers, 44 logical layers, 11 head shards",
              hashlib.file_digest(f,"sha256").hexdigest())


if __name__ == "__main__":
    verify_bundle(Path(sys.argv[1]))
