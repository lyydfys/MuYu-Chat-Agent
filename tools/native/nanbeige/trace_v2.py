"""Verify and summarize isolated probe traces. No device interaction."""
import argparse
import re
from pathlib import Path
from statistics import median


def summary(path):
    text = path.read_text(encoding="utf8", errors="replace")
    done = re.findall(r"NB2 batch=(\d+) mode=(\d+) loadMs=([\d.]+) ttftMs=([\d.]+) tokens=(\d+) decode=([\d.]+) total=([\d.]+)", text)
    if len(done) != 1:
        raise ValueError(f"{path}: missing or repeated completion")
    batch, mode, load, ttft, count, decode, total = done[0]
    steps = re.findall(r"NB2 pos=(\d+) id=(\d+) body=([\d.]+) head=([\d.]+)", text)
    if not steps or len(steps) != int(count):
        raise ValueError("incomplete token trace")
    first = int(steps[0][0])
    if [int(s[0]) for s in steps] != list(range(first, first + len(steps))):
        raise ValueError("position gap")
    graphs = re.findall(r"NB2 accelerated (\w+).aot", text)
    head = "q4head" if "q4head0" in graphs else "head"
    expected = {f"{head}{i}" for i in range(11)}
    single = "layer0" in graphs
    if single:
        expected.update(f"layer{i}" for i in range(22))
    for b in ({"1", batch} - ({"1"} if single else set())):
        expected.update(f"b{b}_{i}" for i in range(0, 22, 2))
    if len(graphs) != len(expected) or set(graphs) != expected:
        raise ValueError("incorrect partition set")
    runs = (first if batch == "1" else 0) * 22 + 33 * len(steps)
    if single:
        runs += (len(steps) - 1 + (first + 1 if batch == "1" else 0)) * 22
    if text.count("QnnGraph_execute done. status 0x0") < runs:
        raise ValueError("insufficient QNN execution evidence")
    parts = [median(float(row[i]) for row in steps[1:]) if len(steps)>1 else None for i in (2, 3)]
    return dict(single=single, batch=int(batch), mode=int(mode), head=head, input_tokens=first+1, load_ms=float(load),
                ttft_ms=float(ttft), decode=float(decode), total=float(total),
                body_ms=parts[0], head_ms=parts[1], tokens=[int(row[1]) for row in steps])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("logs", type=Path, nargs="+")
    parser.add_argument("--tokenizer", type=Path)
    args = parser.parse_args()
    if args.tokenizer:
        from tokenizers import Tokenizer
        tokenizer = Tokenizer.from_file(str(args.tokenizer))
    for log in args.logs:
        result = summary(log)
        if args.tokenizer:
            result["reply"] = tokenizer.decode(result.pop("tokens"))
        print(log.name, result)
