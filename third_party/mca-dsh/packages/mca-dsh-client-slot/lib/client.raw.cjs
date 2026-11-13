// third_party/mca-dsh/packages/mca-dsh-client-slot/src/plugin.cjs
var TABLE_KEY = "__MCA_SLOT__";
function readTable(global) {
  try {
    const value = global[TABLE_KEY];
    if (value === null || typeof value !== "object") return null;
    const actions = value.actions !== null && typeof value.actions === "object" ? value.actions : value.surfaces !== null && typeof value.surfaces === "object" ? value.surfaces : null;
    if (actions === null) return null;
    return { actions, strip: value.strip, panels: value.panels };
  } catch (error) {
    return null;
  }
}
function surfaceEntries(table) {
  const out = [];
  for (const surface of Object.keys(table.actions)) {
    const actions = table.actions[surface];
    if (!Array.isArray(actions)) continue;
    const usable = actions.filter((action) => action !== null && typeof action === "object" && typeof action.id === "string" && action.id.length > 0 && typeof action.label === "string" && action.label.length > 0);
    if (usable.length > 0) out.push([surface, usable]);
  }
  return out;
}
function apply(ctx) {
  const table = readTable(typeof window === "undefined" ? {} : window);
  const warned = [];
  function warn(message) {
    if (warned.indexOf(message) !== -1) return;
    warned.push(message);
    try {
      if (typeof ctx?.logger?.warn === "function") ctx.logger.warn("mca-slot: " + message);
    } catch (ignored) {
    }
  }
  if (table === null) {
    warn("no contribution table on " + TABLE_KEY + " - the host half is not installed, so nothing is registered");
    return function dispose() {
    };
  }
  const entries = surfaceEntries(table);
  if (entries.length === 0) {
    warn("contribution table is present but declares no usable action");
    return function dispose() {
    };
  }
  const slots = ctx.slots;
  if (slots === null || typeof slots !== "object") {
    warn('the "slots" service is unavailable, so no contribution can be registered');
    return function dispose() {
    };
  }
  let order = 0;
  for (const pair of entries) {
    const surface = pair[0];
    const actions = pair[1];
    for (const action of actions) {
      const id = "mca:" + action.id;
      const options = {
        name: surface,
        id,
        order,
        locale: "mcaSlot",
        inject: () => ({ label: action.label })
      };
      order += 1;
      try {
        if (typeof slots.inject === "function") {
          slots.inject(surface, () => slots.register(options, mcaActionButton));
        } else {
          warn("slots.inject is unavailable; registering " + action.id + " eagerly");
          slots.register(options, mcaActionButton);
        }
      } catch (error) {
        warn("registering " + action.id + " on " + surface + " failed: " + String(error?.message ?? error));
      }
    }
  }
}
function mcaActionButton(props) {
  const jsxRuntime = require("react/jsx-runtime");
  const label = typeof props?.label === "string" ? props.label : "";
  const onClick = function() {
    try {
      if (typeof window !== "undefined" && typeof window.dispatchEvent === "function") {
        window.dispatchEvent(new CustomEvent("mca-slot-action", { detail: { label } }));
      }
    } catch (ignored) {
    }
  };
  return jsxRuntime.jsx("button", {
    type: "button",
    "data-mca-slot-action": "1",
    onClick,
    children: label
  });
}
exports.apply = apply;
exports.inject = ["slots"];
