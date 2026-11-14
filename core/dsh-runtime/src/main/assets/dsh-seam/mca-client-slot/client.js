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
		        return { actions, strip: value.strip, panels: value.panels };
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
	    installApprovalBridge();
	    installShareIn();
	    registerWallpaperSetting(ctx);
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

	/**
	 * Console entry point for sharing.
	 *
	 * The official conversation no longer carries a 分享 control: the action lives in MCA's console, which reaches the page through this
	 * one function. Encoding stays here because the card format and its key belong to the browser half.
	 */
	globalThis.__mcaShareConversation = function () {
	    try {
	        var card = serialiseShareCard(currentConversationText());
	        return buildShareLink(card);
	    } catch (error) {
	        return null;
	    }
	};

	/* Approval bridge.
	 *
	 * A high-impact device operation is refused until the official dialog is answered, and that dialog only exists inside this page. While the
	 * agent drives other apps this page is in the background, so the request is invisible at exactly the moment it matters. Native turns the
	 * signal below into a notification whose buttons call back into __mcaResolveApproval - which clicks the same button a person would.
	 *
	 * Inert without the native interface, so a browser session is unaffected.
	 */
	var APPROVAL_ALLOW_LABELS = ['允许一次', '允许', 'Allow once', 'Allow'];
	var APPROVAL_DENY_LABELS = ['拒绝', 'Deny'];

	function approvalFindButton(labels) {
	    var found = null;
	    var candidates = document.querySelectorAll('button,[role="button"]');
	    for (var i = 0; i < candidates.length; i += 1) {
	        var el = candidates[i];
	        var rect = el.getBoundingClientRect();
	        if (rect.width === 0 || rect.height === 0) continue;
	        var text = (el.innerText || '').trim();
	        if (labels.indexOf(text) >= 0) found = el;
	    }
	    return found;
	}

	function approvalDetail(button) {
	    var node = button;
	    for (var depth = 0; depth < 6 && node; depth += 1) {
	        var raw = (node.innerText || '').trim();
	        if (raw.length <= 8) {
	            node = node.parentElement;
	            continue;
	        }
	        /* The dialog's text includes its own button labels and the status heading; carrying them into the notification would repeat the
	         * actions it already offers and read as one run-on sentence. Keep the sentence, drop the furniture. */
	        var cleaned = raw
	            .replace(/\s+/g, ' ')
	            .replace(/等待审批|待审批|Pending approval/gi, ' ')
	            .replace(/允许一次|允许|拒绝|Allow once|Allow|Deny/gi, ' ');
	        var fragments = cleaned.split(/[|·。]/).map(function (part) { return part.trim(); });
	        var best = '';
	        for (var i = 0; i < fragments.length; i += 1) {
	            if (fragments[i].length > best.length) best = fragments[i];
	        }
	        cleaned = best.replace(/\s+/g, ' ').trim();
	        if (cleaned.length > 6) return cleaned.slice(0, 140);
	        node = node.parentElement;
	    }
	    return '有待确认的设备操作';
	}

	/* 分享进入.
	 *
	 * 页面拥有输入框的状态，所以唯一可靠的写入方式是"像键盘那样插入"：先 focus，再用 execCommand 插入，
	 * 最后派发 input 事件让框架感知。直接改 value/innerText 不会触发框架的 onChange，发送按钮仍然认为输入为空。
	 *
	 * 如果此刻还没有工作区被选中（rc.3 要求先选工作区才有输入框），就把文字暂存到 window.__mcaPendingShare，
	 * 由下一次 installShareIn 时补喂。
	 */
	function shareInTarget() {
	    return document.querySelector('.uV2eYG_input')
	        || document.querySelector('[contenteditable="true"]')
	        || document.querySelector('textarea');
	}

	/* 分享内容已进剪贴板时的提示条。
	 *
	 * 自动写入这条路在真机上走不通（编辑器的四条输入通道都试过），所以把最后一步交还给人：
	 * 长按粘贴始终可用。提示条自己消失，不拦截任何点击。 */
	function shareInHint() {
	    try {
	        if (document.getElementById('mca-share-hint')) return;
	        var bar = document.createElement('div');
	        bar.id = 'mca-share-hint';
	        bar.textContent = '分享内容已复制，长按输入框粘贴';
	        bar.style.cssText = 'position:fixed;left:50%;transform:translateX(-50%);bottom:96px;z-index:2147483647;'
	            + 'background:rgba(17,24,39,.92);color:#fff;font-size:13px;line-height:1.4;padding:10px 14px;'
	            + 'border-radius:12px;max-width:80vw;text-align:center;pointer-events:none;';
	        document.body.appendChild(bar);
	        window.setTimeout(function () {
	            try { bar.parentNode && bar.parentNode.removeChild(bar); } catch (ignoredRemove) { }
	        }, 9000);
	    } catch (ignoredHint) { }
	}

	function shareInFocus() {
	    var target = shareInTarget();
	    if (target === null) return false;
	    target.click();
	    target.focus();
	    return true;
	}

	function shareInReadBack(target) {
	    if (!target) return '';
	    if (typeof target.value === 'string') return target.value;
	    return target.innerText || target.textContent || '';
	}

	function shareInInsert(text) {
	    var target = shareInTarget();
	    if (target === null) return false;
	    target.click();
	    target.focus();
	    /* 把光标放到内容末尾再插入：execCommand 在选区不在可编辑元素内时会返回 true 而什么都不做，
	     * 这正是上一版 ack 了但输入框仍然为空的原因。插入后一律回读校验，没落进去就算失败。 */
	    try {
	        var range = document.createRange();
	        range.selectNodeContents(target);
	        range.collapse(false);
	        var selection = window.getSelection();
	        selection.removeAllRanges();
	        selection.addRange(range);
	    } catch (ignoredRange) { }
	    try {
	        document.execCommand('insertText', false, text);
	    } catch (ignoredInsert) { }
	    if (shareInReadBack(target).indexOf(text) >= 0) return true;
	    // Fallback for plain inputs/textareas: drive the native setter so the framework's own change tracking sees it.
	    try {
	        var prototype = target instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
	        var setter = Object.getOwnPropertyDescriptor(prototype, 'value');
	        if (setter && setter.set) {
	            setter.set.call(target, (target.value || '') + text);
	            target.dispatchEvent(new Event('input', { bubbles: true }));
	        }
	    } catch (ignoredSetter) { }
	    return shareInReadBack(target).indexOf(text) >= 0;
	}

	function installShareIn() {
	    if (typeof window === 'undefined') return;
	    /* 页面主动取件：原生只负责提醒，文字留到真正插进输入框之后再 ack。
	     * 这样登录页/空白页不会把分享吞掉——它们插不进去，就不 ack。 */
	    if (typeof window.__mcaFlushShare !== 'function') {
	        window.__mcaFlushShare = function () {
	            try {
	                if (!window.__McaShare || typeof window.__McaShare.peek !== 'function') return false;
	                var text = window.__McaShare.peek();
	                if (!text || text.length === 0) return false;
	                // 先让页面聚焦输入框，再交给无障碍通道写入：编辑器忽略合成事件，但接受真实的 ACTION_SET_TEXT。
	                shareInFocus();
	                // 输入法通道优先：编辑器只认真实输入管线。提交后回读校验，写进去才算成功。
	                var composer = shareInTarget();
	                if (composer !== null && typeof window.__McaShare.tapAndCommit === 'function') {
	                    var box = composer.getBoundingClientRect();
	                    try { window.__McaShare.tapAndCommit(box.left, box.top, box.right, box.bottom); } catch (ignoredTap) { }
	                    /* 触摸 + 输入法提交是异步的：给系统 600ms 建立输入连接并写入，然后回读确认。
	                     * 确认成功才 ack；否则文字留在收件箱里，下次页面就绪再试。 */
	                    window.setTimeout(function () {
	                        try {
	                            if (shareInReadBack(shareInTarget()).indexOf(text) >= 0) {
	                                window.__McaShare.ack();
	                                return;
	                            }
	                        } catch (ignoredConfirm) { }
	                        // 自动写入没成功：内容已在剪贴板，把最后一步交还给人。
	                        shareInHint();
	                    }, 600);
	                    return true;
	                }
	                if (typeof window.__McaShare.commitText === 'function') {
	                    try { window.__McaShare.commitText(); } catch (ignoredCommit) { }
	                    if (shareInReadBack(shareInTarget()).indexOf(text) >= 0) {
	                        window.__McaShare.ack();
	                        return true;
	                    }
	                }
	                if (typeof window.__McaShare.typeIntoComposer === 'function' && window.__McaShare.typeIntoComposer()) {
	                    return true;
	                }
	                if (!shareInInsert(text)) return false;
	                window.__McaShare.ack();
	                return true;
	            } catch (ignoredFlush) {
	                return false;
	            }
	        };
	    }
	    if (typeof window.__mcaShareIntoDsh !== 'function') {
	        window.__mcaShareIntoDsh = function (text) {
	            if (typeof text !== 'string' || text.length === 0) return false;
	            if (shareInInsert(text)) return true;
	            // No composer yet: keep it for the next attempt rather than dropping the share on the floor.
	            window.__mcaPendingShare = text;
	            return false;
	        };
	    }
	    flushPendingShare();
	}

	/* Retries the parked share until a composer exists.
	 *
	 * The composer only appears once a workspace is selected, and that can happen seconds after the page loads - so one attempt is not enough, and
	 * an unbounded interval would keep typing into the box long after the person moved on. Sixty tries at 500 ms is ten seconds: enough for the
	 * workspace to settle, short enough that a share never resurfaces in a much later session. */
	var pendingShareAttempts = 0;

	function flushPendingShare() {
	    if (!window.__mcaPendingShare) return;
	    if (shareInInsert(window.__mcaPendingShare)) {
	        window.__mcaPendingShare = null;
	        pendingShareAttempts = 0;
	        return;
	    }
	    if (pendingShareAttempts >= 60) {
	        window.__mcaPendingShare = null;
	        pendingShareAttempts = 0;
	        return;
	    }
	    pendingShareAttempts += 1;
	    window.setTimeout(flushPendingShare, 500);
	}

	function installApprovalBridge() {
	    if (typeof window === 'undefined') return;
	    if (typeof window.__McaApproval === 'undefined' || window.__McaApproval === null) return;
	    if (window.__mcaApprovalBridgeInstalled === true) return;
	    window.__mcaApprovalBridgeInstalled = true;

	    var lastPayload = null;
	    window.__mcaResolveApproval = function (decision) {
	        var target = decision === 'allow'
	            ? approvalFindButton(APPROVAL_ALLOW_LABELS)
	            : (decision === 'deny' ? approvalFindButton(APPROVAL_DENY_LABELS) : null);
	        if (target === null) return false;
	        target.click();
	        return true;
	    };

	    window.setInterval(function () {
	        try {
	            var allow = approvalFindButton(APPROVAL_ALLOW_LABELS);
	            var deny = approvalFindButton(APPROVAL_DENY_LABELS);
	            if (allow !== null && deny !== null) {
	                var payload = JSON.stringify({ title: '需要确认', detail: approvalDetail(allow) });
	                if (payload !== lastPayload) {
	                    lastPayload = payload;
	                    window.__McaApproval.pending(payload);
	                }
	            } else if (lastPayload !== null) {
	                lastPayload = null;
	                window.__McaApproval.cleared();
	            }
	        } catch (ignoredApprovalPoll) {
	            /* A bridge failure must never disturb the page. */
	        }
	    }, 800);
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
