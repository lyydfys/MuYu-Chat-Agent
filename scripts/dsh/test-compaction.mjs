// Run the actual bundled Web plugin against a synthetic, idle session. Dependencies
// resolve from the matching npm closure, without modifying its installed files.
import assert from "node:assert/strict"
import { createHash } from "node:crypto"
import { readFileSync } from "node:fs"
import { registerHooks } from "node:module"
import { resolve } from "node:path"
import { pathToFileURL } from "node:url"
import { execFileSync } from "node:child_process"

const [, , npmRoot, archive] = process.argv
assert.ok(npmRoot && archive, "Expected node_modules directory and payload.zip")
const relative = "@deepseek-ai/dsh-compaction-basic/lib/index.js"
const target = "dshroot/lib/node_modules/" + relative
const url = pathToFileURL(resolve(npmRoot, relative)).href
const pins = JSON.parse(readFileSync(new URL("./patches/pins.json", import.meta.url)))
const pin = pins.patches.find(row => row.appliesTo === target)
const digest = bytes => createHash("sha256").update(bytes).digest("hex")
assert.equal(digest(readFileSync(new URL(url))), pin.before)
const source = execFileSync("python", ["-c",
    "import sys,zipfile;sys.stdout.buffer.write(zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]))",
    archive, target])
assert.equal(digest(source), pin.after)
const original = await import(url)
const hooks = registerHooks({
    load(id, context, next) {
        if (id !== url + "?payload") return next(id, context)
        return { shortCircuit: true, format: "module", source }
    }
})
const patched = await import(url + "?payload")
hooks.deregister()

async function pressure(module, { provider = "mca", window = 16384, output = 4096,
    total = 5000, config = {} } = {}) {
    const ctx = {
        reflect: { provide() {} },
        sessionProjections: { register: () => Promise.resolve({}) },
        tokenMeter: { measure: () => ({ totalTokens: total }) },
        get: () => undefined,
        llm: { resolveModelInfo: async () => ({ context: { contextWindow: window } }) }
    }
    const engine = new module.BasicCompactionEngine(ctx, { auto: false, ...config })
    const header = { config: { provider, model: "fixture", maxTokens: output } }
    return engine.compactPressure({ session: { seq: 0 } }, header, undefined, true)
}

await assert.rejects(pressure(original), /32768 headroom tokens/)
assert.equal(await pressure(patched), null)
assert.equal(await pressure(patched, { window: 8192, output: 4096, total: 2000 }), null)
assert.equal(await pressure(patched, { window: 128000, output: 64000 }), null)
await assert.rejects(pressure(patched, { provider: "other" }), /32768 headroom tokens/)
await assert.rejects(pressure(patched, { output: 16384 }), /no message budget/)
await assert.rejects(pressure(patched, { config: { headroomTokens: 14000 } }), /14000 headroom tokens/)
await assert.rejects(pressure(patched, { config: { modelPolicies: [
    { provider: "mca", model: "fixture", headroomTokens: 15000 }
] } }), /15000 headroom tokens/)
await assert.rejects(pressure(patched, { config: { minSummaryTokens: 12000 } }), /minSummaryTokens .12000/)
assert.equal(await pressure(patched, { provider: "other", window: 65536, output: 64000 }), null)
assert.equal(await pressure(patched, { output: 0 }), null)
console.log("PASS: original failure reproduced and ten bundled compaction cases checked")
