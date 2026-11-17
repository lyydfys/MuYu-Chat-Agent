package com.muyuchat.feature.dsh.workspace.web

import android.content.Context
import android.content.res.Configuration
import android.webkit.WebView

/**
 * The console's visual treatment: a token layer plus a restrained set of structural rules.
 *
 * What this can and cannot reach, measured before it was written:
 *
 * - The official frontend exposes **ten** `--dsh-*` custom properties and no `data-theme` / `prefers-color-scheme` switch, so a redesign cannot be
 *   expressed as token overrides alone.
 * - Its components are CSS Modules with hashed class names. Targeting those would look right today and silently hit the wrong element after any
 *   dependency bump, so this layer never names one.
 *
 * Therefore it styles what is legitimately ours to style: the page canvas, the type stack, form controls, code blocks, rules, scrollbars, selection and
 * focus rings - the surfaces that make a console feel considered - and it does so under `html[data-mca-theme]`, so the whole layer is inert on a page
 * the host has not marked. No `!important`: if an official rule is more specific, the official rule wins.
 *
 * Two palettes, chosen by the host from the system's dark/light setting:
 *
 * - **ink**  - near-black canvas, jade accent, hairline borders.
 * - **paper** - warm off-white canvas, deep jade accent, ink text.
 */
internal object DshConsoleTheme {

    /** The attribute the stylesheet keys on; also the host's switch to turn the layer off. */
    const val THEME_ATTRIBUTE = "data-mca-theme"

    const val STYLE_ID = "mca-console-theme"

    enum class Scheme(val attribute: String) {
        INK("ink"),
        PAPER("paper")
    }

    fun schemeFor(configuration: Configuration): Scheme =
        if (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
            Scheme.INK
        } else {
            Scheme.PAPER
        }

    fun apply(webView: WebView?, scheme: Scheme) {
        val target = webView ?: return
        // The callback is the only honest evidence that the layer landed: a document where the official rules still win reports the
        // official background here, which is exactly what a device check needs to distinguish from "the stylesheet was injected".
        runCatching {
            target.evaluateJavascript(scriptFor(scheme)) { result ->
                android.util.Log.i(
                    "McaTheme",
                    "applied " + scheme.attribute + " probe=" + (result ?: "null")
                )
            }
        }
    }

    /** What the page reports back: the body's computed background, so a mismatch is visible in one line. */
    val PROBE_SCRIPT = """
        (function () {
          try {
            var s = getComputedStyle(document.body);
            return JSON.stringify({
              attr: document.documentElement.getAttribute('data-mca-theme'),
              background: s.backgroundColor,
              color: s.color,
              font: s.fontFamily ? s.fontFamily.split(',')[0] : null,
              styleBytes: (document.getElementById('mca-console-theme') || {}).textContent ?
                          document.getElementById('mca-console-theme').textContent.length : 0
            });
          } catch (e) { return 'probe-failed'; }
        })();
    """.trimIndent()

    /** The script that installs (or updates) the layer. Pure, so the JVM test can inspect it. */
    fun scriptFor(scheme: Scheme): String = """
        (function () {
          try {
            var root = document.documentElement;
            if (!root) return;
            root.setAttribute('$THEME_ATTRIBUTE', '${scheme.attribute}');
            var style = document.getElementById('$STYLE_ID');
            if (!style) {
              style = document.createElement('style');
              style.id = '$STYLE_ID';
              (document.head || root).appendChild(style);
            }
            if (style.textContent !== __CSS__) style.textContent = __CSS__;
            // The console writes these on the same element as an inline style, which a stylesheet rule cannot beat.
            root.style.setProperty('--dsh-hairline-width', '0.5px');
            root.style.setProperty('--dsw-radius-sm', '9px');
            return __PROBE__;
          } catch (e) { return 'theme-failed'; }
        })();
    """.trimIndent()
        .replace("__CSS__", cssLiteral())
        .replace("__PROBE__", PROBE_SCRIPT)

    /**
     * The stylesheet as a JS string literal.
     *
     * Encoded as JSON so quotes, newlines and non-ASCII text survive: the CSS is spliced into a script the WebView evaluates, and a hand-built literal
     * would need escaping that is easy to get wrong once.
     */
    private fun cssLiteral(): String {
        val out = StringBuilder("\"")
        for (ch in css()) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> Unit
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) out.append("\\u%04x".format(ch.code)) else out.append(ch)
            }
        }
        return out.append('"').toString()
    }

    /** Exposed for the JVM test: the stylesheet must stay balanced and free of `!important`. */
    fun css(): String = CSS

    private val CSS = """
        /* MCA console theme - token layer. Inert unless html[data-mca-theme] is set. */

        html[data-mca-theme="ink"] {
          color-scheme: dark;
          --mca-canvas: #0b0d10;
          --mca-surface: #12151a;
          --mca-surface-raised: #171b21;
          --mca-hairline: rgba(255, 255, 255, 0.08);
          --mca-hairline-strong: rgba(255, 255, 255, 0.14);
          --mca-ink: #e9ecef;
          --mca-ink-muted: #9aa3ae;
          --mca-ink-faint: #6b7480;
          --mca-accent: #35d6a4;
          --mca-accent-ink: #05231a;
          --mca-accent-soft: rgba(53, 214, 164, 0.18);
          --mca-danger: #ff6b6b;
          --mca-ring: rgba(53, 214, 164, 0.55);
          --mca-shadow-1: 0 1px 2px rgba(0, 0, 0, 0.5);
          --mca-shadow-2: 0 8px 28px rgba(0, 0, 0, 0.55);
          --mca-canvas-depth: radial-gradient(1200px 600px at 50% -10%, #131a22 0%, #0b0d10 62%);
        }

        html[data-mca-theme="paper"] {
          color-scheme: light;
          --mca-canvas: #f7f5f2;
          --mca-surface: #ffffff;
          --mca-surface-raised: #ffffff;
          --mca-hairline: rgba(20, 22, 26, 0.09);
          --mca-hairline-strong: rgba(20, 22, 26, 0.16);
          --mca-ink: #14161a;
          --mca-ink-muted: #5c6470;
          --mca-ink-faint: #8b93a1;
          --mca-accent: #0e7c66;
          --mca-accent-ink: #ffffff;
          --mca-accent-soft: rgba(14, 124, 102, 0.12);
          --mca-danger: #c0392b;
          --mca-ring: rgba(14, 124, 102, 0.45);
          --mca-shadow-1: 0 1px 2px rgba(20, 22, 26, 0.06);
          --mca-shadow-2: 0 10px 30px rgba(20, 22, 26, 0.10);
          --mca-canvas-depth: radial-gradient(1200px 600px at 50% -10%, #ffffff 0%, #f7f5f2 62%);
        }

        /* Shared scale: radius, motion and type live here so both palettes agree. */
        html[data-mca-theme] {
          --mca-radius-card: 16px;
          --mca-radius-control: 11px;
          --mca-radius-pill: 999px;
          --mca-font: -apple-system, BlinkMacSystemFont, "HarmonyOS Sans SC", "MiSans", "PingFang SC",
                      "Noto Sans SC", system-ui, sans-serif;
          --mca-font-mono: "JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, monospace;
          --mca-ease: cubic-bezier(0.2, 0.8, 0.2, 1);
          --mca-fast: 140ms;
          --mca-slow: 240ms;
        }

        /* ------------------------------------------------------------------------------------
         * Official design tokens, reset deliberately.
         *
         * These 30 properties are what the console actually styles itself with (measured on the device). Setting them here changes radii, type, motion
         * and hairlines across every official component at once - the one lever that reaches the whole UI without naming a single hashed class.
         * ---------------------------------------------------------------------------------- */

        html[data-mca-theme] {
          /* Radii: one notch tighter than the official ramp, which reads calmer on a large screen. */
          --dsw-radius-xs: 6px;
          --dsw-radius-sm: 9px;
          --dsw-radius-md: 13px;
          --dsw-radius-lg: 17px;
          --dsw-radius-xl: 22px;
          --dsw-radius-panel: 26px;
          --dsw-corner-shape: superellipse(1.6);

          /* Motion: shorter and softer than the official 0.1/0.2/0.3s ease. */
          --ds-ease-in-out: cubic-bezier(0.2, 0.8, 0.2, 1);
          --ds-transition-duration-fast: 110ms;
          --ds-transition-duration: 180ms;
          --ds-transition-duration-slow: 260ms;

          /* Type: a stack that actually resolves on Android, instead of the web default. */
          --dsw-font-family: var(--mca-font);
          --dsh-font-family-text-default: var(--mca-font);
          --ds-font-family-code: var(--mca-font-mono);
          --dsh-font-family-code-default: var(--mca-font-mono);

          /* A hairline that survives a 2.75x density screen: 0.36px renders as a broken line. */
          --dsh-hairline-width: 0.5px;
          --dsw-focus-ring-width: 2px;
        }

        /* The navigation rail is the first column inside the console frame. Structural, not a hashed class. */
        html[data-mca-theme] #root > div > div > div:first-child {
          background-color: var(--mca-surface);
        }

        /* rail surface: the nav drawn inside the column paints its own background and covered the column colour. */
        html[data-mca-theme] #root > div > div > div:first-child > div,
        html[data-mca-theme] #root > div > div > div:first-child > div > div {
          background-color: var(--mca-surface);
          color: var(--mca-ink-muted);
        }

        /* The centre column and its panel: transparent today, but a light-mode panel can paint white behind the content. */
        html[data-mca-theme] #root > div > div > div:nth-child(2),
        html[data-mca-theme] #root > div > div > div:nth-child(2) > div {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        /* The content surface: measured on the device as <hashed>_root painting rgb(21,21,23) over the main panel, which is what a conversation actually
         * sits on. Reached by structural path (seven levels under #root) so no hashed class is named; if the official layout inserts a wrapper this rule
         * simply stops matching, and the panel colour underneath takes over again. */
        /* The content surface, at the depths measured plus one either side (see the note above). A wrapper inserted by a release keeps the canvas visible
         * instead of silently reverting to the official fill. A selector that matches nothing costs nothing. */
        html[data-mca-theme] #root > div:nth-child(1) > div:nth-child(1) > div:nth-child(2) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        html[data-mca-theme] #root > div:nth-child(1) > div:nth-child(1) > div:nth-child(2) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        html[data-mca-theme] #root > div:nth-child(1) > div:nth-child(1) > div:nth-child(2) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) > div:nth-child(1) {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        /* Canvas and type. Element selectors only: no hashed class is ever named. */
        html[data-mca-theme],
        /* The console paints through a container inside #root, not through body: measured on the tablet as
         * div#root (transparent) > div.<hashed frame> (rgb(255,255,255)) filling the viewport. #root is a stable id, so the
         * structural selector reaches the painting layer without naming a hashed class. */
        html[data-mca-theme] #root,
        html[data-mca-theme] #root > div,
        html[data-mca-theme] #root > div > div {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        html[data-mca-theme] body {
          background-color: var(--mca-canvas);
          color: var(--mca-ink);
        }

        html[data-mca-theme] body {
          background-image: var(--mca-canvas-depth);
          background-repeat: no-repeat;
          background-attachment: fixed;
          scrollbar-gutter: stable;
        }

        html[data-mca-theme] body {
          font-family: var(--mca-font);
          -webkit-font-smoothing: antialiased;
          text-rendering: optimizeLegibility;
          letter-spacing: 0.005em;
          line-height: 1.55;
          /* Digits of equal width: timers, token counts and prices stop jittering as they change. */
          font-variant-numeric: tabular-nums;
          overscroll-behavior: contain;
        }

        html[data-mca-theme] ::selection {
          background: var(--mca-accent-soft);
          color: var(--mca-ink);
        }

        html[data-mca-theme] :focus-visible {
          outline: 2px solid var(--mca-ring);
          outline-offset: 2px;
          border-radius: var(--mca-radius-control);
        }

        /* Form controls: the console is mostly an input surface, so these carry most of the feel. */
        html[data-mca-theme] input,
        html[data-mca-theme] textarea,
        html[data-mca-theme] select {
          font-family: var(--mca-font);
          color: var(--mca-ink);
          caret-color: var(--mca-accent);
        }

        html[data-mca-theme] ::placeholder {
          color: var(--mca-ink-faint);
          opacity: 1;
        }

        html[data-mca-theme] textarea,
        html[data-mca-theme] input[type="text"],
        html[data-mca-theme] input[type="search"] {
          scrollbar-width: thin;
        }

        /* Code and quoted material: a slightly raised plate instead of the browser default. */
        html[data-mca-theme] code,
        html[data-mca-theme] kbd,
        html[data-mca-theme] samp {
          font-family: var(--mca-font-mono);
          font-size: 0.94em;
          background: var(--mca-surface-raised);
          border: 1px solid var(--mca-hairline);
          border-radius: 7px;
          padding: 0.1em 0.38em;
        }

        html[data-mca-theme] pre {
          font-family: var(--mca-font-mono);
          background: var(--mca-surface);
          border: 1px solid var(--mca-hairline);
          border-radius: var(--mca-radius-card);
          box-shadow: var(--mca-shadow-1);
          padding: 14px 16px;
          overflow: auto;
        }

        html[data-mca-theme] pre code {
          background: transparent;
          border: 0;
          padding: 0;
          font-size: 1em;
        }

        html[data-mca-theme] blockquote {
          border-left: 2px solid var(--mca-accent);
          background: var(--mca-accent-soft);
          border-radius: 0 var(--mca-radius-control) var(--mca-radius-control) 0;
          padding: 10px 14px;
          color: var(--mca-ink-muted);
        }

        html[data-mca-theme] hr {
          border: 0;
          border-top: 1px solid var(--mca-hairline);
        }

        html[data-mca-theme] a {
          color: var(--mca-accent);
          text-underline-offset: 3px;
          text-decoration-color: var(--mca-accent-soft);
        }

        html[data-mca-theme] table {
          border-collapse: collapse;
        }

        html[data-mca-theme] th,
        html[data-mca-theme] td {
          border-bottom: 1px solid var(--mca-hairline);
          padding: 8px 10px;
        }

        html[data-mca-theme] th {
          color: var(--mca-ink-muted);
          font-weight: 600;
        }

        /* Scrollbars: thin, unobtrusive, and the strongest single cue that this is a designed surface. */
        html[data-mca-theme] ::-webkit-scrollbar {
          width: 10px;
          height: 10px;
        }

        html[data-mca-theme] ::-webkit-scrollbar-track {
          background: transparent;
        }

        html[data-mca-theme] ::-webkit-scrollbar-thumb {
          background: var(--mca-hairline-strong);
          border-radius: var(--mca-radius-pill);
          border: 2px solid transparent;
          background-clip: content-box;
        }

        html[data-mca-theme] ::-webkit-scrollbar-thumb:hover {
          background: var(--mca-ink-faint);
          background-clip: content-box;
        }

        /* A single, calm transition for interactive elements; respects reduced motion. */
        html[data-mca-theme] button,
        html[data-mca-theme] [role="button"] {
          transition: background-color var(--mca-fast) var(--mca-ease),
                      border-color var(--mca-fast) var(--mca-ease),
                      color var(--mca-fast) var(--mca-ease),
                      box-shadow var(--mca-fast) var(--mca-ease);
        }

        /* ------------------------------------------------------------------------------------
         * Component surfaces, reached through semantic attributes instead of class names.
         *
         * The official client uses them heavily - role=dialog in 18 files, role=menu 10, role=listbox 10, data-state 33, aria-selected 35,
         * aria-expanded 131 - so they are the only stable, meaningful hooks available. A role is a promise about what an element is; a hashed class is
         * a promise about one build.
         * ---------------------------------------------------------------------------------- */

        html[data-mca-theme] [role="dialog"] {
          background: var(--mca-surface-raised);
          color: var(--mca-ink);
          border: 1px solid var(--mca-hairline);
          border-radius: var(--mca-radius-card);
          box-shadow: var(--mca-shadow-2);
        }

        html[data-mca-theme] [role="menu"],
        html[data-mca-theme] [role="listbox"] {
          background: var(--mca-surface-raised);
          color: var(--mca-ink);
          border: 1px solid var(--mca-hairline);
          border-radius: var(--mca-radius-control);
          box-shadow: var(--mca-shadow-2);
          padding: 6px;
        }

        html[data-mca-theme] [role="menuitem"],
        html[data-mca-theme] [role="option"] {
          border-radius: 8px;
          padding: 8px 10px;
          transition: background-color var(--mca-fast) var(--mca-ease),
                      color var(--mca-fast) var(--mca-ease);
        }

        html[data-mca-theme] [role="menuitem"]:hover,
        html[data-mca-theme] [role="option"]:hover {
          background: var(--mca-accent-soft);
        }

        html[data-mca-theme] [aria-selected="true"] {
          background: var(--mca-accent-soft);
          color: var(--mca-ink);
        }

        /* Selected rows carry a hairline accent bar: it reads as current without a heavy fill. */
        html[data-mca-theme] [aria-selected="true"] {
          box-shadow: inset 2px 0 0 0 var(--mca-accent);
        }

        html[data-mca-theme] [role="separator"] {
          border: 0;
          border-top: 1px solid var(--mca-hairline);
        }

        html[data-mca-theme] [role="tooltip"] {
          background: var(--mca-surface-raised);
          color: var(--mca-ink-muted);
          border: 1px solid var(--mca-hairline);
          border-radius: 8px;
          box-shadow: var(--mca-shadow-1);
          padding: 6px 9px;
          font-size: 12px;
        }

        /* The composer is the console's centre of gravity: no box of its own, the caret and selection carry it. */
        html[data-mca-theme] [contenteditable],
        html[data-mca-theme] [role="textbox"] {
          caret-color: var(--mca-accent);
          outline-color: var(--mca-ring);
        }

        html[data-mca-theme] [data-state="open"] {
          border-color: var(--mca-hairline-strong);
        }

        html[data-mca-theme] [aria-busy="true"] {
          cursor: progress;
        }

        /* Settings rows: a list of decisions, so the rhythm matters more than any single control. */
        html[data-mca-theme] [role="radiogroup"] {
          display: flex;
          flex-direction: column;
          gap: 2px;
        }

        html[data-mca-theme] [role="radio"] {
          border-radius: 10px;
          padding: 10px 12px;
          transition: background-color var(--mca-fast) var(--mca-ease);
        }

        html[data-mca-theme] [role="radio"][aria-checked="true"] {
          background: var(--mca-accent-soft);
          box-shadow: inset 2px 0 0 0 var(--mca-accent);
        }

        /* Switches keep the platform's own thumb and track; only the checked track takes the accent. */
        html[data-mca-theme] [role="switch"][aria-checked="true"] {
          accent-color: var(--mca-accent);
        }

        html[data-mca-theme] [role="switch"] {
          transition: background-color var(--mca-fast) var(--mca-ease),
                      border-color var(--mca-fast) var(--mca-ease);
        }

        /* Tabs: an underline is enough; a filled pill would fight the sidebar. */
        html[data-mca-theme] [role="tablist"] {
          border-bottom: 1px solid var(--mca-hairline);
          gap: 4px;
        }

        html[data-mca-theme] [role="tab"] {
          border-radius: 10px 10px 0 0;
          padding: 9px 12px;
          color: var(--mca-ink-muted);
          transition: color var(--mca-fast) var(--mca-ease),
                      box-shadow var(--mca-fast) var(--mca-ease);
        }

        html[data-mca-theme] [role="tab"][aria-selected="true"] {
          color: var(--mca-ink);
          background: transparent;
          box-shadow: inset 0 -2px 0 0 var(--mca-accent);
        }

        /* Long lists of files, skills and plugin rows all land here. */
        html[data-mca-theme] [role="list"] > [role="listitem"],
        html[data-mca-theme] [role="listitem"] {
          border-radius: 10px;
          transition: background-color var(--mca-fast) var(--mca-ease);
        }

        html[data-mca-theme] [role="listitem"]:hover {
          background: var(--mca-surface-raised);
        }

        /* Links that behave like rows (settings entries) should not carry link colour. */
        html[data-mca-theme] [role="link"][aria-current="page"] {
          color: var(--mca-accent);
          background: var(--mca-accent-soft);
          border-radius: 10px;
          box-shadow: inset 2px 0 0 0 var(--mca-accent);
        }

        @media (prefers-reduced-motion: reduce) {
          html[data-mca-theme] button,
          html[data-mca-theme] [role="button"] {
            transition: none;
          }
        }
    """.trimIndent()
}
