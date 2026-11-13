window.__ModuleLoader__.load({
  id: "@mca/dsh-client-composer",
  factory: function (require) {
    var module = { exports: {} };
    var exports = module.exports;
    var __mcaRequire = require;
    var __defProp = Object.defineProperty;
    var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
    var __getOwnPropNames = Object.getOwnPropertyNames;
    var __hasOwnProp = Object.prototype.hasOwnProperty;
    var __export = (target, all) => {
      for (var name2 in all)
        __defProp(target, name2, { get: all[name2], enumerable: true });
    };
    var __copyProps = (to, from, except, desc) => {
      if (from && typeof from === "object" || typeof from === "function") {
        for (let key of __getOwnPropNames(from))
          if (!__hasOwnProp.call(to, key) && key !== except)
            __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
      }
      return to;
    };
    var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);
    
    // third_party/mca-dsh/packages/mca-dsh-client-composer/src/plugin.mjs
    var plugin_exports = {};
    __export(plugin_exports, {
      apply: () => apply,
      inject: () => inject,
      name: () => name
    });
    module.exports = __toCommonJS(plugin_exports);
    
    // third_party/mca-dsh/packages/mca-dsh-client-composer/src/logic.mjs
    var MODES = [
      { id: "queue", label: "\u6392\u961F\u53D1\u9001", title: "\u5F53\u524D\u8F6E\u6B21\u7ED3\u675F\u540E\u53D1\u9001" },
      { id: "steer", label: "\u63D2\u8BDD\u53D1\u9001", title: "\u628A\u6D88\u606F\u63D2\u8FDB\u6B63\u5728\u8FD0\u884C\u7684\u8F6E\u6B21" },
      { id: "interrupt", label: "\u4E2D\u65AD\u5E76\u53D1\u9001", title: "\u505C\u6B62\u5F53\u524D\u8F6E\u6B21\uFF0C\u7136\u540E\u7ACB\u5373\u53D1\u9001" }
    ];
    var SURFACE = "conversation.input.right";
    var DEFAULT_MODE = "queue";
    function modeOf(value) {
      return MODES.some((m) => m.id === value) ? value : DEFAULT_MODE;
    }
    
    // third_party/mca-dsh/packages/mca-dsh-client-composer/src/plugin.mjs
    var name = "mca-dsh-client-composer";
    var inject = ["slots", "configForms"];
    var OFFICIAL_NAMESPACE = "ui-conversation";
    var OFFICIAL_FIELD = "busyEnter";
    var UI_NAMESPACE = "ui-composer";
    var jsxCache;
    var reactCache;
    function reqOf() {
      const req = typeof __mcaRequire === "function" ? __mcaRequire : void 0;
      if (req === void 0) {
        throw new Error("[mca/dsh-client-composer] the module require is unavailable");
      }
      return req;
    }
    function jsxRuntime() {
      if (jsxCache === void 0) jsxCache = reqOf()("react/jsx-runtime");
      return jsxCache;
    }
    function reactRuntime() {
      if (reactCache === void 0) reactCache = reqOf()("react");
      return reactCache;
    }
    var modeStore = /* @__PURE__ */ (() => {
      let value = "queue";
      const listeners = /* @__PURE__ */ new Set();
      return {
        getSnapshot: () => value,
        subscribe: (listener) => {
          listeners.add(listener);
          return () => {
            listeners.delete(listener);
          };
        },
        set: (next) => {
          if (next === value) return;
          value = next;
          for (const listener of listeners) {
            try {
              listener();
            } catch {
            }
          }
        }
      };
    })();
    function ModeControl(props) {
      const rt = jsxRuntime();
      const react = reactRuntime();
      const [rendered, setRendered] = react.useState(() => modeOf(props.mode));
      react.useEffect(() => modeStore.subscribe(() => setRendered(modeStore.getSnapshot())), []);
      react.useEffect(() => {
        modeStore.set(modeOf(props.mode));
        setRendered(modeOf(props.mode));
      }, [props.mode]);
      const active = modeOf(rendered);
      return rt.jsx("div", {
        "data-mca-composer": "1",
        style: {
          display: "flex",
          gap: "2px",
          alignItems: "center",
          font: "inherit",
          fontSize: "var(--dsh-content-font-size, 0.8125rem)",
          flexWrap: "nowrap"
        },
        children: MODES.map((m) => {
          const disabled = m.id === "interrupt";
          return rt.jsx("button", {
            key: m.id,
            type: "button",
            title: disabled ? m.title + "\uFF08\u5F53\u524D\u63A5\u7F1D\u672A\u63D0\u4F9B stop \u52A8\u4F5C\uFF0C\u6682\u4E0D\u53EF\u7528\uFF09" : m.title,
            "data-mca-composer-mode": m.id,
            "data-mca-composer-unavailable": disabled ? "1" : void 0,
            "aria-pressed": m.id === active ? "true" : "false",
            disabled,
            style: {
              padding: "2px 6px",
              border: "1px solid color-mix(in oklab, currentColor 22%, transparent)",
              borderRadius: "6px",
              background: m.id === active ? "color-mix(in oklab, currentColor 14%, transparent)" : "transparent",
              color: "inherit",
              font: "inherit",
              cursor: disabled ? "not-allowed" : "pointer",
              whiteSpace: "nowrap",
              opacity: disabled ? 0.55 : 1
            },
            onClick: () => props.onPick(m.id),
            children: m.label
          });
        })
      });
    }
    function apply(ctx) {
      const slots = ctx.slots;
      let configForms;
      try {
        configForms = ctx.configForms;
      } catch {
        configForms = void 0;
      }
      const readOfficial = () => {
        try {
          const form = configForms === void 0 ? void 0 : configForms.get(OFFICIAL_NAMESPACE);
          if (form !== void 0 && typeof form.get === "function") {
            const value = form.get(OFFICIAL_FIELD);
            if (modeOf(value) === value) return modeOf(value);
          }
        } catch {
        }
        return modeOf(modeStore.getSnapshot());
      };
      const writeOfficial = (mode) => {
        const next = modeOf(mode);
        modeStore.set(next);
        let durable = false;
        try {
          const form = configForms === void 0 ? void 0 : configForms.get(OFFICIAL_NAMESPACE);
          if (form !== void 0 && typeof form.set === "function") {
            form.set(OFFICIAL_FIELD, next);
            durable = true;
          }
        } catch {
          durable = false;
        }
        return durable || modeStore.getSnapshot() === next;
      };
      slots.inject(SURFACE, () => slots.register({
        name: SURFACE,
        id: "mca-composer-modes",
        order: -1,
        locale: UI_NAMESPACE,
        inject: (sessionId) => ({
          sessionId,
          mode: readOfficial(),
          getMode: readOfficial,
          onPick: writeOfficial,
          writeOfficial
          // TEMPORARY: expose the resolved form so the probe can report what the write path actually sees.
        })
      }, (props) => {
        if (props === void 0 || props.sessionId === void 0) return null;
        return ModeControl({
          mode: props.getMode ? props.getMode() : props.mode,
          onPick: props.onPick
        });
      }));
      return () => {
      };
    }
    
    return module.exports;
  },
});
