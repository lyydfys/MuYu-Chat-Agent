window.__ModuleLoader__.load({
	id: "@mca/dsh-client-slot",
	factory: (require) => {
		var module = { exports: {} };
		var exports = module.exports;
		Object.defineProperty(exports, Symbol.toStringTag, { value: "Module" });
		/**
		 * @mca/dsh-client-slot - the browser-side plugin body.
		 *
		 * This file is the SOURCE. `build.mjs` wraps it into the `__ModuleLoader__.load({ id, factory })` shape the
		 * official loader requires and writes `lib/client.js`.
		 *
		 * Written as CJS on purpose: the loader's factory receives `(require)`, and every official bundle (85 of 85) uses
		 * that form. `require` resolves from the host's `staticModules` table first, which is where `react` lives - so
		 * this plugin gets the SAME React instance the official components use, not a private copy.
		 *
		 * What it does in this first slice, stated precisely so nobody overreads it:
		 *   - reads the contribution table the host published on `window.__MCA_SLOT__` (written by the host-side plugin),
		 *   - registers one React component per declared action into the surface that action names,
		 *   - renders the action's label inside a button, wired through `ctx.slots.register({ name, id, locale, inject })`.
		 *
		 * It does NOT invent contributions, does NOT bypass surface validation, and registers nothing when the table is
		 * absent or malformed - an absent table means the host-side half is not installed, which is a NOT_RUN condition,
		 * not something to paper over with placeholder UI.
		 */

		const TABLE_KEY = '__MCA_SLOT__';

		/** Bounded wait for a contribution table published AFTER the plugins batch loaded (DSH_B_LINE_EVIDENCE). */
		const RETRY_ATTEMPTS = 24;
		const RETRY_INTERVAL_MS = 250;

		/**
		 * Read the host-published table defensively; anything unexpected yields null.
		 *
		 * The shape comes from the host half, NOT from this file's preference. Measured from
		 * `packages/mca-dsh-slot/index.mjs`:
		 *
		 *     discoverContributions() returns { actions: { [surface]: [action] }, strip, panels, packages }
		 *     and that whole object is what gets serialised into `globalThis.__MCA_SLOT__`
		 *
		 * There is no `protocol` field and no `surfaces` field in that payload. My first version required
		 * `protocol === 1` and read `surfaces`, which would have rejected every real host table and registered
		 * nothing - a mismatch I had documented as a defect class and then committed myself. The reader now accepts
		 * exactly what the host produces.
		 */
		function readTable(global) {
		    try {
		        const value = global[TABLE_KEY];
		        if (value === null || typeof value !== 'object') return null;
		        // `actions` is the host's field name; `surfaces` is accepted only as a defensive alias for an older
		        // host build, never as the primary.
		        const actions = value.actions !== null && typeof value.actions === 'object'
		            ? value.actions
		            : (value.surfaces !== null && typeof value.surfaces === 'object' ? value.surfaces : null);
		        if (actions === null) return null;
		        // nativeSlots travels with the table: readTable used to rebuild a three-field copy, so a declared slot was dropped here
        // before anything could see it.
        return { actions, strip: value.strip, panels: value.panels, nativeSlots: value.nativeSlots };
		    } catch (error) {
		        return null;
		    }
		}

		/** Turn the host table into `[surface, actions[]]` pairs, skipping anything that does not look like an action. */
		function surfaceEntries(table) {
		    const out = [];
		    for (const surface of Object.keys(table.actions)) {
		        const actions = table.actions[surface];
		        if (!Array.isArray(actions)) continue;
		        const usable = actions.filter((action) =>
		            action !== null && typeof action === 'object' &&
		            typeof action.id === 'string' && action.id.length > 0 &&
		            typeof action.label === 'string' && action.label.length > 0);
		        if (usable.length > 0) out.push([surface, usable]);
		    }
		    return out;
		}

		/**
		 * Cordis client plugin entry.
		 *
		 * `inject: ["slots"]` is the service name the official packages use - measured across 71 of them. An earlier
		 * version of this file injected the renderer package instead, which is not the same thing: the registration
		 * surface is the `slots` service, owned by `@deepseek-ai/dsh-cordis-client-runner/lib/client.js` (`register`
		 * x116). Injecting the renderer would have expressed a dependency on something this plugin never touches.
		 *
		 * Registration goes through `ctx.slots.inject(surface, fn)` first, exactly as official bundles do:
		 *
		 *     const todoDockEntry = {
		 *       name: "conversation-todo-dock",
		 *       inject: ["slots"],
		 *       apply(ctx) {
		 *         ctx.slots.inject("conversation.input.dock", () =>
		 *           ctx.slots.register({ name: "conversation.input.dock", id: "todo", order: 0, locale: NS }, TodoDock))
		 *       }
		 *     }
		 *
		 * `slots.inject(surface, fn)` runs `fn` when that surface is available. Calling `register` directly, as an earlier
		 * version did, risks registering into a surface that does not exist yet and losing the registration entirely.
		 */
		function apply(ctx) {
		    const table = readTable(typeof window === 'undefined' ? {} : window);
	    installShareAction();
	    registerWallpaperSetting(ctx);
	    installNativeSlotBridge(table);
		    const warned = [];

		    function warn(message) {
		        // Log once per message: a missing table re-evaluated on every mount would spam the console.
		        if (warned.indexOf(message) !== -1) return;
		        warned.push(message);
		        try {
		            if (typeof ctx?.logger?.warn === 'function') ctx.logger.warn('mca-slot: ' + message);
		        } catch (ignored) {
		            /* logging is advisory */
		        }
		    }

		    if (table === null) {
		        // THE PUBLISHER MAY SIMPLY BE LATE - measured, not hypothetical.
		        //
		        // On the served page the plugins batch reads `__MCA_SLOT__` at offset ~1,765 while `mca-mobile` publishes it at
		        // ~39,444, so activation normally runs BEFORE the table exists. `readTable` caches nothing, so waiting briefly
		        // is enough.
		        //
		        // This re-enters `apply(ctx)` rather than duplicating the registration loop: a first pass with `table === null`
		        // registers NOTHING, so a second pass cannot double-register. That keeps the whole change inside this block.
		        //
		        // Bounded on purpose, and identical to the old surrender once the attempts run out: the entry still ACTIVATES
		        // (a bare return would be counted as "did not activate", DSH_PARITY 127), the timer is cleared on dispose, and
		        // an absent publisher therefore leaks nothing.
		        warn('no contribution table on ' + TABLE_KEY + ' yet; waiting up to ' + (RETRY_ATTEMPTS * RETRY_INTERVAL_MS) + 'ms for the publisher');

		        let attempts = 0;
		        let timer = null;
		        let stopped = false;

		        const poll = () => {
		            if (stopped) return;
		            attempts += 1;
		            if (readTable(globalThis) !== null) {
		                // The table arrived: run the real registration path.
		                stopped = true;
		                try {
		                    apply(ctx);
		                } catch (error) {
		                    warn('re-registering after the table arrived failed: ' + String(error?.message ?? error));
		                }
		                return;
		            }
		            if (attempts >= RETRY_ATTEMPTS) {
		                warn('no contribution table on ' + TABLE_KEY + ' after ' + attempts +
		                    ' attempts - the host half is not installed, so nothing is registered');
		                return;
		            }
		            timer = setTimeout(poll, RETRY_INTERVAL_MS);
		        };

		        // A timer may be absent (a minimal loader stub, an older WebView). Activation must never throw because of it:
		        // without a timer the retry simply does not happen, and the behaviour is the old surrender exactly.
		        const canSchedule = typeof setTimeout === 'function';
		        if (canSchedule) {
		            timer = setTimeout(poll, RETRY_INTERVAL_MS);
		        } else {
		            warn('a timer is unavailable, so a late contribution table cannot be picked up');
		        }

		        return function dispose() {
		            stopped = true;
		            if (timer !== null && typeof clearTimeout === 'function') {
		                clearTimeout(timer);
		            }
		            timer = null;
		        };
		    }

		    const entries = surfaceEntries(table);
		    if (entries.length === 0) {
		        warn('contribution table is present but declares no usable action');
		        return function dispose() {};
		    }

		    const slots = ctx.slots;
		    if (slots === null || typeof slots !== 'object') {
		        // Without the slots service there is no registration surface at all. Present it as an activation with a
		        // warning rather than a failed entry.
		        warn('the "slots" service is unavailable, so no contribution can be registered');
		        return function dispose() {};
		    }

		    let order = 0;
		    for (const pair of entries) {
		        const surface = pair[0];
		        const actions = pair[1];
		        for (const action of actions) {
		            const id = 'mca:' + action.id;
		            const options = {
		                name: surface,
		                id,
		                order,
		                locale: 'mcaSlot',
		                inject: () => ({ label: action.label })
		            };
		            order += 1;
		            try {
		                if (typeof slots.inject === 'function') {
		                    // Preferred: only register once the surface exists.
		                    slots.inject(surface, () => slots.register(options, mcaActionButton));
		                } else {
		                    // Defensive: an older registry without `inject`. Registering eagerly is the only option, and is
		                    // reported so a missing surface is visible rather than silent.
		                    warn('slots.inject is unavailable; registering ' + action.id + ' eagerly');
		                    slots.register(options, mcaActionButton);
		                }
		            } catch (error) {
		                // One surface failing must not take the others down; report and continue.
		                warn('registering ' + action.id + ' on ' + surface + ' failed: ' + String(error?.message ?? error));
		            }
		        }
		    }
		}

		/**
		 * The component. Written as a plain function so the renderer's `jsx(Comp, props)` call can consume it; it returns
		 * a React element via `require("react/jsx-runtime").jsx`, which is the same element factory the official
		 * components use.
		 *
		 * The `require` happens INSIDE the component rather than at module scope: the factory's `require` is only valid
		 * while the module is materialising, and hoisting it to the top of `apply` (as an earlier version did) makes it
		 * easy to assume a module-level binding exists when it does not.
		 */
		function mcaActionButton(props) {
		    const jsxRuntime = require('react/jsx-runtime');
		    const label = typeof props?.label === 'string' ? props.label : '';
		    const onClick = function () {
		        try {
		            // No action is executed in this slice: the host-side invoke route is a separate step. Reporting the
		            // click keeps the button honest rather than pretending to run something.
		            if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
		                window.dispatchEvent(new CustomEvent('mca-slot-action', { detail: { label } }));
		            }
		        } catch (ignored) {
		            /* a click handler must never throw into React's tree */
		        }
		    };
		    return jsxRuntime.jsx('button', {
		        type: 'button',
		        'data-mca-slot-action': '1',
		        onClick,
		        children: label
		    });
		}

	/** base64url without padding, matching @mca/dsh-share-card's encoding. */
	function toBase64Url(bytes) {
	    let binary = '';
	    bytes.forEach(function (byte) { binary += String.fromCharCode(byte); });
	    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
	}

	/** AES-GCM seal, mirroring encryptCard: 12-byte IV, 128-bit tag, AAD "mca-share-card:v1". */
	async function encryptShareCard(plain, key) {
	    const iv = globalThis.crypto.getRandomValues(new Uint8Array(12));
	    const aad = new TextEncoder().encode('mca-share-card:v1');
	    const sealed = await globalThis.crypto.subtle.encrypt(
	        { name: 'AES-GCM', iv: iv, additionalData: aad, tagLength: 128 },
	        key,
	        new TextEncoder().encode(plain)
	    );
	    return { v: 1, iv: toBase64Url(iv), data: toBase64Url(new Uint8Array(sealed)) };
	}

	/**
	 * Builds the share link: payload in the query, key in the fragment.
	 *
	 * The fragment is deliberate - browsers do not send it to a server, so the key never leaves the device in a request.
	 */
	async function buildShareLink(plain) {
	    if (typeof globalThis.crypto === 'undefined' || !globalThis.crypto.subtle) {
	        // No silent plaintext fallback: an unencrypted card is a privacy downgrade the user did not ask for.
	        throw new Error('WebCrypto unavailable; refusing to share an unencrypted card');
	    }
	    const key = await globalThis.crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt', 'decrypt']);
	    const rawKey = await globalThis.crypto.subtle.exportKey('raw', key);
	    const keyText = toBase64Url(new Uint8Array(rawKey));
	    const payload = await encryptShareCard(plain, key);
	    const encoded = toBase64Url(new TextEncoder().encode(JSON.stringify(payload)));
	    const base = (typeof location !== 'undefined' && location.origin ? location.origin : '') + '/';
	    return { link: base + '?mca-card=' + encoded + '#mca-key=' + keyText, payload: payload };
	}

	/**
	 * Serialises a share card in the canonical shape written by @mca/dsh-share-card.
	 *
	 * Kept byte-compatible with that package: `{"v":1,"title":…,"createdAt":…,"turns":[{"role":…,"text":…}]}`. A copy lives here
	 * because the browser half cannot import a Node ESM package; `test/slot-feed.test.mjs` compares the two so they cannot drift.
	 */
	function serialiseShareCard(card) {
	    const turns = card.turns.map((turn) =>
	        '{"role":' + JSON.stringify(turn.role) + ',"text":' + JSON.stringify(turn.text) + '}');
	    return '{"v":' + card.v + ',"title":' + JSON.stringify(card.title) +
	        ',"createdAt":' + card.createdAt + ',"turns":[' + turns.join(',') + ']}';
	}

	/**
	 * The visible conversation, as a single turn. Coarse by design; see the module note above.
	 *
	 * Reads the transcript's own scroll container rather than the whole page: the first device run produced a card whose text was
	 * page chrome (工作区, 探索未至之境, 预览版 …). The container is found by shape - the tallest scroll body that is not the sidebar -
	 * and the body is only a fallback for a page that has no transcript yet.
	 */
	function currentConversationText() {
	    if (typeof document === 'undefined') return '';
	    let best = null;
	    let bestArea = 0;
	    try {
	        document.querySelectorAll('[class]').forEach(function (el) {
	            const name = String(el.className || '');
	            if (!/scroll/i.test(name)) return;
	            const rect = el.getBoundingClientRect();
	            if (rect.width < 200 || rect.height < 100) return;
	            const area = rect.width * rect.height;
	            if (area > bestArea) { bestArea = area; best = el; }
	        });
	    } catch (ignoredScan) { /* a missing container is not fatal */ }
	    const source = best || document.body;
	    if (!source) return '';
	    const text = String(source.innerText || '');
	    // Bound the payload: a share card is a snippet, not a session export.
	    return text.slice(-4000).trim();
	}

	/**
	 * Builds and presents a share card when the share action is clicked.
	 *
	 * `mca-slot-action` is dispatched by the dock button itself (it carries `data-mca-slot-action`). Nothing else handles it, so
	 * without this listener the button is decoration.
	 */

	/**
	 * Registers the wallpaper control into the official settings panel.
	 *
	 * `settings.general.item` is a documented settings slot, so the entry appears beside language and font size instead of in a
	 * separate UI we would have to maintain. Cycling writes through `window.__mcaSetWallpaper`, owned by the mobile seam.
	 */
	function registerWallpaperSetting(ctx) {
	    const slots = ctx?.slots;
	    if (!slots || typeof slots.inject !== 'function') return;
	    // Only when the seam that implements wallpaper is actually present: contributing a settings row that does nothing would be
	    // inventing UI, and the slot bundle must register exactly what the environment can honour.
	    if (typeof globalThis.__mcaSetWallpaper !== 'function') return;
	    const presets = Array.isArray(globalThis.__mcaWallpaperPresets) ? globalThis.__mcaWallpaperPresets : ['none'];
	    const labels = { none: '无壁纸', aurora: '极光', dusk: '暮色', paper: '纸感' };
	    const component = function wallpaperRow() {
	        const jsxRuntime = require('react/jsx-runtime');
	        const [current, setCurrent] = require('react').useState(
	            (typeof globalThis.__mcaWallpaper === 'string' ? globalThis.__mcaWallpaper : 'none'));
	        const next = function () {
	            const index = presets.indexOf(current);
	            const chosen = presets[(index + 1) % presets.length];
	            try {
	                if (typeof globalThis.__mcaSetWallpaper === 'function') globalThis.__mcaSetWallpaper(chosen);
	            } catch (ignoredSet) { /* the row must stay usable even if the seam is absent */ }
	            setCurrent(chosen);
	        };
	        return jsxRuntime.jsx('button', {
	            type: 'button',
	            'data-mca-setting': 'wallpaper',
	            onClick: next,
	            children: '壁纸：' + (labels[current] || current)
	        });
	    };
	    try {
	        slots.inject('settings.general.item', () => slots.register({
	            name: 'settings.general.item',
	            id: 'mca-wallpaper',
	            order: 900
	        }, component));
	    } catch (error) {
	        warn('registering the wallpaper setting failed: ' + String(error?.message ?? error));
	    }
	}

	/* Native slot bridge (M09).
	 *
	 * The official kernel has no native-slot concept, so both halves implement the contract in _shared/native-slot.mjs. The rules are
	 * inlined here because this bundle is copied into the profile as ONE file - a cross-package import would resolve to nothing there,
	 * which is exactly how the accessibility package unmounted and lost twelve tools. `test/native-slot-parity.test.mjs` keeps the two
	 * copies agreeing.
	 */
	var NATIVE_SLOT_VERSION = 1;
	var NATIVE_SLOT_LIMITS = { maxSlots: 16, maxIdChars: 64, maxTitleChars: 64, maxPayloadBytes: 8192 };
	var NATIVE_SLOT_ID = /^[a-z][a-z0-9-]*$/;

	/** Module-scope logger: `warn` belongs to apply() and is not visible here. */
	function nativeSlotWarn(message) {
	    try {
	        if (typeof console !== 'undefined' && console.warn) console.warn('[mca-native-slot] ' + message);
	    } catch (ignoredWarn) { /* logging is optional */ }
	}

	function nativeSlotFail(code, detail) {
	    var error = new Error(code + (detail ? ': ' + detail : ''));
	    error.code = code;
	    return error;
	}

	function normaliseNativeSlot(input) {
	    if (input === null || typeof input !== 'object') throw nativeSlotFail('SLOT_SHAPE', 'not an object');
	    var id = typeof input.id === 'string' ? input.id.trim() : '';
	    if (!NATIVE_SLOT_ID.test(id)) throw nativeSlotFail('SLOT_ID', JSON.stringify(id).slice(0, 80));
	    if (id.length > NATIVE_SLOT_LIMITS.maxIdChars) throw nativeSlotFail('SLOT_ID_TOO_LONG', String(id.length));
	    var title = typeof input.title === 'string' ? input.title.trim() : '';
	    if (title.length === 0) throw nativeSlotFail('SLOT_TITLE', 'empty');
	    if (title.length > NATIVE_SLOT_LIMITS.maxTitleChars) throw nativeSlotFail('SLOT_TITLE_TOO_LONG', String(title.length));
	    var surface = typeof input.surface === 'string' ? input.surface.trim() : '';
	    if (surface.length === 0) throw nativeSlotFail('SLOT_SURFACE', 'empty');
	    var order = Number.isInteger(input.order) ? input.order : 0;
	    return { v: NATIVE_SLOT_VERSION, id: id, title: title, surface: surface, order: order };
	}

	function normaliseNativeSlots(input) {
	    if (!Array.isArray(input)) throw nativeSlotFail('SLOTS_SHAPE', 'not an array');
	    if (input.length > NATIVE_SLOT_LIMITS.maxSlots) throw nativeSlotFail('SLOTS_TOO_MANY', String(input.length));
	    var seen = {};
	    var slots = [];
	    for (var i = 0; i < input.length; i += 1) {
	        var slot = normaliseNativeSlot(input[i]);
	        if (seen[slot.id]) throw nativeSlotFail('SLOT_DUPLICATE', slot.id);
	        seen[slot.id] = true;
	        slots.push(slot);
	    }
	    slots.sort(function (a, b) { return (a.order - b.order) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0); });
	    return slots;
	}

	function serialiseNativeSlots(slots) {
	    var canonical = normaliseNativeSlots(slots);
	    return JSON.stringify({
	        v: NATIVE_SLOT_VERSION,
	        slots: canonical.map(function (slot) {
	            return { id: slot.id, title: slot.title, surface: slot.surface, order: slot.order };
	        })
	    });
	}

	function normaliseNativeCallback(input) {
	    if (input === null || typeof input !== 'object') throw nativeSlotFail('CALLBACK_SHAPE', 'not an object');
	    var id = typeof input.id === 'string' ? input.id.trim() : '';
	    if (!NATIVE_SLOT_ID.test(id)) throw nativeSlotFail('CALLBACK_ID', JSON.stringify(id).slice(0, 80));
	    var action = typeof input.action === 'string' ? input.action.trim() : '';
	    if (action !== 'activate') throw nativeSlotFail('CALLBACK_ACTION', action.slice(0, 32) || 'empty');
	    var payload = null;
	    if (input.payload !== undefined) {
	        if (input.payload === null || typeof input.payload !== 'object') throw nativeSlotFail('CALLBACK_PAYLOAD', 'not an object');
	        var encoded = JSON.stringify(input.payload);
	        if (encoded.length > NATIVE_SLOT_LIMITS.maxPayloadBytes) throw nativeSlotFail('CALLBACK_PAYLOAD_TOO_LARGE', String(encoded.length));
	        payload = input.payload;
	    }
	    return { v: NATIVE_SLOT_VERSION, id: id, action: action, payload: payload };
	}

	/**
	 * Publishes the declared native slots and installs the callback listener. Idempotent and never fatal: a broken declaration must not
	 * take the slot bundle down with it, so failures are reported once through console.warn.
	 */
	function installNativeSlotBridge(table) {
	    if (typeof window === 'undefined') return;
	    try {
	        var declared = table && table.nativeSlots;
	        if (Array.isArray(declared) && declared.length > 0) {
	            var canonical = normaliseNativeSlots(declared);
	            window.__MCA_NATIVE_SLOTS__ = { v: NATIVE_SLOT_VERSION, slots: canonical };
	            var serialised = serialiseNativeSlots(canonical);
	            try {
	                window.dispatchEvent(new CustomEvent('mca-native-slots', { detail: { serialised: serialised } }));
	            } catch (ignoredDispatch) { /* no listener is not an error */ }
	        }
	    } catch (error) {
	        nativeSlotWarn('declarations rejected: ' + String(error && error.message));
	    }

	    if (window.__mcaNativeSlotBridge === true) return;
	    // A host page (or a test harness) may expose a window without event plumbing; the bridge is optional by design.
	    if (typeof window.addEventListener !== 'function') return;
	    window.__mcaNativeSlotBridge = true;
	    window.addEventListener('mca-native-slot-callback', function (event) {
	        var raw = event && event.detail ? event.detail : null;
	        var accepted;
	        try {
	            accepted = normaliseNativeCallback(raw);
	        } catch (error) {
	            nativeSlotWarn('callback rejected: ' + String(error && error.message));
	            return;
	        }
	        try {
	            window.dispatchEvent(new CustomEvent('mca-native-slot-activate', { detail: accepted }));
	        } catch (ignoredActivate) { /* a listener must never break the bridge */ }
	    });
	}

	function installShareAction() {
	    if (typeof window === 'undefined' || typeof window.addEventListener !== 'function') return;
	    if (window.__mcaShareActionInstalled === true) return;
	    window.__mcaShareActionInstalled = true;
	    window.addEventListener('mca-slot-action', function (event) {
	        const label = event && event.detail ? event.detail.label : '';
	        if (label !== '分享') return;
	        try {
	            const body = currentConversationText();
	            if (body.length === 0) return;
	            const card = serialiseShareCard({
	                v: 1,
	                title: 'MCA 对话分享',
	                createdAt: Date.now(),
	                turns: [{ role: 'user', text: body }]
	            });
	            buildShareLink(card).then(function (result) {
	                window.__mcaLastShareLink = result.link;
	                try {
	                    if (typeof navigator !== 'undefined' && navigator.clipboard) navigator.clipboard.writeText(result.link);
	                } catch (ignoredClipboard) { /* clipboard needs a gesture; the link stays on the window */ }
	                window.dispatchEvent(new CustomEvent('mca-share-card', { detail: { link: result.link } }));
	            }).catch(function (error) {
	                try {
	                    if (typeof console !== 'undefined') console.warn('[mca-slot] share link failed: ' + String(error && error.message));
	                } catch (ignoredLog2) { /* logging is advisory */ }
	            });
	        } catch (error) {
	            try {
	                if (typeof console !== 'undefined') console.warn('[mca-slot] share card failed: ' + String(error && error.message));
	            } catch (ignoredLog) { /* logging is advisory */ }
	        }
	    });
	}

		exports.apply = apply;
		// The service the official packages inject for slot registration - `inject: ["slots"]`, measured across 71 of them.
		exports.inject = ['slots'];
		return module.exports;
	}
});
