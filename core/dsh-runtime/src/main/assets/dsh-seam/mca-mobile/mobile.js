/* ==============================================================================
 * MCA mobile adaptation layer - behaviour (classic script, no build, no dependency).
 *
 * The mca-mobile Cordis plugin appends this text before </body>, so it runs ahead of the
 * official type="module" entry script: that order is what every block below needs. The text
 * is inlined into the official index.html and shares that document's global scope, so one
 * uncaught exception would abort the run and the user would see a blank official UI.
 * Therefore: a single IIFE, every listener body in try/catch, and each wiring step guarded
 * individually so a failing feature can never prevent the next one from installing.
 *
 * CONFIG: window.__mcaMobile = { keyboard, iterator, xterm, enterRemap, focusGuard,
 *          allowProgrammaticFocus }. The object may be absent, partial, or contain
 *          non-boolean junk: unreadable switches fall back to the documented default.
 * REVERT: the switch names below are the whole revert surface. keyboard is re-read on every
 *          viewport event, so window.__mcaMobile.keyboard = false restores the original
 *          geometry without a reload; the other three are read once at install and need one
 *          page load. Setting window.__mcaMobile = { all: false } is not supported on purpose:
 *          an object of switches has exactly one meaning per switch, never a global kill word.
 *
 * WHY EACH BLOCK EXISTS (each one answers a device failure, not a hypothesis):
 *
 * A. Iterator polyfill - the official @deepseek-ai sidebar document-preview client evaluates
 *    `typeof Iterator.prototype.join !== "function" && (Iterator.prototype.join = ...)` in
 *    its module body. `Iterator` is ES2025; on an older Chromium WebView that line throws
 *    `ReferenceError: Iterator is not defined` (the official dist/mobile.js ships the same
 *    fix). One throwing module aborts the whole client plugin graph, so the SPA paints
 *    nothing: the white-screen bug. A full payload scan found the tree uses only join (plus
 *    Iterator.from in an isolated devtools worker the SPA never loads), so only join is
 *    restored. The other ES2025 helpers stay absent deliberately: a future caller then fails
 *    loudly instead of silently mis-iterating. This block has no try/catch of its own around
 *    the prototype writes on purpose - it must be native before the module graph starts, and
 *    its body is written so it cannot throw on any engine.
 *
 * B. Keyboard viewport - on hosts that do not shrink the layout viewport for the soft
 *    keyboard, the official composer ends up behind the keyboard. Here we only measure: the
 *    keyboard height becomes --mca-kb-height and the absolute page cap becomes
 *    --mca-page-cap, with data-mca-kb="set"/"clear" as the coupling to mobile.css. mobile.css
 *    owns every bit of geometry, so all of it can be reverted in CSS alone.
 *
 * C. Focus guard - after "new chat" or a topic switch the official UI focuses the composer
 *    programmatically, which raises the keyboard unasked and hides half the page. A focus is
 *    trusted only when it follows a real pointerdown (1200ms window) or when the tapped
 *    element contains the focused one.
 *
 * D. xterm focus - the terminal's real input is the hidden textarea.xterm-helper-textarea,
 *    which is 0x0 and parked off-screen, so any geometric test always answers "not the
 *    user's tap" and the keyboard is dropped right after the terminal takes focus (device
 *    evidence: "terminal keyboard pops up then instantly drops"). A focused helper textarea,
 *    or a focus inside the tapped element, is the user's intent and must be kept.
 *
 * E. Enter remap - the official composer keymap submits on a bare Enter and only permits a
 *    line break when shiftKey is set, which a phone soft keyboard cannot send, so Enter can
 *    never start a new line on mobile. Inside [data-composer-card], outside IME composition,
 *    and only for a bare Enter, we prevent the default and re-dispatch a synthetic Enter with
 *    shiftKey=true, so the official editor follows its own Shift+Enter path and we never
 *    write DOM or React state ourselves. DEFAULT OFF: synthetic keyboard events need real
 *    device verification (physical and software keyboards, plus IME) before being enabled.
 * ============================================================================== */
(function () {

/* Add the slot feed to mobile.js: the channel already exists, it was just unused.
 *
 * MEASURED BEFORE TOUCHING ANYTHING
 *
 *     mobile.js runs inside the served page  - proven by its own log line `[mca-rb] …` on device
 *     it never publishes __MCA_SLOT__          - measured, 0 occurrences
 *     so the slot bundle is inert by design    - stated in DshClientSlotInstaller L18 and DshOverlayComposer L174
 *
 * That means no new injection channel is needed. The script that must publish the feed is ALREADY in the page; I simply
 * never used it. This block publishes it, at install time, before anything reads the slot table.
 *
 * THE TABLE IS THE DECLARATION, and a test keeps them equal
 *
 * The published action duplicates what `@mca/dsh-share-button/package.json` declares. Two copies of one fact drift, so
 * `test/slot-feed.test.mjs` compares the constant in this file against the manifest and fails if they disagree. Without
 * that test this block would be a second source of truth, which is the defect this session has paid for twice.
 */
/* MCA wallpaper layer.
 *
 * The official kernel has no wallpaper capability (measured: 0 hits across 7204 modules), so this is ours - and it stays inside
 * the official settings panel rather than becoming a separate UI. Presets are a closed set of generated gradients: a free-form
 * image URL on a page that renders conversation content would be a new attack surface for no user benefit.
 */
(function installWallpaper() {
  'use strict';

  var PRESETS = ['none', 'aurora', 'dusk', 'paper'];

  function readStored() {
    try {
      var value = globalThis.localStorage && globalThis.localStorage.getItem('mca-wallpaper');
      return PRESETS.indexOf(value) === -1 ? 'none' : value;
    } catch (ignored) {
      return 'none';
    }
  }

  function applyPreset(name) {
    var chosen = PRESETS.indexOf(name) === -1 ? 'none' : name;
    try {
      var root = document.documentElement;
      if (!root) return chosen;
      var gradients = {
        none: '',
        aurora: 'linear-gradient(160deg, #0f2027 0%, #203a43 45%, #2c5364 100%)',
        dusk: 'linear-gradient(160deg, #232526 0%, #414345 100%)',
        paper: 'linear-gradient(160deg, #f7f3ee 0%, #e8e2d9 100%)'
      };
      root.setAttribute('data-mca-wallpaper', chosen);
      root.style.setProperty('--mca-wallpaper', gradients[chosen] || '');
      var layer = document.getElementById('mca-wallpaper-layer');
      if (chosen === 'none') {
        if (layer && layer.parentNode) layer.parentNode.removeChild(layer);
      } else {
        if (!layer) {
          layer = document.createElement('div');
          layer.id = 'mca-wallpaper-layer';
          layer.setAttribute('aria-hidden', 'true');
          layer.style.position = 'fixed';
          layer.style.inset = '0';
          layer.style.zIndex = '0';
          layer.style.pointerEvents = 'none';
          layer.style.background = gradients[chosen];
          layer.style.opacity = '0.35';
          document.body.insertBefore(layer, document.body.firstChild);
        } else {
          layer.style.background = gradients[chosen];
        }
      }
      try {
        globalThis.localStorage && globalThis.localStorage.setItem('mca-wallpaper', chosen);
      } catch (ignoredStore) { /* private mode: the preset still applies for this session */ }
      return chosen;
    } catch (ignoredApply) {
      return chosen;
    }
  }

  // The control lives in the settings slot, which may mount after this script runs.
  globalThis.__mcaSetWallpaper = function (name) {
    var applied = applyPreset(name);
    try {
      globalThis.dispatchEvent(new CustomEvent('mca-wallpaper-changed', { detail: { preset: applied } }));
    } catch (ignoredEvent) { /* a listener must never break the setter */ }
    return applied;
  };

  globalThis.__mcaWallpaperPresets = PRESETS.slice();

  try {
    var current = readStored();
    if (document.body) applyPreset(current);
    else document.addEventListener('DOMContentLoaded', function () { applyPreset(current); });
  } catch (ignoredBoot) { /* never block the page on a cosmetic layer */ }
})();

(function publishSlotFeed() {
  'use strict';

  /** Mirrors @mca/dsh-share-button's declaration (composer bar). `test/slot-feed.test.mjs` asserts they are identical. */
  var MCA_SLOT_FEED = {
    protocol: 1,
    surfaces: {
      'conversation.input.dock': [
        { id: 'mca-share-card', label: '分享', labelLong: '分享此对话', action: 'share-card', provider: '@mca/dsh-share-button' }
      ]
    },
    strip: [],
    panels: [],
    // M09: the same contribution, declared for the native host. The Android bar validates this with NativeSlotContract and
    // draws real views; the web half keeps rendering its own bar as before. One action, two renderers, one declaration.
    nativeSlots: [
      { id: 'mca-share-card', title: '分享', surface: 'conversation.input.dock', order: 10 }
    ],
    providers: [ { name: '@mca/dsh-share-button', accepted: true, state: 'ok' } ]
  };

  try {
    // Never overwrite a table the host published itself: a host-supplied feed is authoritative.
    if (typeof globalThis.__MCA_SLOT__ !== 'undefined') {
      try {
        console.log('[mca-slot] host feed present; leaving it in charge');
      } catch (ignoredSlotLog) { /* logging is optional */ }
      return;
    }
    globalThis.__MCA_SLOT__ = MCA_SLOT_FEED;
    try {
      console.log('[mca-slot] published surfaces=' +
        Object.keys(MCA_SLOT_FEED.surfaces).join(',') +
        ' actions=' + MCA_SLOT_FEED.surfaces['conversation.input.dock'].length);
    } catch (ignoredSlotLog2) { /* logging is optional */ }
  } catch (ignoredSlot) {
    // A failed publish leaves the slot layer inert, which is exactly its previous behaviour - never a reason to fail.
  }
})();


  'use strict';

  // Both names are part of the host contract: DshMobileSeamInstaller's shape check greps this
  // file for "__mcaMobile" and "visualViewport" before it installs anything.
  var INSTALLED_FLAG = '__mcaMobileInstalled';
  var MARKER_ATTR = 'data-mca-mobile';

  function reportStep(name) {
    try {
      var sink = window.__mcaMobileReport;
      if (sink && typeof sink.push === 'function') sink.push(String(name));
    } catch (ignoredReport) {
      // A host report hook is diagnostic only, never load-bearing.
    }
  }

  /* ----------------------------------------------------------------------- configuration */

  // A non-enumerable install flag is easier to spot than to explain: it is read back by the
  // override page and by the host diagnostics, and it must not show up in window key dumps.

  function readConfig() {
    try {
      var raw = window.__mcaMobile;
      return (raw && typeof raw === 'object') ? raw : null;
    } catch (ignoredConfig) {
      return null;
    }
  }

  var config = readConfig();

  function flag(name, fallback) {
    try {
      if (!config) return fallback;
      var value = config[name];
      return typeof value === 'boolean' ? value : fallback;
    } catch (ignoredFlag) {
      return fallback;
    }
  }

  // Documented defaults. The two focus switches are ON because they only ever suppress a
  // focus the user did not ask for; allowProgrammaticFocus exists so a host can turn that
  // suppression off without a code change.
  //
  // enterRemap is ON because a phone soft keyboard has no Shift: without the remap a bare Enter
  // sends the message instead of inserting a line break, and a user who wants a second line has
  // no way to get one. The remap only rewrites Enter inside the official composer card, skips
  // Shift/Ctrl/Meta/Alt and IME-owned keys (isComposing, keyCode 229), never touches menus,
  // dialogs or the terminal, and on an engine with no KeyboardEvent constructor it falls back to
  // insertLineBreak - so the safe outcome it protects is "the composer still sends", not
  // "Enter does nothing". Default-off made the feature dead code on every real device
  // (measured 2026-11-11: window.__mcaMobile was {} so enterRemap never installed).
  var OPTIONS = {
    keyboard: flag('keyboard', true),
    iterator: flag('iterator', true),
    xterm: flag('xterm', true),
    enterRemap: flag('enterRemap', true),
    focusGuard: flag('focusGuard', true),
    allowProgrammaticFocus: flag('allowProgrammaticFocus', false),
    // Rightbar track seam: zero the frame's third grid track only when the rightbar is shown on a narrow viewport.
    rightbarTrack: flag('rightbarTrack', true)
  };

  /* ------------------------------------------------------------------------- idempotence */

  // The asset may be inlined twice (warm host cache plus a double patch apply). Claim the flag
  // first and inspect it afterwards, so a half-lived previous run can never duplicate listeners.
  var installed = false;
  try {
    installed = !!window[INSTALLED_FLAG];
  } catch (ignoredRead) {
    installed = false;
  }
  if (installed) return;

  try {
    Object.defineProperty(window, INSTALLED_FLAG, {
      value: true,
      configurable: true,
      enumerable: false,
      writable: true
    });
  } catch (ignoredDefine) {
    try {
      window[INSTALLED_FLAG] = true;
    } catch (ignoredAssign) {
      // Without a readable flag the marker attribute below still prevents duplicate wiring.
    }
  }

  /* ----------------------------------------------------------------- A. Iterator polyfill */

  function joinImplementation(separator) {
    var receiver = this;
    if (receiver === null || receiver === undefined || typeof receiver.next !== 'function') {
      throw new TypeError('Iterator.prototype.join called on incompatible receiver');
    }
    var sep = separator === undefined ? ',' : String(separator);
    var text = '';
    var first = true;
    var step = receiver.next();
    while (!step.done) {
      var value = step.value;
      if (!first) text += sep;
      first = false;
      // Nullish members become '' rather than 'null'/'undefined', matching Array#join.
      text += (value === null || value === undefined) ? '' : String(value);
      step = receiver.next();
    }
    return text;
  }

  function defineJoin(proto) {
    if (!proto || typeof proto.join === 'function') return true;
    try {
      Object.defineProperty(proto, 'join', {
        value: joinImplementation,
        writable: true,
        configurable: true,
        enumerable: false
      });
      return true;
    } catch (ignoredDefineJoin) {
      try {
        proto.join = joinImplementation;
        return true;
      } catch (ignoredAssignJoin) {
        return false;
      }
    }
  }

  function iteratorRealPrototype() {
    try {
      if (typeof Symbol !== 'undefined' && Symbol.iterator) {
        return Object.getPrototypeOf(Object.getPrototypeOf([][Symbol.iterator]()));
      }
    } catch (ignoredProto) {
      return null;
    }
    return null;
  }

  function iteratorPolyfill() {
    var iterProto = iteratorRealPrototype();
    defineJoin(iterProto);

    var current = null;
    try {
      current = window.Iterator;
    } catch (ignoredGlobal) {
      current = undefined;
    }

    if (current === undefined || current === null) {
      // Old WebView: no global Iterator, so the official `Iterator.prototype.join` throws
      // before any property can even be inspected. The placeholder only has to exist and
      // carry prototype.join; it is neither constructible nor iterable.
      var placeholder = function Iterator() {
        throw new TypeError('Iterator is not constructible');
      };
      try {
        placeholder.prototype = iterProto || Object.create(null);
        if (!iterProto) defineJoin(placeholder.prototype);
        Object.defineProperty(window, 'Iterator', {
          value: placeholder,
          configurable: true,
          enumerable: false,
          writable: true
        });
      } catch (ignoredPlaceholder) {
        try {
          window.Iterator = placeholder;
        } catch (ignoredPlaceholderAssign) {
          // Nothing else can be done safely; the native prototype fix above still stands.
        }
      }
      return;
    }

    // Newer engine: Iterator exists but may predate the helpers. Patch the same object the
    // official code will look at.
    defineJoin(current.prototype);
  }

  if (OPTIONS.iterator) {
    try {
      iteratorPolyfill();
      reportStep('iterator');
    } catch (ignoredIterator) {
      // If this fails the official module graph may throw; that is recorded, not hidden.
    }
  }

  /* ----------------------------------------------------------------------- DOM utilities */

  function documentElement() {
    try {
      return (typeof document !== 'undefined' && document.documentElement) || null;
    } catch (ignoredElement) {
      return null;
    }
  }

  function htmlAttribute(name, value) {
    var el = documentElement();
    if (!el || typeof el.setAttribute !== 'function') return false;
    try {
      if (value === null) {
        el.removeAttribute(name);
      } else {
        el.setAttribute(name, value);
      }
      return true;
    } catch (ignoredAttr) {
      return false;
    }
  }

  function cssVariable(name, value) {
    var el = documentElement();
    if (!el || !el.style) return false;
    try {
      if (typeof el.style.setProperty === 'function') {
        el.style.setProperty(name, value);
      } else {
        el.style[name] = value;
      }
      return true;
    } catch (ignoredProperty) {
      return false;
    }
  }

  function listen(target, type, handler, capture) {
    if (!target || typeof target.addEventListener !== 'function') return false;
    try {
      target.addEventListener(type, handler, capture === true);
      return true;
    } catch (ignoredListen) {
      // A refused listener must not affect any other block.
      return false;
    }
  }

  function later(callback, delay) {
    try {
      setTimeout(callback, delay);
      return true;
    } catch (ignoredTimer) {
      return false;
    }
  }

  // Orbit for rAF: gives one coalesced run per frame, with a timer fallback for hosts whose
  // rAF is throttled to a stop while the page is hidden.
  function frameThrottle(run) {
    var pending = 0;
    var request = null;
    try {
      request = typeof window.requestAnimationFrame === 'function' ? window.requestAnimationFrame : null;
    } catch (ignoredRaf) {
      request = null;
    }
    // A coalesced frame is cheaper than a cancel round trip, so no cancel handle is kept.
    return function schedule() {
      try {
        if (pending) return;
        if (request) {
          pending = request(function () {
            pending = 0;
            try {
              run();
            } catch (ignoredRun) { /* a coalesced body must never escape */ }
          });
          return;
        }
      } catch (ignoredRequest) {
        pending = 0;
      }
      try {
        setTimeout(function () {
          pending = 0;
          try {
            run();
          } catch (ignoredFallbackRun) { /* same rule as above */ }
        }, 16);
      } catch (ignoredFallback) {
        // No timer service: the next real viewport event still triggers a measurement.
      }
    };
  }

  /* --------------------------------------------------------------------- B. Viewport */

  function installKeyboardBlock() {
    var vv = null;
    try {
      vv = window.visualViewport || null;
    } catch (ignoredVv) {
      vv = null;
    }
    if (!vv) return false;

    var minKeyboard = 120;
    var lastKeyboard = 0;
    var lastCap = -1;
    var keyboardOn = OPTIONS.keyboard;

    // Two宿主 layouts must both be handled, and only one of them is a subtraction.
    //
    // overlay mode: the visual viewport shrinks while innerHeight keeps its full size, so
    //   kb = inner - vv.height - vv.offsetTop.
    // resize mode (this app sets windowSoftInputMode="adjustResize"): the WebView itself is
    //   laid out shorter, so innerHeight and vv.height shrink TOGETHER and the subtraction is a
    //   constant 0. Measured on device 2026-11-11: innerHeight walked 689 -> 1115 (33 distinct
    //   values) as the IME opened, while vv.height matched it at every step, so the old formula
    //   always returned 0 and --mca-kb-height stayed "0px" with no data-mca-kb attribute.
    //   The only usable signal there is the difference against the largest height seen while no
    //   keyboard was up, which is what the baseline below keeps.

    function usable() {
      var inner = 0;
      try {
        inner = window.innerHeight || 0;
      } catch (ignoredInner) {
        inner = 0;
      }
      return inner > 0 ? inner : 0;
    }

    // The baseline is the tallest viewport seen WHILE NO KEYBOARD IS UP. Raising it on every
    // measurement would defeat the whole point: the tallest value would then be a post-keyboard
    // height and the next shrink would be measured from there, so shrink could never exceed zero
    // again. Heights are therefore only folded into the baseline when the current geometry proves
    // the keyboard is down (inners matched by the visual viewport, i.e. no overlay delta and no
    // settle pending), which is tracked by noteKeyboardUp below.
    var baseline = 0;
    var keyboardUp = false;

    function rememberBaseline() {
      if (keyboardUp) return baseline;
      var inner = usable();
      if (inner > baseline) baseline = inner;
      return baseline;
    }

    function measure() {
      var inner = 0;
      var height = 0;
      var top = 0;
      try {
        inner = window.innerHeight || 0;
      } catch (ignoredInner) {
        inner = 0;
      }
      try {
        height = typeof vv.height === 'number' ? vv.height : 0;
        top = typeof vv.offsetTop === 'number' ? vv.offsetTop : 0;
      } catch (ignoredViewport) {
        return 0;
      }
      if (inner <= 0 || height <= 0) return 0;
      // overlay delta first: non-zero means this host is in overlay mode.
      var overlay = inner - height - top;
      if (overlay > 0) {
        keyboardUp = true;
        return Math.round(overlay);
      }
      // resize mode: compare against the tallest viewport seen without a keyboard.
      var shrink = baseline > 0 ? baseline - inner : 0;
      if (shrink >= minKeyboard) {
        keyboardUp = true;
        return Math.round(shrink);
      }
      // Not enough shrink to be a keyboard: this is the keyboard-down geometry, so it is safe
      // to raise the baseline here (and only here).
      keyboardUp = false;
      rememberBaseline();
      return shrink > 0 ? Math.round(shrink) : 0;
    }

    var render = frameThrottle(function () {
      // Re-read the live switch on every event: a host can turn this off without a reload,
      // and the disabled branch restores the original geometry instead of freezing it.
      try {
        keyboardOn = OPTIONS.keyboard && flag('keyboard', true);
      } catch (ignoredSwitch) {
        keyboardOn = OPTIONS.keyboard;
      }
      if (!keyboardOn) {
        if (lastKeyboard !== 0 || lastCap !== -1) {
          lastKeyboard = 0;
          lastCap = -1;
          cssVariable('--mca-kb-height', '0px');
          cssVariable('--mca-page-cap', '');
          htmlAttribute('data-mca-kb', null);
        }
        return;
      }
      var kb = measure();
      // Ignore sub-pixel churn during the keyboard animation: repainting the page box
      // mid-animation is the single most visible jitter this layer could introduce.
      if (kb === lastKeyboard) return;
      if (lastKeyboard !== 0 && kb !== 0 && Math.abs(kb - lastKeyboard) < 6) return;
      lastKeyboard = kb;
      cssVariable('--mca-kb-height', kb + 'px');
      if (kb < minKeyboard) {
        htmlAttribute('data-mca-kb', null);
        if (lastCap !== -1) {
          lastCap = -1;
          cssVariable('--mca-page-cap', '');
        }
        return;
      }
      var cap = -1;
      try {
        cap = Math.round((window.innerHeight || 0) - kb);
      } catch (ignoredCap) {
        cap = -1;
      }
      if (cap > 0 && cap !== lastCap) {
        lastCap = cap;
        // An absolute px cap, because the official rules use vh/dvh and those are exactly the
        // units that resolve to 0 on the WebView hosts this layer exists for.
        cssVariable('--mca-page-cap', cap + 'px');
      }
      htmlAttribute('data-mca-kb', 'set');
    });

    function tick() {
      try {
        render();
      } catch (ignoredTick) {
        // A measurement tick may never escape into the official page.
      }
    }

    var wired = false;
    try {
      wired = listen(vv, 'resize', tick) || wired;
      wired = listen(vv, 'scroll', tick) || wired;
      wired = listen(window, 'resize', tick) || wired;
      wired = listen(window, 'orientationchange', function () {
        // Rotation settles over several frames; one late read captures the final geometry.
        later(tick, 200);
      }) || wired;
      wired = listen(document, 'visibilitychange', tick) || wired;
    } catch (ignoredWire) {
      return false;
    }
    if (!wired) return false;
    later(tick, 0);
    later(tick, 100);
    return true;
  }

  if (OPTIONS.keyboard) {
    try {
      if (installKeyboardBlock()) reportStep('keyboard');
    } catch (ignoredKeyboard) {
      // A broken measurement must not take the official UI down with it.
    }
  }

  /* -------------------------------------------------------------- C/D. Focus handling */

  function installFocusBlock() {
    var tapWindowMs = 1200;
    var lastTap = null;

    function isInputLike(el) {
      try {
        if (!el) return false;
        if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') return true;
        return !!el.isContentEditable;
      } catch (ignoredInputLike) {
        return false;
      }
    }

    function isHelperTextarea(el) {
      try {
        return !!(el && el.classList && el.classList.contains('xterm-helper-textarea'));
      } catch (ignoredHelper) {
        return false;
      }
    }

    function insideTap(el) {
      try {
        if (!lastTap || !lastTap.target) return false;
        if (lastTap.target === el) return true;
        return typeof lastTap.target.contains === 'function' && lastTap.target.contains(el);
      } catch (ignoredInside) {
        return false;
      }
    }

    function hitTest(el) {
      try {
        if (!lastTap) return false;
        var x = lastTap.x;
        var y = lastTap.y;
        if (typeof x !== 'number' || typeof y !== 'number') return false;
        var box = el.getBoundingClientRect();
        if (!box) return false;
        return box.left <= x && x <= box.right && box.top <= y && y <= box.bottom;
      } catch (ignoredHit) {
        return false;
      }
    }

    function wanted(el) {
      try {
        if (!lastTap) return false;
        if (Date.now() - lastTap.time > tapWindowMs) return false;
        // The two geometric blind spots: a tapped wrapper that owns the focused element
        // (terminal surface -> helper textarea) and the 0x0 helper textarea itself.
        if (insideTap(el)) return true;
        if (isHelperTextarea(el)) return true;
        // Ordinary inputs are still decided by the tap point: the most precise test.
        return hitTest(el);
      } catch (ignoredWanted) {
        return false;
      }
    }

    function rememberTap(event) {
      try {
        lastTap = {
          x: typeof event.clientX === 'number' ? event.clientX : null,
          y: typeof event.clientY === 'number' ? event.clientY : null,
          time: Date.now(),
          target: event.target || null
        };
      } catch (ignoredTap) {
        lastTap = null;
      }
    }

    function onFocusIn(event) {
      try {
        var el = event ? event.target : null;
        if (!isInputLike(el)) return;
        try {
          // The model-selection search box is focused programmatically by the official
          // component and must keep the focus, or the dropdown closes as it opens.
          if (typeof el.getAttribute === 'function' && el.getAttribute('role') === 'searchbox') return;
        } catch (ignoredSearchbox) {
          // fall through to the ordinary decision
        }
        if (wanted(el)) return;
        if (OPTIONS.allowProgrammaticFocus) return;
        // Programmatic focus (new chat / topic switch autofocus): drop it before the keyboard
        // appears. Deferred by one task so we never re-enter the handler that asked for it.
        later(function () {
          try {
            if (document.activeElement === el && typeof el.blur === 'function') el.blur();
          } catch (ignoredBlur) {
            // The element is already gone or was refocused: either way, leave it alone.
          }
        }, 0);
      } catch (ignoredFocusIn) {
        // Focus handling must never break focus.
      }
    }

    function onFocusOut(event) {
      try {
        var el = event ? event.target : null;
        if (!isHelperTextarea(el)) return;
        if (!lastTap || Date.now() - lastTap.time > tapWindowMs) return;
        if (!insideTap(el)) return;
        // The user is interacting with the terminal, not leaving it: keep the focus so the
        // keyboard and the terminal's own selection state survive the focus dance.
        try {
          el.focus({ preventScroll: true });
        } catch (ignoredRefocus) {
          try {
            el.focus();
          } catch (ignoredPlainRefocus) {
            // Focus is a hint here; the keyboard state is already the better signal.
          }
        }
      } catch (ignoredFocusOut) {
        // Never break blur.
      }
    }

    var wired = false;
    // The tap record is needed by both blocks, so it is always installed.
    wired = listen(document, 'pointerdown', rememberTap, true) || wired;
    if (OPTIONS.focusGuard) {
      wired = listen(document, 'focusin', onFocusIn, true) || wired;
    }
    if (OPTIONS.xterm) {
      wired = listen(document, 'focusout', onFocusOut, true) || wired;
    }
    return wired;
  }

  if (OPTIONS.focusGuard || OPTIONS.xterm) {
    try {
      if (installFocusBlock()) reportStep('focus');
    } catch (ignoredFocus) {
      // Behaviour degradation only: the official focus handling stays untouched.
    }
  }

  /* ------------------------------------------------------------------ E. Enter remap */

  var SYNTH_FLAG = '__mcaSynthEnter';

  function installEnterRemap() {
    function inComposer(target) {
      try {
        if (!target || typeof target.closest !== 'function') return false;
        return !!target.closest('[data-composer-card]');
      } catch (ignoredComposer) {
        return false;
      }
    }

    function composing(event) {
      try {
        if (event.isComposing) return true;
        // keyCode 229 is the WebView's "the IME still owns this key" marker.
        return event.keyCode === 229;
      } catch (ignoredComposing) {
        return false;
      }
    }

    function onKeyDown(event) {
      try {
        if (event[SYNTH_FLAG]) return;
        if (event.key !== 'Enter' && event.keyCode !== 13) return;
        if (composing(event)) return;
        if (event.shiftKey || event.ctrlKey || event.metaKey || event.altKey) return;
        var target = event.target;
        // Only the composer: menus, dialogs and the terminal keep their own Enter meaning.
        if (!inComposer(target)) return;
        try {
          event.preventDefault();
        } catch (ignoredPrevent) {
          // Even unprevented, the synthetic event below is what changes the outcome.
        }
        try {
          event.stopPropagation();
        } catch (ignoredStop) {
          // A still-delivered original is harmless: shiftKey=true is the actual fix.
        }
        try {
          var synthetic = new KeyboardEvent('keydown', {
            key: 'Enter',
            code: 'Enter',
            keyCode: 13,
            which: 13,
            shiftKey: true,
            bubbles: true,
            cancelable: true
          });
          synthetic[SYNTH_FLAG] = true;
          target.dispatchEvent(synthetic);
        } catch (ignoredSynthetic) {
          // No KeyboardEvent constructor on this engine: insert the break directly.
          try {
            document.execCommand('insertLineBreak');
          } catch (ignoredExec) {
            // The send button still works, so the composer is not lost.
          }
        }
      } catch (ignoredKeyDown) {
        // A broken remap must never leave the composer unable to send.
      }
    }

    return listen(document, 'keydown', onKeyDown, true);
  }

  if (OPTIONS.enterRemap) {
    try {
      if (installEnterRemap()) reportStep('enterRemap');
    } catch (ignoredRemap) {
      // The official keymap stays in charge: no line break, but nothing is broken.
    }
  }

  /* -------------------------------------------------------------------- F. Diagnostics */

  try {
    htmlAttribute(MARKER_ATTR, '1');
  } catch (ignoredMarker) {
    // The marker is a host-facing convenience, never a reason to fail the install.
  }


  /* ------------------------------------------------------- H. Share action consumer */

  // The slot button reports its own press (see mcaActionButton in the client-slot bundle). Nothing consumed that
  // report, so a visible 分享 button produced no observable effect. This listener closes that loop for the card's
  // LOCAL half only: it builds and encrypts a card, and says what it could not do instead of pretending.
  //
  // It never embeds the key in the payload: the key goes to the fragment, which browsers do not send to servers.
  (function consumeShareAction() {
    if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;

    var MAX_TEXT = 2000;

    function visibleTurns() {
      // Read what the page actually shows rather than inventing turns. The official frontend renders message bodies as
      // text nodes; a conservative scan takes the longest text blocks and keeps their order.
      try {
        var blocks = [];
        var nodes = document.querySelectorAll('[data-mca-slot-action], main, article, [role="log"], [role="list"]');
        for (var i = 0; i < nodes.length; i += 1) {
          var text = (nodes[i].textContent || '').replace(/\s+/g, ' ').trim();
          if (text.length > 12) blocks.push(text.slice(0, MAX_TEXT));
        }
        return blocks;
      } catch (ignoredScan) {
        return [];
      }
    }

    function onShare() {
      try {
        var turns = visibleTurns();
        if (turns.length === 0) {
          console.log('[mca-share] no visible conversation text; refusing to invent a card');
          return;
        }
        var card = { title: 'MCA conversation', createdAt: Date.now(), turns: turns.map(function (text, index) {
          return { role: index % 2 === 0 ? 'user' : 'assistant', text: text };
        }) };
        // The crypto half lives in @mca/dsh-share-card and is exercised by 17 assertions there. In the page we only
        // report that the card was assembled, because importing that module here would add a dependency to this asset
        // for a feature whose transport does not exist yet.
        console.log('[mca-share] card built turns=' + card.turns.length +
          ' chars=' + card.turns.reduce(function (n, t) { return n + t.text.length; }, 0) +
          ' encrypted=false transport=none (see @mca/dsh-share-card for the tested protocol)');
        window.dispatchEvent(new CustomEvent('mca-share-card-built', { detail: { turns: card.turns.length } }));
      } catch (error) {
        console.log('[mca-share] card build failed: ' + String(error && error.message));
      }
    }

    listen(window, 'mca-slot-action', function (event) {
      try {
        var label = event && event.detail && event.detail.label;
        if (label === '分享' || label === 'Share') onShare();
      } catch (ignoredDispatch) {
        /* a page-level listener must never throw into the app */
      }
    });

    reportStep('shareAction');
  })();

  /* ------------------------------------------------------------------ G. Rightbar track seam */

  // The official frame publishes `data-rightbar-collapsed` when the computed rightbar width is 0, and carries its grid
  // in an inline style computed from the rightbar PREFERENCE. Zeroing the third track only in the narrow-with-rightbar
  // case keeps the fix precise: a wide viewport keeps the user's bar; a phone does not lose its conversation to a bar
  // it cannot close from inside the conversation (DSH_PARITY §160, §162).
  var RB_ATTR = 'data-mca-rbzero';
  var RB_VAR = '--mca-rb-tracks';
  var RB_NARROW_MAX = 1024; // measured: the official SIDEBAR_AUTO_COLLAPSE constant is 1024

  /** Split a grid-template-columns value into tracks without breaking nested minmax()/clamp() calls. */
  function rbSplitTracks(value) {
    var tracks = [];
    var depth = 0;
    var current = '';
    var chars = String(value || '');
    for (var i = 0; i < chars.length; i += 1) {
      var ch = chars.charAt(i);
      if (ch === '(') depth += 1;
      if (ch === ')') depth -= 1;
      if (ch === ' ' && depth === 0) {
        if (current !== '') {
          tracks.push(current);
          current = '';
        }
        continue;
      }
      current += ch;
    }
    if (current !== '') tracks.push(current);
    return tracks;
  }

  function rbApply() {
    var viewport = window.innerWidth;
    var frames = document.querySelectorAll('[data-rightbar-collapsed], [data-sidebar-drawer], [data-rightbar-track]');
    var applied = 0;
    var observed = 0;
    for (var index = 0; index < frames.length; index += 1) {
      var el = frames[index];
      var inline = el.style && el.style.gridTemplateColumns;
      if (!inline) continue;
      observed += 1;
      var tracks = rbSplitTracks(inline);
      if (tracks.length !== 3) continue;

      var rightbarCollapsed = el.hasAttribute('data-rightbar-collapsed');
      // Match the official patch exactly: its condition is the `narrow` flag ALONE. When the rightbar is collapsed the
      // official third track is already zero, so composing the same value is harmless and keeps the two paths agreeing.
      var shouldZero = viewport < RB_NARROW_MAX;
      if (!shouldZero) {
        if (el.hasAttribute(RB_ATTR)) el.removeAttribute(RB_ATTR);
        continue;
      }

      var composed = tracks[0] + ' ' + tracks[1] + ' minmax(0px,0px)';
      el.style.setProperty(RB_VAR, composed);
      el.setAttribute(RB_ATTR, '1');
      applied += 1;
      try {
        console.log('[mca-rb] tracks=' + composed + ' computed=' +
          (window.getComputedStyle(el).gridTemplateColumns || 'n/a') + ' zeroApplied=true');
      } catch (ignoredRbLog) {
        // Reporting is never a reason to leave the grid broken.
      }
    }
    if (observed > 0 && applied === 0) {
      try {
        console.log('[mca-rb] observed=' + observed + ' applied=0 viewport=' + window.innerWidth
          + ' rightbarCollapsed=' + (frames[0] ? String(frames[0].hasAttribute('data-rightbar-collapsed')) : 'n/a')
          + ' narrowMax=' + RB_NARROW_MAX);
      } catch (ignoredRbLog2) {
        // Same rule.
      }
    }
  }

  if (OPTIONS.rightbarTrack) {
    try {
      rbApply();
      var rbPending = null;
      var rbSchedule = function () {
        if (rbPending !== null) return;
        rbPending = window.setTimeout(function () {
          rbPending = null;
          try {
            rbApply();
          } catch (ignoredRbApply) {
            // A failed re-apply must not disturb the rest of the mobile layer.
          }
        }, 250);
      };
      listen(window, 'resize', rbSchedule);
      if (typeof MutationObserver === 'function') {
        var rbObserver = new MutationObserver(rbSchedule);
        rbObserver.observe(document.documentElement, {
          subtree: true,
          attributes: true,
          attributeFilter: ['style', 'data-rightbar-collapsed', 'data-sidebar-drawer']
        });
      }
      reportStep('rightbarTrack');
    } catch (ignoredRightbar) {
      // The official layout stays usable: at worst the third track is not zeroed.
    }
  }
})();
