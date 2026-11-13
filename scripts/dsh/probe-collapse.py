#!/usr/bin/env python3
"""Probe item #6 (process collapse) on a live DSH page over CDP.

Why a script and not a manual check: parity item #6 was verified by reading the packaged
`dsh-client-ui-trajectory` client bundle (which ships six expand/collapse toolbar actions and
`data-collapsed-summary` markers, but no configurable auto-collapse threshold). Source reading can
prove what code exists; it cannot prove what the page does. This probe answers the runtime half:

  * are collapsed summaries present in the DOM at all,
  * is any of them collapsed *by default* on a freshly rendered turn,
  * do the toolbar actions exist and toggle anything.

It needs a session that actually has turns in it. A fresh app shows the welcome screen with zero
collapsed nodes, and this script reports that honestly as INSUFFICIENT rather than as a pass or fail.

Usage:
  python scripts/dsh/probe-collapse.py [--port 9222]

Exit codes: 0 probe ran and the DOM was rich enough to answer, 1 insufficient data (no session with
turns), 2 could not reach the page.
"""

import argparse
import json
import sys
import urllib.error
import urllib.request

TOOLBAR_LABELS = [
    "展开所有轮次", "收起所有轮次",
    "展开所有调用", "收起所有调用",
    "展开所有子调用", "收起所有子调用",
    "搜索轨迹",
]

PROBE = r"""
(function () {
  const doc = document;
  const summaries = doc.querySelectorAll('[data-collapsed-summary]');
  const counts = { turn: 0, assistant: 0, tool: 0, other: 0 };
  for (const node of summaries) {
    const kind = node.getAttribute('data-collapsed-summary');
    if (counts[kind] === undefined) counts.other += 1; else counts[kind] += 1;
  }
  const byLabel = [];
  for (const label of LABELS) {
    const buttons = Array.from(doc.querySelectorAll('button, [role="menuitem"], [role="button"]'))
      .filter((el) => (el.textContent || '').trim() === label);
    byLabel.push({ label: label, count: buttons.length });
  }
  const expandedMarkers = doc.querySelectorAll('[data-expanded], [aria-expanded="true"]').length;
  return JSON.stringify({
    url: location.href,
    seam: doc.documentElement.getAttribute('data-mca-mobile'),
    summaries: summaries.length,
    counts: counts,
    toolbar: byLabel,
    expandedMarkers: expandedMarkers,
    hasComposer: doc.querySelectorAll('[data-composer-card]').length > 0,
  });
})();
"""


def fetch_target(port):
    url = "http://127.0.0.1:%d/json/list" % port
    try:
        with urllib.request.urlopen(url, timeout=10) as response:
            targets = json.loads(response.read().decode("utf-8"))
    except (urllib.error.URLError, urllib.error.HTTPError, OSError) as error:
        print("could not reach CDP on port %d: %s" % (port, error), file=sys.stderr)
        print("  forward it first: adb forward tcp:%d localabstract:webview_devtools_remote_<pid>" % port,
              file=sys.stderr)
        return None
    pages = [t for t in targets if t.get("type") == "page" and t.get("webSocketDebuggerUrl")]
    if not pages:
        print("no page target exposed by the WebView", file=sys.stderr)
        return None
    return pages[0]["webSocketDebuggerUrl"]


def evaluate(socket_url, expression):
    try:
        import websocket
    except ImportError:
        print("the `websocket-client` package is required (pip install websocket-client)", file=sys.stderr)
        return None
    # suppress_origin is required: the DSH WebView rejects a cross-origin handshake with 403.
    connection = websocket.create_connection(socket_url, timeout=25, suppress_origin=True)
    try:
        connection.send(json.dumps({
            "id": 1,
            "method": "Runtime.evaluate",
            "params": {"expression": expression, "returnByValue": True},
        }))
        while True:
            message = json.loads(connection.recv())
            if message.get("id") == 1:
                if "exceptionDetails" in message.get("result", {}):
                    print("evaluate failed: %s" % message["result"]["exceptionDetails"].get("text"),
                          file=sys.stderr)
                    return None
                return message["result"]["result"].get("value")
    finally:
        connection.close()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=9222)
    args = parser.parse_args(argv)

    socket_url = fetch_target(args.port)
    if socket_url is None:
        return 2

    global LABELS
    LABELS = TOOLBAR_LABELS
    raw = evaluate(socket_url, PROBE.replace("LABELS", json.dumps(TOOLBAR_LABELS, ensure_ascii=False)))
    if raw is None:
        return 2
    data = json.loads(raw)

    print("url            : %s" % data["url"])
    print("seam marker    : %s" % data["seam"])
    print("composer       : %s" % ("present" if data["hasComposer"] else "absent"))
    print("collapsed nodes: %d  (turn=%d assistant=%d tool=%d other=%d)"
          % (data["summaries"], data["counts"]["turn"], data["counts"]["assistant"],
             data["counts"]["tool"], data["counts"]["other"]))
    print("toolbar actions:")
    for row in data["toolbar"]:
        print("   %-14s %s" % (row["label"], "present" if row["count"] else "absent"))
    print("expanded marks : %d" % data["expandedMarkers"])

    if data["summaries"] == 0:
        print("")
        print("INSUFFICIENT: this page has no turns with collapsed summaries, so item #6's runtime")
        print("behaviour cannot be judged from it. A fresh app shows the welcome screen only - open a")
        print("session that already has assistant/tool steps, then re-run.")
        return 1

    print("")
    print("OBSERVED: %d collapsed node(s) exist on a rendered turn." % data["summaries"])
    print("Whether they are collapsed BY DEFAULT is not decidable from one snapshot - compare against")
    print("a just-created turn, or toggle a toolbar action and re-probe.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
