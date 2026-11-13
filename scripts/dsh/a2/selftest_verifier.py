"""Prove the contract verifier can fail: break one rule, expect a non-zero exit, then restore byte-identically.

WHY

A checker that has only ever printed PASS proves nothing; the failure path is exactly the code that matters. This injects the
two shapes the device actually rejected, one at a time, and confirms the verifier reports them. The file is restored from a
copy and its hash is compared, so the repository is left exactly as it was.

Nothing here is committed: it exercises the verifier, not the package.
"""
import hashlib
import io
import os
import shutil
import subprocess
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", ".."))
TARGET = os.path.join(REPO, "third_party", "mca-dsh", "packages", "mca-dsh-tool-android", "lib", "contract-tools.js")
BACKUP = TARGET + ".verify-backup"
VERIFIER = os.path.join(REPO, "scripts", "dsh", "a2", "verify_contracts.py")


def digest(path):
    return hashlib.sha256(open(path, "rb").read()).hexdigest()


original_digest = digest(TARGET)
shutil.copyfile(TARGET, BACKUP)
print("  original sha256: %s" % original_digest[:16])

results = []
try:
    text = io.open(TARGET, encoding="utf-8").read()

    # Injection 1: wrap parameters in the JSON-Schema shape the registrar refuses.
    wrapped = text.replace(
        '    parameters: {"days":{"type":"number","description":"查询最近几天（默认 1，上限 30）"}},',
        '    parameters: {"type":"object","properties":{"days":{"type":"number","description":"x"}}},',
        1,
    )
    if wrapped == text:
        print("  WARN could not locate android_usage parameters for injection 1")
    else:
        io.open(TARGET, "w", encoding="utf-8").write(wrapped)
        code = subprocess.run([sys.executable, VERIFIER], capture_output=True, text=True).returncode
        results.append(("wrapped parameters rejected", code != 0))
        io.open(TARGET, "w", encoding="utf-8").write(text)

    # Injection 2: put a `required` keyword back into an output schema. The schema is stored as JSON text inside a string
    # literal, so its quotes are escaped in the file - the pattern has to match that escaped form.
    injected = text.replace('\\"ok\\":{\\"type\\":\\"boolean\\"}',
                            '\\"ok\\":{\\"type\\":\\"boolean\\",\\"required\\":true}', 1)
    if injected == text:
        print("  WARN could not locate an output schema for injection 2")
    else:
        io.open(TARGET, "w", encoding="utf-8").write(injected)
        code = subprocess.run([sys.executable, VERIFIER], capture_output=True, text=True).returncode
        results.append(("required keyword rejected", code != 0))
        io.open(TARGET, "w", encoding="utf-8").write(text)
finally:
    shutil.copyfile(BACKUP, TARGET)
    os.remove(BACKUP)

restored_digest = digest(TARGET)
print("  restored sha256: %s  %s" % (restored_digest[:16], "IDENTICAL" if restored_digest == original_digest else "DIFFERS"))
print()
for label, failed_as_expected in results:
    print("  %-34s %s" % (label, "OK (verifier failed as it must)" if failed_as_expected else "PROBLEM (verifier accepted a bad contract)"))
print("  RESULT: %s" % ("PASS - the verifier is not vacuous" if results and all(r for _, r in results) and restored_digest == original_digest else "FAIL"))
