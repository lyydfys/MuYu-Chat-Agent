/**
 * @mca/dsh-client-composer - three-way submit control for the official composer.
 *
 * WHAT THIS PLUGIN DOES, AND WHY IT IS SPLIT IN TWO HALVES
 *
 * The control renders into `conversation.input.right` (section 141). It cannot dispatch a submission itself, because
 * that surface hands the child only a sessionId (section 142) - the official keyboard and the stop action are not
 * reachable there.
 *
 * But two of the three modes do not need a keyboard at all: `queue` and `steer` ARE the official `busyEnter` preference,
 * and the official composer honours it when the user presses Enter while busy. So this plugin makes the choice REAL by
 * writing the same preference the official UI reads:
 *
 *     const inject = ['slots', 'configForms'];          // both are real services (section 143, measured)
 *     ctx.configForms.get('ui-conversation').set('busyEnter', 'queue' | 'steer')
 *
 * That is a behaviour change with no unreachable API involved. The third mode (interrupt-and-send) still needs the stop
 * action, which no reachable seam exposes, so it is presented honestly as unavailable rather than faked.
 *
 * MEASURED FACTS THIS FILE DEPENDS ON
 *
 *   * `ctx.slots` is legal only because the module exports `inject` naming it (section 136).
 *   * `conversation.input.right` is a { kind: "list", scope: "session" } child of the official composer (section 120).
 *   * The official settings package declares `configForms` and calls `ctx.configForms.get(NAMESPACE)` for exactly this
 *     purpose (section 143), and `ComposerSubmissionPolicy.setBusyEnter` writes `host.set("busyEnter", behavior)`.
 */
import { SURFACE, NAMESPACE, modeOf, MODES } from './logic.mjs';

export const name = 'mca-dsh-client-composer';

/** Services this plugin reads. Cordis authorises `ctx.<name>` through THIS export (§136). */
export const inject = ['slots', 'configForms'];

/** The official settings namespace that carries `busyEnter`. */
const OFFICIAL_NAMESPACE = 'ui-conversation';
const OFFICIAL_FIELD = 'busyEnter';

const UI_NAMESPACE = 'ui-composer';

/** Resolve react lazily; `__mcaRequire` is published by build.mjs from the factory scope (never at module scope). */
let jsxCache;
let reactCache;

/** The module require published by build.mjs from the factory scope (never at module scope). */
function reqOf() {
  // eslint-disable-next-line no-undef -- published by the module-system factory
  const req = typeof __mcaRequire === 'function' ? __mcaRequire : undefined;
  if (req === undefined) {
    throw new Error('[mca/dsh-client-composer] the module require is unavailable');
  }
  return req;
}

function jsxRuntime() {
  if (jsxCache === undefined) jsxCache = reqOf()('react/jsx-runtime');
  return jsxCache;
}

function reactRuntime() {
  if (reactCache === undefined) reactCache = reqOf()('react');
  return reactCache;
}

/**
 * The current mode, held where the component can subscribe to it.
 *
 * MEASURED (§154): the official form has `set` but NOT `get`, so a written value cannot be read back from it; and the
 * component is re-rendered only when something it subscribes to changes. This store supplies both halves.
 */
const modeStore = (() => {
  let value = 'queue';
  const listeners = new Set();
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
          /* a broken listener must not stop the others */
        }
      }
    },
  };
})();

function ModeControl(props) {
  const rt = jsxRuntime();
  const react = reactRuntime();
  // useState + useEffect rather than useSyncExternalStore: the latter is absent from minimal React stubs (measured by
  // the loadability probe), and this component only needs to re-render on its own store.
  const [rendered, setRendered] = react.useState(() => modeOf(props.mode));
  react.useEffect(() => modeStore.subscribe(() => setRendered(modeStore.getSnapshot())), []);
  react.useEffect(() => {
    modeStore.set(modeOf(props.mode));
    setRendered(modeOf(props.mode));
  }, [props.mode]);
  const active = modeOf(rendered);
  return rt.jsx('div', {
    'data-mca-composer': '1',
    style: {
      display: 'flex', gap: '2px', alignItems: 'center', font: 'inherit',
      fontSize: 'var(--dsh-content-font-size, 0.8125rem)', flexWrap: 'nowrap',
    },
    children: MODES.map((m) => {
      const disabled = m.id === 'interrupt';
      return rt.jsx('button', {
        key: m.id,
        type: 'button',
        title: disabled
          ? m.title + '（当前接缝未提供 stop 动作，暂不可用）'
          : m.title,
        'data-mca-composer-mode': m.id,
        'data-mca-composer-unavailable': disabled ? '1' : undefined,
        'aria-pressed': m.id === active ? 'true' : 'false',
        disabled,
        style: {
          padding: '2px 6px',
          border: '1px solid color-mix(in oklab, currentColor 22%, transparent)',
          borderRadius: '6px',
          background: m.id === active ? 'color-mix(in oklab, currentColor 14%, transparent)' : 'transparent',
          color: 'inherit', font: 'inherit', cursor: disabled ? 'not-allowed' : 'pointer',
          whiteSpace: 'nowrap', opacity: disabled ? 0.55 : 1,
        },
        onClick: () => props.onPick(m.id),
        children: m.label,
      });
    }),
  });
}

export function apply(ctx) {
  const slots = ctx.slots;
  // Cordis authorises ctx.configForms because the module declares it; a host that omits it (a loadability probe, or a
  // profile without the settings plugin) must still mount the control, so the read is tolerated and the store alone
  // drives the rendering in that case.
  let configForms;
  try {
    configForms = ctx.configForms;
  } catch {
    configForms = undefined;
  }


  /** Read the official preference; falls back to the default when the form is absent. */
  /**
   * Resolve the mode from the least fragile source available.
   *
   * The official form exposes `set` but NOT `get` (measured, §154), so `form.get(...)` is tried only defensively and the
   * store is the real source. The store starts at the documented default and is updated on every press.
   */
  const readOfficial = () => {
    try {
      const form = configForms === undefined ? undefined : configForms.get(OFFICIAL_NAMESPACE);
      if (form !== undefined && typeof form.get === 'function') {
        const value = form.get(OFFICIAL_FIELD);
        if (modeOf(value) === value) return modeOf(value);
      }
    } catch {
      /* fall through to the store */
    }
    return modeOf(modeStore.getSnapshot());
  };

  /**
   * Write the choice where it BEHAVES, and where it RENDERS.
   *
   * The durable half is the official form (`host.set(field, value)` is what ComposerSubmissionPolicy.setBusyEnter does,
   * §151). The render half is the store, because the form cannot be read back (§154) and the component needs a
   * subscription to re-render at all.
   *
   * @returns true when at least one half was accepted
   */
  const writeOfficial = (mode) => {
    const next = modeOf(mode);
    modeStore.set(next);
    let durable = false;
    try {
      const form = configForms === undefined ? undefined : configForms.get(OFFICIAL_NAMESPACE);
      if (form !== undefined && typeof form.set === 'function') {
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
    id: 'mca-composer-modes',
    order: -1,
    locale: UI_NAMESPACE,
    inject: (sessionId) => ({
      sessionId,
      mode: readOfficial(),
      getMode: readOfficial,
      onPick: writeOfficial,
      writeOfficial,
      // TEMPORARY: expose the resolved form so the probe can report what the write path actually sees.
    }),
  }, (props) => {
    if (props === undefined || props.sessionId === undefined) return null;
    return ModeControl({
      mode: props.getMode ? props.getMode() : props.mode,
      onPick: props.onPick,
    });
  }));

  return () => {};
}
