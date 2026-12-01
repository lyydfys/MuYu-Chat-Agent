#!/usr/bin/env python3
"""
检查资源的中英成对完整性。

## 为什么需要这个工具

2026-11-13 的教训：我在 20+ 轮里做了大量 i18n 迁移，但**全部验证都只在中文环境**。
如果某条新增的 key 没有对应的英文条目，英文用户会看到中文回退——而这不会让任何
单元测试失败。

这个脚本做两件事：

1. **键完整性**：`values/strings*.xml` 里的每个 key，在 `values-en/` 的同名文件里都必须存在；
2. **翻译真实性**：`values-en/` 的字符串值里不得含中日韩字符（那说明是复制粘贴漏翻）。

## 用法

    python tools/verification/check_i18n_parity.py

退出码 0 = 通过；1 = 有缺失或疑似漏翻。
"""
import re
import sys
from pathlib import Path

KEY = re.compile(r'<string[^>]*name="([^"]+)"')
ENTRY = re.compile(r'<string[^>]*name="([^"]+)"[^>]*>(.*?)</string>', re.S)
CJK = re.compile(r"[\u4e00-\u9fff]")


def main() -> int:
    root = Path(__file__).resolve().parents[2]
    missing: list[tuple[str, list[str], int]] = []
    untranslated: list[tuple[str, str, str]] = []
    key_total = 0
    entry_total = 0

    # 只扫**本项目自己的模块**。第三方代码（third_party/、build/ 的 SDK 示例、
    # .agents/worktrees 的隔离工作树）有自己的本地化策略，不属于本项目的 i18n 契约。
    OWN_MODULES = ("app", "feature", "core")
    roots = [root / m for m in OWN_MODULES if (root / m).is_dir()]

    for values_dir in sorted(d for r in roots for d in r.rglob("res/values")):
        # 跳过嵌套的构建产物与第三方副本
        rel = values_dir.relative_to(root)
        if any(part in {"build", "third_party", ".agents"} for part in rel.parts):
            continue
        en_dir = values_dir.parent / "values-en"
        for f in sorted(values_dir.glob("strings*.xml")):
            zh_keys = set(KEY.findall(f.read_text(encoding="utf-8")))
            key_total += len(zh_keys)
            en = en_dir / f.name
            if not en.exists():
                missing.append((str(f.relative_to(root)), ["<whole file>"], len(zh_keys)))
                continue
            en_keys = set(KEY.findall(en.read_text(encoding="utf-8")))
            if zh_keys - en_keys:
                missing.append((str(f.relative_to(root)), sorted(zh_keys - en_keys), len(zh_keys - en_keys)))
            for name, text in ENTRY.findall(en.read_text(encoding="utf-8")):
                entry_total += 1
                if CJK.search(text):
                    untranslated.append((str(f.relative_to(root)), name, text.strip()[:80]))

    print(f"中文 key 总数: {key_total}")
    print(f"英文字符串条目: {entry_total}")
    print(f"缺失英文条目的文件: {len(missing)}")
    print(f"英文值疑似未翻译: {len(untranslated)}")

    for path, keys, n in missing[:20]:
        print(f"  MISSING {path} ({n}): {keys[:6]}")
    for path, name, text in untranslated[:20]:
        print(f"  UNTRANSLATED {path} :: {name} = {text}")

    if missing or untranslated:
        print("FAILED")
        return 1
    print("OK: 中英资源成对且译文无中文残留")
    return 0


if __name__ == "__main__":
    sys.exit(main())
