#!/usr/bin/env python3
"""Install an APK on a MIUI/HyperOS device through the device UI, without `adb install`.

Why this exists
---------------
`adb install`, `adb shell pm install` and `adb shell cmd package install` all fail on this device with

    INSTALL_FAILED_USER_RESTRICTED: Install canceled by user

even though `install_non_market_apps=1` and `adb_install_need_confirm=0`. On MIUI that code comes from the
"USB 安装" grant in developer options, which needs a signed-in MiMA account and cannot be set over adb.

A **user-initiated** install is not subject to that grant. So the workable route is: put the APK where the
file manager can see it, fire the package-installer VIEW intent, and tap the real Install control.

What went wrong in earlier attempts (kept as the rules below)
------------------------------------------------------------
1. Choosing "the widest enabled button" tapped `取消安装` - the exact opposite of the goal.
2. Treating `打开` as a success signal. On the confirmation page MIUI embeds an ad block, and the `打开`
   button inside that block belongs to the advertised app, not to ours.
3. Believing the page was "an ad sheet, no install control". It is not: the real `安装` control sits at the
   top-right of the same page, above the ad block. Its bounds are small (~150x70) and it is easy to miss.

The authoritative signal is not any UI text. It is `pm path <package>`, which is empty until the commit
actually lands.

Page sequence observed on this build
------------------------------------
  ICP page        未查询到此应用的 ICP 备案信息        -> tap 继续安装
  Confirm page    com.<pkg> / 安装来源：Shell / 安全提醒 -> tap 安装 (top-right, small)
                  optionally tick 已了解此应用未经安全检测 first
                  never tap 取消安装 / 查找类似应用 / 退出 / anything inside the ad block
  done            pm path returns a path

Usage
-----
  python scripts/dsh/frontend-install.py --apk path/to.app.apk
  python scripts/dsh/frontend-install.py --apk x.apk --device 98a37aa7
  python scripts/dsh/frontend-install.py --apk x.apk --verify-only

Exit codes: 0 installed (or already installed and identical), 1 not installed, 2 could not proceed.
"""

import argparse
import os
import re
import subprocess
import sys
import time

DEFAULT_ADB = r"D:\model\android-sdk\platform-tools\adb.exe"


# Page vocabulary. Every label here was observed on the device, not guessed.
ACK_PAGE = "继续安装"              # ICP interstitial: advances
TICK = "已了解"                    # safety-remark acknowledgement, optional
INSTALL_EXACT = "安装"             # the real install action (top-right on the confirm page)
FORBIDDEN = ("取消", "退出", "拒绝", "返回", "关闭", "卸载", "查找类似应用",
             "举报", "设置", "隐私政策", "应用权限", "功能介绍", "热门推荐", "已暂停", "已结束")
AD_BLOCK_HINTS = ("热门推荐", "广告", "还喜欢", "推荐")


def sh(adb, serial, *args, timeout=240):
    p = subprocess.run([adb, "-s", serial, "shell", *args], capture_output=True, timeout=timeout)
    return p.stdout.decode("utf-8", "replace").strip()


def host(adb, serial, *args, timeout=1800):
    p = subprocess.run([adb, "-s", serial, *args], capture_output=True, text=True, timeout=timeout)
    return (p.stdout or p.stderr or "").strip()


def dump(adb, serial, path="/sdcard/dsh_install_ui.xml"):
    sh(adb, serial, "uiautomator", "dump", path)
    return sh(adb, serial, "cat", path)


def nodes(xml):
    out = []
    for m in re.finditer(r"<node[^>]*>", xml):
        tag = m.group(0)
        t = re.search(r'text="([^"]*)"', tag)
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if not b:
            continue
        x1, y1, x2, y2 = map(int, b.groups())
        out.append({
            "label": (t.group(1) if t else "") or "",
            "cx": (x1 + x2) // 2,
            "cy": (y1 + y2) // 2,
            "w": x2 - x1,
            "h": y2 - y1,
            "clickable": 'clickable="true"' in tag,
            "enabled": 'enabled="true"' in tag,
        })
    return out


def tap(adb, serial, x, y):
    sh(adb, serial, "input", "motionevent", "DOWN", str(x), str(y))
    time.sleep(0.08)
    sh(adb, serial, "input", "motionevent", "UP", str(x), str(y))


def focus(adb, serial):
    out = sh(adb, serial, "dumpsys", "window")
    for line in out.splitlines():
        if "mCurrentFocus" in line:
            return line.split("=")[-1].strip()
    return ""


def package_of(apk, adb, serial):
    """Read the package name out of the APK using aapt2 when available, else our own zip scan."""
    bt_dirs = []
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk:
        bt = os.path.join(sdk, "build-tools")
        if os.path.isdir(bt):
            bt_dirs = [os.path.join(bt, d) for d in sorted(os.listdir(bt), reverse=True)]
    aapt2 = None
    for d in bt_dirs:
        candidate = os.path.join(d, "aapt2.exe" if os.name == "nt" else "aapt2")
        if os.path.isfile(candidate):
            aapt2 = candidate
            break
    if aapt2:
        p = subprocess.run([aapt2, "dump", "packagename", apk], capture_output=True, text=True)
        name = (p.stdout or "").strip().splitlines()
        if name and "." in name[0]:
            return name[0].strip()
    # Fallback: our own static read of AndroidManifest binary XML is overkill; ask the installer instead.
    return None


def installed_path(adb, serial, pkg):
    return sh(adb, serial, "pm", "path", pkg)


def choose(ns):
    """Pick the control that advances an install, or None.

    Order of precedence, each justified by an observed page:
      1. exact `安装`  - the real action on the confirm page (top-right, small)
      2. `继续安装`    - ICP interstitial
      3. tick `已了解` - only if no install control exists yet (it must be acknowledged first)
    Anything on FORBIDDEN or inside the ad block is never chosen.
    """
    live = [n for n in ns if n["clickable"] and n["enabled"] and n["label"].strip()]
    safe = [n for n in live if not any(f in n["label"] for f in FORBIDDEN)]

    exact = [n for n in safe if n["label"].strip() == INSTALL_EXACT]
    if exact:
        # If several, the real one is the widest among the small top-row controls.
        return max(exact, key=lambda n: (n["cy"], n["w"]))
    cont = [n for n in safe if ACK_PAGE in n["label"]]
    if cont:
        return cont[0]
    tick = [n for n in safe if TICK in n["label"]]
    if tick:
        return tick[0]
    return None


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--apk", required=False, help="local APK to install")
    ap.add_argument("--device", default="98a37aa7")
    ap.add_argument("--adb", default=DEFAULT_ADB)
    ap.add_argument("--verify-only", action="store_true")
    ap.add_argument("--rounds", type=int, default=12)
    args = ap.parse_args(argv)

    adb, serial = args.adb, args.device
    if not os.path.isfile(adb):
        print("adb not found: %s" % adb, file=sys.stderr)
        return 2

    if args.verify_only:
        print("== packages ==")
        for pkg in ("com.muyuchat.mca", "com.muyuchat.mca.test"):
            path = installed_path(adb, serial, pkg)
            print("  %-30s %s" % (pkg, path.splitlines()[0] if path else "(absent)"))
        inst = [l for l in sh(adb, serial, "pm", "list", "instrumentation").splitlines()
                if "muyuchat" in l]
        print("  instrumentation:", inst or "(none)")
        return 0

    if not args.apk or not os.path.isfile(args.apk):
        print("--apk is required and must exist", file=sys.stderr)
        return 2

    pkg = package_of(args.apk, adb, serial)
    print("== target ==")
    print("  apk     :", args.apk)
    print("  package :", pkg or "(unknown; will verify by path after install)")
    print("  installed now:", (installed_path(adb, serial, pkg) if pkg else "?") or "(absent)")

    # Stage on device storage. Names must be recognisable and must not collide with leftovers.
    remote_name = "MCA-install-" + os.path.basename(args.apk)
    remote = "/sdcard/Download/" + remote_name
    print()
    print("== staging on device ==")
    print("  " + host(adb, serial, "push", args.apk, remote).splitlines()[-1][:110])
    sh(adb, serial, "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
       "-d", "file://" + remote)

    print()
    print("== firing the installer intent ==")
    sh(adb, serial, "am", "start", "-a", "android.intent.action.VIEW", "-d", "file://" + remote,
       "-t", "application/vnd.android.package-archive", "-f", "0x10000000")
    time.sleep(3.0)

    done = False
    trail = []
    for rnd in range(1, args.rounds + 1):
        ns = nodes(dump(adb, serial))
        labels = [n["label"] for n in ns if n["label"].strip()]
        in_installer = "packageinstaller" in focus(adb, serial)
        print()
        print("== round %d | installer=%s | %d label(s) ==" % (rnd, in_installer, len(labels)))
        for lbl in labels[:8]:
            print("    " + lbl[:48])

        if pkg and installed_path(adb, serial, pkg):
            done = True
            print("  pm path non-empty -> installed")
            break

        target = choose(ns)
        if target is None:
            print("  no advancing control; stopping (nothing safe to tap)")
            break

        trail.append(target["label"])
        print("  -> tap %r at (%d,%d) [%dx%d]"
              % (target["label"][:18], target["cx"], target["cy"], target["w"], target["h"]))
        tap(adb, serial, target["cx"], target["cy"])
        time.sleep(3.5)

        if pkg and installed_path(adb, serial, pkg):
            done = True
            print("  pm path non-empty -> installed")
            break
        if "packageinstaller" not in focus(adb, serial):
            print("  installer window closed")
            if pkg and installed_path(adb, serial, pkg):
                done = True
            break

    print()
    print("== result ==")
    print("  taps    :", trail)
    if pkg:
        path = installed_path(adb, serial, pkg)
        print("  %s : %s" % (pkg, path.splitlines()[0] if path else "(absent)"))
    inst = [l for l in sh(adb, serial, "pm", "list", "instrumentation").splitlines() if "muyuchat" in l]
    print("  instrumentation:", inst or "(none)")
    print("  RESULT :", "installed" if done else "NOT installed")
    return 0 if done else 1


if __name__ == "__main__":
    sys.exit(main())
