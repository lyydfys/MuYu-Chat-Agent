/**
 * Minimal Chrome DevTools Protocol client for verifying the DSH page on a device.
 *
 * WHY THIS EXISTS
 *
 * Touch injection into the DSH WebView does not reliably trigger page controls - `input tap`, `input touchscreen tap` and a
 * duration-based swipe all left the preview notice in place, even though the notice is page content (it does not appear in
 * the uiautomator hierarchy). Guessing coordinates per screen size is also the wrong foundation for repeatable verification.
 *
 * The WebView exposes a devtools socket in this build, so the page can be inspected and driven directly: read computed CSS
 * variables, query the DOM, dispatch real keyboard events. That turns "does the keyboard adaptation work" from a screenshot
 * judgement into an assertion on observable state.
 *
 * USAGE
 *
 *   node scripts/dsh/a2/cdp.mjs <forwarded-port> <steps.json>
 *
 * `steps.json` is an array of `{ "label": "...", "expression": "<JS>", "await": false }`. Each expression is evaluated in the
 * page's main world and its JSON-serialisable value printed. Exit code is non-zero if any step throws.
 */
import { readFileSync } from "node:fs";

const port = process.argv[2];
const stepsPath = process.argv[3];

if (!port || !stepsPath) {
  console.error("usage: node cdp.mjs <port> <steps.json>");
  process.exit(2);
}

const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
const page = targets.find((t) => t.type === "page" && t.webSocketDebuggerUrl);
if (!page) {
  console.error("no page target with a debugger url");
  process.exit(2);
}
console.log(`  target: ${page.title}  ${page.url}`);

const socket = new WebSocket(page.webSocketDebuggerUrl);
let nextId = 1;
const pending = new Map();

socket.addEventListener("message", (event) => {
  const message = JSON.parse(event.data);
  if (message.id && pending.has(message.id)) {
    const { resolve, reject } = pending.get(message.id);
    pending.delete(message.id);
    if (message.error) reject(new Error(JSON.stringify(message.error)));
    else resolve(message.result);
  }
});

function send(method, params = {}) {
  const id = nextId++;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    socket.send(JSON.stringify({ id, method, params }));
  });
}

await new Promise((resolve, reject) => {
  socket.addEventListener("open", resolve, { once: true });
  socket.addEventListener("error", reject, { once: true });
});

const steps = JSON.parse(readFileSync(stepsPath, "utf8"));
let failures = 0;

/**
 * Clicks an element the way a finger does, instead of calling `element.click()`.
 *
 * Measured: `element.click()` on the preview notice's 继续 button returns normally and changes nothing - the page listens for
 * pointer events, which a synthetic `click()` does not produce. CDP's Input.dispatchMouseEvent goes through the real input
 * pipeline, so pointerdown/up and the resulting click all fire in the order the page expects.
 */
async function clickByText(label) {
  const rect = await send("Runtime.evaluate", {
    expression: `(function(){ var t=${JSON.stringify(label)}; var found=null;
      document.querySelectorAll('button,[role="button"],[role="tab"],a,div,span').forEach(function(el){
        if (found) return;
        var own=(el.innerText||'').trim();
        // Icon-only controls carry no visible text: their name is in aria-label or title, so both are matched.
        var aria=(el.getAttribute('aria-label')||'').trim();
        var title=(el.getAttribute('title')||'').trim();
        var hit = t.startsWith('@') ? el.matches(t.slice(1))
          : (own===t || aria===t || title===t || (own.startsWith(t) && own.length<=t.length+4));
        if (hit && el.getBoundingClientRect().width>0) found=el;
      });
      if(!found) return null;
      var r=found.getBoundingClientRect();
      return { x: Math.round(r.left + r.width/2), y: Math.round(r.top + r.height/2), w: Math.round(r.width), h: Math.round(r.height) }; })()`,
    returnByValue: true,
  });
  const box = rect.result?.value;
  if (!box) throw new Error(`no element matching ${label}`);
  for (const type of ["mousePressed", "mouseReleased"]) {
    await send("Input.dispatchMouseEvent", {
      type,
      x: box.x,
      y: box.y,
      button: "left",
      clickCount: 1,
      pointerType: "touch",
    });
  }
  return box;
}

for (const step of steps) {
  try {
    if (step.click) {
      const box = await clickByText(step.click);
      console.log(`  ${step.label ?? step.click}: clicked at ${box.x},${box.y} (${box.w}x${box.h})`);
      continue;
    }
    if (step.method) {
      const result = await send(step.method, step.params ?? {});
      console.log(`  ${step.label ?? step.method}: ${JSON.stringify(result).slice(0, 200)}`);
      continue;
    }
    const result = await send("Runtime.evaluate", {
      expression: step.expression,
      returnByValue: true,
      awaitPromise: step.await === true,
      userGesture: true,
    });
    if (result.exceptionDetails) {
      throw new Error(result.exceptionDetails.exception?.description ?? "evaluation threw");
    }
    const value = result.result?.value;
    const rendered = typeof value === "string" ? value : JSON.stringify(value);
    console.log(`  ${step.label}: ${rendered}`);
  } catch (error) {
    failures += 1;
    console.log(`  ${step.label}: FAILED - ${error.message.slice(0, 160)}`);
  }
}

socket.close();
process.exit(failures === 0 ? 0 : 1);
