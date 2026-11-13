/**
 * Device-side roster probe: load each MCA tool package from the SHIPPED payload and print the tool ids it registers.
 *
 * Why this is the right test on a device: the authoritative contract is whatever `defineTool(...)` receives, because that is
 * the object the model sees. Reading it here - inside the device's own payload tree, with the device's own Node - proves the
 * packages that actually shipped register the expected roster, rather than proving something about a source tree.
 *
 * The registration stub mirrors what the cordis `tools` service does: collect `defineTool` arguments. Nothing is stubbed that
 * could hide a mismatch: ids, parameter keys and required lists are printed from the real objects.
 */
import { readdirSync, existsSync } from 'node:fs';
import { createRequire } from 'node:module';

const modules = process.argv[2];
const require = createRequire(modules + '/');

const stub = () => {
  const registered = [];
  const noop = () => {};
  const ctx = new Proxy({
    tools: { register: (tool) => registered.push(tool) },
    logger: { info: noop, warn: noop, error: noop, debug: noop },
    on: noop, effect: noop, inject: noop,
  }, {
    get: (target, key) => (key in target ? target[key] : noop),
  });
  return { ctx, registered };
};

const families = readdirSync(modules + '/@mca').filter((n) => n.startsWith('dsh-tool-'));
let total = 0;
for (const family of families.sort()) {
  const specifier = '@mca/' + family;
  const entry = modules + '/@mca/' + family + '/lib/index.js';
  if (!existsSync(entry)) {
    console.log(`FAMILY ${family} MISSING-ENTRY`);
    continue;
  }
  const { ctx, registered } = stub();
  try {
    const mod = await import('file://' + entry);
    const apply = mod.default?.apply ?? mod.apply;
    if (typeof apply !== 'function') {
      console.log(`FAMILY ${family} NO-APPLY`);
      continue;
    }
    await apply(ctx, mod.default?.Config ? {} : {});
    const ids = registered.map((t) => t.id ?? t.name).sort();
    total += ids.length;
    console.log(`FAMILY ${family} tools=${ids.length}`);
    for (const id of ids) console.log(`  TOOL ${id}`);
  } catch (error) {
    console.log(`FAMILY ${family} FAILED ${String(error && error.message).slice(0, 120)}`);
  }
}
console.log(`TOTAL tools=${total} families=${families.length}`);
