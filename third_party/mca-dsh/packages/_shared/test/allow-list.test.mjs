/**
 * Guards the result allow list that every MCA tool builds from its own output schema.
 *
 * The allow list was silently empty for all 39 tools: the scanner matched the old expression-shaped fixture (`ok: { type:`)
 * but the schemas are JSON now (`"ok": { "type":`), so `pick()` discarded every field and each successful call returned only
 * `{ ok: true }`. Nothing failed - the model simply never saw any data - which is why this needs an explicit check rather than
 * a bug report.
 *
 * The scan function is lifted from the package sources and applied to each contract, so the test fails if either the regex or
 * a schema changes shape in a way that stops the two agreeing.
 */
import { readFileSync } from "node:fs";
import { test } from "node:test";
import assert from "node:assert/strict";

const ROOT = "E:/MAC/third_party/mca-dsh/packages";
const FAMILIES = ["a11y", "android", "browser", "shizuku", "vscreen"];

function scanFunction(path) {
  const source = readFileSync(path, "utf8");
  const start = source.indexOf("function declaredFields(");
  assert.ok(start >= 0, `${path}: declaredFields not found`);
  const end = source.indexOf("\n}", start);
  assert.ok(end > start, `${path}: declaredFields has no terminator`);
  return eval("(" + source.slice(start, end + 2) + ")");
}

for (const family of FAMILIES) {
  test(`${family}: every tool allows at least one result field`, async () => {
    const declaredFields = family === "a11y"
      ? scanFunction(`${ROOT}/mca-dsh-tool-a11y/lib/index.js`)
      : scanFunction(`${ROOT}/_shared/runtime/index.js`);
    const { TOOL_CONTRACT } = await import(`file:///${ROOT}/mca-dsh-tool-${family}/lib/contract-tools.js`);

    assert.ok(TOOL_CONTRACT.length > 0, "the contract is empty");
    const empty = [];
    for (const tool of TOOL_CONTRACT) {
      const fields = declaredFields(tool.outputSchema);
      if (fields.length <= 1) empty.push(`${tool.id}(${fields.length})`);
    }
    assert.deepEqual(empty, [],
      `tools whose allow list is empty or holds only 'ok'; every result for them would drop its data: ${empty.join(", ")}`);
  });
}
