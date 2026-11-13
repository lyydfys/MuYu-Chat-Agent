"""Verify that every MCA tool package satisfies the rules DSH's registrar actually enforces.

WHY THIS FILE EXISTS

The package tests compare each contract against the same recorded fixture that produced it, so a wrong assumption about the
host appears on both sides of the comparison and the test stays green. That is exactly how four of the five families shipped
with contracts the registrar refused:

    parameters: { type: "object", properties: {...} }   ->  "parameters.type must be a value schema object"
    required: true inside an output schema              ->  "schema.required is not supported by the value schema DSL"

Both were found by running the real registrar on a device, not by a unit test. This script encodes those two rules so the
same class of mistake fails here first, without a device.

WHAT IT CHECKS, PER TOOL

    1. `parameters` is a map of parameter name -> value schema (no JSON-Schema wrapper at that position)
    2. every parameter value is an object (a value schema), not a bare string
    3. `outputSchema` parses as JSON
    4. `outputSchema` contains no `required` keyword anywhere

Run: python scripts/dsh/a2/verify_contracts.py
Exit code 0 means every declared tool satisfies the host's rules.
"""
import io
import json
import os
import re
import sys

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", "..", ".."))
PACKAGES = os.path.join(REPO_ROOT, "third_party", "mca-dsh", "packages")

FAMILIES = [
    "mca-dsh-tool-a11y",
    "mca-dsh-tool-android",
    "mca-dsh-tool-browser",
    "mca-dsh-tool-shizuku",
    "mca-dsh-tool-vscreen",
]

# Expected roster, from the runtime reflection of the reference packages. a11y carries twelve because two of its tools are
# registered by a factory (android_back/android_home), which a literal-name scan misses.
EXPECTED = {
    "mca-dsh-tool-a11y": 12,
    "mca-dsh-tool-android": 5,
    "mca-dsh-tool-browser": 10,
    "mca-dsh-tool-shizuku": 5,
    "mca-dsh-tool-vscreen": 7,
}


def load_contract(path):
    """Return [(id, parameters_json_text, output_schema_text), ...] from a generated contract module."""
    text = io.open(path, encoding="utf-8").read()
    entries = []
    for match in re.finditer(r'    id: ("[^"]+"),\n(.*?)\n  \},', text, re.S):
        tool_id = json.loads(match.group(1))
        body = match.group(2)
        params = re.search(r"    parameters: (\{.*?\}),\n    rawParameterDocs:", body, re.S)
        schema = re.search(r'    outputSchema: ("(?:[^"\\]|\\.)*"),', body)
        entries.append((tool_id, params.group(1) if params else "{}", schema.group(1) if schema else None))
    return entries


def count_required(node):
    if isinstance(node, dict):
        return (1 if "required" in node else 0) + sum(count_required(v) for v in node.values())
    if isinstance(node, list):
        return sum(count_required(v) for v in node)
    return 0


def main():
    total = 0
    problems = []

    for family in FAMILIES:
        path = os.path.join(PACKAGES, family, "lib", "contract-tools.js")
        if not os.path.isfile(path):
            problems.append("%s: no generated contract at %s" % (family, path))
            print("  %-22s MISSING" % family)
            continue

        entries = load_contract(path)
        family_problems = 0

        for tool_id, params_text, schema_text in entries:
            total += 1
            label = "%s/%s" % (family, tool_id)

            try:
                params = json.loads(params_text)
            except Exception as error:
                problems.append("%s: parameters are not JSON (%s)" % (label, error))
                family_problems += 1
                continue

            # Rule 1: a JSON-Schema wrapper at the parameters position is what the registrar refuses.
            if isinstance(params, dict) and params.get("type") == "object" and isinstance(params.get("properties"), dict):
                problems.append("%s: parameters still wrapped in {type:object,properties} - the host rejects this" % label)
                family_problems += 1
            else:
                # Rule 2: each declared parameter must be a value schema object.
                for name, spec in params.items():
                    if not isinstance(spec, dict):
                        problems.append("%s.%s: parameter is not a schema object" % (label, name))
                        family_problems += 1

            # Rules 3 and 4: the output schema is JSON text with no `required` keyword.
            if schema_text is None:
                problems.append("%s: no outputSchema" % label)
                family_problems += 1
                continue
            try:
                schema = json.loads(json.loads(schema_text))
            except Exception as error:
                problems.append("%s: outputSchema is not valid JSON (%s)" % (label, error))
                family_problems += 1
                continue
            required = count_required(schema)
            if required:
                problems.append("%s: outputSchema carries %d `required` keyword(s) - the host's DSL has none" % (label, required))
                family_problems += 1

        expected = EXPECTED.get(family)
        if expected is not None and len(entries) != expected:
            problems.append("%s: %d tools, expected %d" % (family, len(entries), expected))
            family_problems += 1

        print("  %-22s tools=%-3d expected=%-3d problems=%d"
              % (family, len(entries), expected if expected is not None else -1, family_problems))

    print()
    print("  TOTAL tools=%d checks=%d problems=%d" % (total, len(FAMILIES) * 4, len(problems)))
    for problem in problems:
        print("    - " + problem)
    print("  RESULT: %s" % ("PASS - every contract satisfies the host's rules" if not problems else "FAIL"))
    return 0 if not problems else 1


if __name__ == "__main__":
    sys.exit(main())
