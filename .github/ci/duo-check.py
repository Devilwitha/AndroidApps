#!/usr/bin/env python3
"""Checks the screen automation of DroidSetup step 6 (Duo Fold Live + Shizuku) on an Android emulator.

Runs the same ADB commands and taps as DroidSetup and records what uiautomator sees at every stage
(XML dump + screenshot), so the texts and buttons DroidSetup looks for can be verified without a phone:
Shizuku's authorization for Duo via the runtime permission, Duo's setup wizard, the Wi-Fi trust dialog,
and pairing Shizuku with Wireless debugging through its notification.
Usage: duo-check.py <output folder>
"""
import html
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

OUT = sys.argv[1] if len(sys.argv) > 1 else "ci-out-duo"
os.makedirs(OUT, exist_ok=True)
DUO = "org.duofold.live"
SHIZUKU = "moe.shizuku.privileged.api"
API = "moe.shizuku.manager.permission.API_V23"
lines = []
results = []


def log(s):
    print(s, flush=True)
    lines.append(s)


def check(name, ok, detail=""):
    results.append((name, bool(ok)))
    log(("OK   " if ok else "FAIL ") + name + (" – " + str(detail) if detail else ""))
    return ok


def adb(*args, timeout=120):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
        return (r.stdout or "") + (r.stderr or "")
    except subprocess.TimeoutExpired:
        return "TIMEOUT"


def sh(cmd, timeout=120):
    return adb("shell", cmd, timeout=timeout)


NODE = re.compile(r"<node\b([^>]*?)(/?)>|</node>")
ATTR = re.compile(r'([\w:-]+)="([^"]*)"')
shot = [0]
anrs = [0]


def screen(name=None):
    """Nodes on screen; a text inside a clickable box takes the box's enabled state (as in DroidSetup)."""
    xml = adb("exec-out", "uiautomator", "dump", "/dev/tty", timeout=40)
    if "<hierarchy" not in xml:
        return None
    nodes, stack = [], []
    for m in NODE.finditer(xml):
        if m.group(0) == "</node>":
            if stack:
                stack.pop()
            continue
        a = {k: html.unescape(v) for k, v in ATTR.findall(m.group(1))}
        b = [int(x) for x in re.findall(r"-?\d+", a.get("bounds", ""))]
        a["box"] = b if len(b) == 4 else [0, 0, 0, 0]
        en = a.get("enabled") == "true"
        if a.get("clickable") != "true":
            owner = next((p for p in reversed(stack) if p.get("clickable") == "true"), None)
            if owner is not None:
                en = en and owner["en"]
        a["en"] = en
        nodes.append(a)
        if m.group(2) != "/":
            stack.append(a)
    anr = next((x for x in nodes if x.get("resource-id") == "android:id/aerr_wait"), None)
    if anr is not None:
        anrs[0] += 1
        close = next((x for x in nodes if x.get("resource-id") == "android:id/aerr_close"), None)
        if anrs[0] % 4 == 0 and close is not None:
            log("  (ANR-Dialog hält an – „App schließen“, Android startet sie neu)")
            tap(close, 4)
        else:
            log("  (ANR-Dialog – tippe „Warten“)")
            tap(anr, 3)
        return None
    if name:
        shot[0] += 1
        base = f"{OUT}/{shot[0]:02d}-{name}"
        with open(base + ".xml", "w", encoding="utf-8") as f:
            f.write(xml)
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
        with open(base + ".png", "wb") as f:
            f.write(png)
        log(f"  [{name}] " + json.dumps(summary(nodes), ensure_ascii=False)[:4000])
    return nodes


def row_switch(nodes, label):
    cy = (label["box"][1] + label["box"][3]) // 2
    return next((x for x in nodes if x.get("checkable") == "true" and x.get("clickable") == "true"
                 and x["box"][1] <= cy <= x["box"][3] and x["box"][0] >= label["box"][0]), None)


def summary(nodes):
    out = []
    for n in nodes:
        label = (n.get("text") or n.get("content-desc") or "").strip()
        if label:
            out.append([label[:70], n.get("class", "").split(".")[-1], n.get("en"), n.get("checked"),
                        n.get("resource-id", ""), n.get("package", "")])
    return out


def find(nodes, pattern, pkg=None):
    rx = re.compile(pattern)
    for key in ("text", "content-desc"):
        for n in nodes or []:
            v = (n.get(key) or "").strip()
            if v and len(v) < 60 and rx.search(v) and (pkg is None or n.get("package") == pkg):
                return n
    return None


def tap(n, wait=1.2):
    x1, y1, x2, y2 = n["box"]
    log(f"    tap {(n.get('text') or n.get('content-desc') or n.get('resource-id') or '?')[:40]!r}")
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    time.sleep(wait)


def swipe(nodes, down=True):
    w = max(n["box"][2] for n in nodes)
    h = max(n["box"][3] for n in nodes)
    a, b = (h * 3 // 4, h // 4) if down else (h // 4, h * 3 // 4)
    sh(f"input swipe {w // 2} {a} {w // 2} {b} 400")
    time.sleep(0.8)


def wait(pattern, pkg=None, secs=15, scroll=False, name=None):
    end = time.time() + secs
    while time.time() < end:
        nodes = screen()
        if nodes:
            n = find(nodes, pattern, pkg)
            if n:
                if name:
                    screen(name)
                return n
            if scroll:
                swipe(nodes)
        time.sleep(1)
    if name:
        screen(name + "-missing")
    return None


def latest(repo, pred):
    req = urllib.request.Request(f"https://api.github.com/repos/{repo}/releases/latest",
                                 headers={"Accept": "application/vnd.github+json", "User-Agent": "duo-check"})
    tok = os.environ.get("GH_TOKEN")
    if tok:
        req.add_header("Authorization", "Bearer " + tok)
    with urllib.request.urlopen(req) as r:
        rel = json.load(r)
    asset = [a for a in rel["assets"] if pred(a["name"])][0]
    path = "/tmp/" + asset["name"]
    urllib.request.urlretrieve(asset["browser_download_url"], path)
    return path, rel.get("name") or rel["tag_name"]


START = ("d=$(dirname $(pm path " + SHIZUKU + " | head -n1 | cut -d: -f2)); "
         "for f in $d/lib/*/libshizuku.so; do if [ -x $f ]; then $f; exit $?; fi; done")


def shizuku_running():
    return "shizuku_server" in sh("ps -A -o NAME")


def settle():
    """Waits until the emulator answers uiautomator without ANR dialogs (first boot is slow)."""
    good = 0
    for _ in range(60):
        time.sleep(3)
        good = good + 1 if screen() is not None else 0
        if good >= 3:
            return
    log("  (Emulator kommt nicht zur Ruhe)")


def main():
    settle()
    log("Android " + sh("getprop ro.build.version.release").strip() + ", " + sh("getprop ro.product.model").strip())
    shz, shz_v = latest("RikkaApps/Shizuku", lambda n: n.lower().startswith("shizuku") and n.endswith(".apk"))
    duo, duo_v = latest("joeconsorti/duo-fold-live", lambda n: n.startswith("Duo-Fold-Live") and n.endswith(".apk"))
    log(f"Shizuku: {shz_v}  Duo: {duo_v}")
    check("Shizuku installiert", "Success" in adb("install", "-r", "-g", shz, timeout=300))
    check("Duo installiert", "Success" in adb("install", "-r", "-g", duo, timeout=300))
    log("Duo versionName: " + sh(f"dumpsys package {DUO} | grep versionName").strip())

    sh(f"pm grant {DUO} {API}")
    check("Duo hat API_V23", "granted=true" in sh(f"dumpsys package {DUO} | grep {API}"))
    for c in [f"appops set {DUO} ACCESS_RESTRICTED_SETTINGS allow", f"appops set {DUO} SYSTEM_ALERT_WINDOW allow",
              f"pm grant {DUO} android.permission.POST_NOTIFICATIONS",
              f"pm grant {SHIZUKU} android.permission.POST_NOTIFICATIONS",
              f"pm grant {SHIZUKU} android.permission.WRITE_SECURE_SETTINGS",
              f"dumpsys package {SHIZUKU} | grep -A30 disabledComponents",
              f"cmd appops set {SHIZUKU} RUN_ANY_IN_BACKGROUND allow", f"am set-standby-bucket {SHIZUKU} active",
              "settings put global adb_allowed_connection_time 0"]:
        log(f"$ {c} -> {sh(c).strip()[:150]}")
    cur = sh("settings get secure enabled_accessibility_services").strip()
    services = [x for x in cur.split(":") if x and x != "null"] + [f"{DUO}/{DUO}.StandaloneService"]
    sh("settings put secure enabled_accessibility_services " + ":".join(services))
    sh("settings put secure accessibility_enabled 1")

    out = sh(START, timeout=60)
    time.sleep(2)
    check("Shizuku läuft", shizuku_running(), out.strip().splitlines()[-1] if out.strip() else "")
    sh("for p in $(pidof shizuku_server); do kill $p; done")
    time.sleep(1.5)
    check("Shizuku per kill beendet", not shizuku_running())
    sh(START, timeout=60)
    time.sleep(2)
    check("Shizuku neu gestartet", shizuku_running())

    # --- Duo's wizard: the same decisions as DroidSetup's AutomateDuo
    sh("input keyevent 224")
    sh("wm dismiss-keyguard")
    launch = f"am start -f 0x10008000 -n {DUO}/.MainActivity"
    log("$ am start Duo -> " + sh(launch).strip()[:200])
    main_rechecked = False
    privacy = ("Review accessibility use", "Accessibility use accepted", "Review screen processing",
               "Screen processing accepted", "Withdraw both consents & stop", "Back without enabling")
    start = time.time()
    seen = set()
    applies = toggles = 0
    outcome = "Zeit abgelaufen"
    while time.time() - start < 220:
        time.sleep(0.8)
        n = screen()
        if not n:
            continue
        texts = [x.get("text", "") for x in n]
        stage = next((t for t in ("Make every fold feel fluid.", "Privacy & controls", "Ready for the animation",
                                  "Connect privileged access", "Use a custom wallpaper?",
                                  "The wallpaper that powers the fold") if t in texts), None)
        if not any(x.get("package") == DUO for x in n):
            allow = find(n, r"(?i)^(allow all the time|immer zulassen|immer erlauben)$", SHIZUKU)
            if allow:
                screen("shizuku-permission-dialog")
                tap(allow)
                continue
            log("  (nicht Duo im Vordergrund: " + str([x.get("package") for x in n][:3]) + ") -> neu öffnen")
            sh(launch)
            time.sleep(3)
            continue
        for t in texts:
            if t.startswith(("Setup failed", "Wallpaper setup timed out", "Could not start setup",
                             "Wallpaper setup requires", "Setup helper disconnected")) and t not in seen:
                seen.add(t)
                log("  Duo meldet: " + t)
        if stage and ("stage:" + stage) not in seen:
            seen.add("stage:" + stage)
            screen("duo-" + re.sub(r"[^a-z]+", "-", stage.lower()).strip("-"))
        title = next((x for x in n if (x.get("resource-id") or "").endswith("id/alertTitle")), None)
        accept, decline = find(n, r"(?i)^accept$"), find(n, r"(?i)^decline$")
        if title is not None and "disclosure" in title.get("text", "").lower():
            accept = accept or next((x for x in n if x.get("resource-id") == "android:id/button1"), None)
            decline = decline or next((x for x in n if x.get("resource-id") == "android:id/button2"), None)
        elif title is not None and accept is None:
            screen("duo-other-dialog")
            sh("input keyevent 4")
            continue
        if accept and decline:
            log(f"  Zustimmungsdialog: Knöpfe {accept.get('text')!r}/{decline.get('text')!r}")
            seen.add("consent:2" if "consent:1" in seen else "consent:1")
            msg = next((x for x in n if (x.get("resource-id") or "").endswith("id/message")), None)
            screen("duo-consent")
            check("Zustimmungsdialog: Titel/Text über android:id/alertTitle + message lesbar", title and msg,
                  (title or {}).get("text"))
            tap(accept)
            continue
        finish = find(n, r"^Finish & enable animation$")
        if finish and finish["en"]:
            log("  tippe „Finish & enable animation“")
            tap(finish, 2)
            continue
        if any(find(n, "^" + re.escape(t) + "$") for t in privacy):
            r = next((x for x in (find(n, r"^Review accessibility use$"), find(n, r"^Review screen processing$")) if x and x["en"]), None)
            if r:
                tap(r)
                continue
            d = find(n, r"^Done$")
            if d:
                tap(d)
                continue
            swipe(n)
            continue
        if "Make every fold feel fluid." in texts:
            label = find(n, r"^Enable animation$")
            sw = row_switch(n, label) if label else None
            if "consent-test" not in seen and sw is not None:
                # CI only: Duo's consent dialogs are reached from here (the wizard needs Samsung's wallpaper first)
                seen.add("consent-test")
                log("  Zustimmung testen: Schalter auf der Hauptseite → Privacy & controls")
                tap(sw, 2)
                continue
            if not main_rechecked:
                main_rechecked = True
                log("  Hauptseite zuerst – Duo neu starten (zeigt die Einrichtung, falls die Hintergründe fehlen)")
                sh(launch)
                time.sleep(3)
                continue
            label = find(n, r"^Enable animation$")
            sw = row_switch(n, label) if label else None
            check("Hauptseite: Schalter neben „Enable animation“ gefunden", sw, sw and sw.get("checked"))
            if sw and sw.get("checked") == "true":
                outcome = "Animation an"
                break
            if not sw or toggles >= 3:
                outcome = "Schalter nicht bedienbar"
                break
            toggles += 1
            tap(sw, 2)
            continue
        if finish:
            if "finish-locked" not in seen:
                log("  „Finish“ gesperrt (en=False erkannt)")
                seen.add("finish-locked")
            r = find(n, r"^Review privacy & consent$")
            if r and "privacy-opened" not in seen:
                seen.add("privacy-opened")
                tap(r)
            continue
        c = find(n, r"^Continue$")
        if c and c["en"]:
            tap(c)
            continue
        chip = find(n, r"^Fold 8 / Fold 8 Ultra$")
        if chip and "chip" not in seen:  # emulator only: unknown model
            seen.add("chip")
            tap(chip)
            continue
        ap = find(n, r"^(Apply required wallpapers|Retry wallpaper setup)$")
        if ap and ap["en"]:
            applies += 1
            if applies > 2:
                outcome = "Hintergrund nicht gesetzt (auf dem Emulator erwartet)"
                break
            screen(f"duo-apply-{applies}")
            tap(ap, 4)
            continue
        c = find(n, r"^Continue to connection$")
        if c and c["en"]:
            tap(c)
            continue
        if "Shizuku connected · authorization needed" in texts:
            au = find(n, r"^Authorize / check connection$")
            if au and "auth" not in seen:
                seen.add("auth")
                tap(au)
                continue
        swipe(n)
    log("Duo-Ablauf: " + outcome)
    check("Duo: beide Zustimmungsdialoge erkannt und bestätigt", seen.issuperset({"consent:1", "consent:2"}))
    check("Duo: Freigabe ohne Dialog („Check Shizuku authorization“ oder Apply sichtbar)", "chip" in seen or applies > 0,
          "Apply getippt" if applies else "")
    check("Duo: Ablauf kommt bis zum Hintergrund-Setzen", applies > 0, outcome)

    # --- Wireless debugging + Wi-Fi trust
    log("wifi: " + sh("cmd wifi status").strip().replace("\n", " | ")[:300])
    sh("settings put global adb_wifi_enabled 0")
    time.sleep(1.5)
    sh("settings put global adb_wifi_enabled 1")
    trusted = False
    for i in range(6):
        time.sleep(1.5)
        n = screen(f"wifi-trust-{i}")
        if not n:
            continue
        ok = next((x for x in n if x.get("resource-id") == "android:id/button1"), None) or find(n, r"(?i)^(allow|zulassen|erlauben)$")
        box = next((x for x in n if x.get("class", "").endswith("CheckBox")), None)
        if ok:
            if box is not None and box.get("checked") != "true":
                tap(box, 0.6)
            tap(ok)
            trusted = True
            break
    log("Vertrauens-Dialog bestätigt: " + str(trusted))
    check("Kabelloses Debugging an", sh("settings get global adb_wifi_enabled").strip() == "1")

    # --- Shizuku pairing
    res = sh(f"cmd package resolve-activity --brief -c android.intent.category.LAUNCHER {SHIZUKU}")
    act = next((l.strip() for l in reversed(res.splitlines()) if l.strip().startswith(SHIZUKU + "/")), None)
    log(f"Shizuku-Activity: {act}")
    log("$ am start Shizuku -> " + sh(f"am start -n {act}").strip()[:200])
    time.sleep(4)
    screen("shizuku-home")
    p = wait(r"(?i)^(kopplung|pairing)$", SHIZUKU, 15, True, "shizuku-pairing-button")
    if check("Shizuku: Knopf „Pairing“", p):
        tap(p, 2.5)
        screen("shizuku-pairing-tutorial")
    # Emulator only: switch developer options on like a person (7× "Build number"); on the phone they are on.
    log("resolve dev settings: " + sh("cmd package resolve-activity --brief -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS").strip().replace("\n", " | ")[:300])
    sh("am start -a android.settings.DEVICE_INFO_SETTINGS")
    time.sleep(3)
    build = wait(r"^Build number$", None, 20, True, "about-phone")
    if build:
        x1, y1, x2, y2 = build["box"]
        for _ in range(9):
            sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(0.4)
        time.sleep(1.5)
        screen("after-build-taps")
    log("development_settings_enabled=" + sh("settings get global development_settings_enabled").strip())
    log("resolve dev settings: " + sh("cmd package resolve-activity --brief -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS").strip().replace("\n", " | ")[:300])
    log("$ am start dev settings -> " + sh("am start -f 0x10008000 -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS --es :settings:fragment_args_key toggle_adb_wireless").strip()[:200])
    time.sleep(3)
    log("top: " + sh("dumpsys activity activities | grep -m2 -E 'topResumedActivity|mResumedActivity'").strip()[:300])
    wl = wait(r"(?i)^(wireless[ -]?debugging|kabelloses debugging|drahtloses debugging|debugging über (wlan|wi-?fi)|(wlan|wi-?fi)-debugging)$",
              None, 15, True, "dev-options")
    if check("Entwickleroptionen: „Wireless debugging“", wl, wl and wl.get("text")):
        tap(wl, 2)
    pc = wait(r"(?i)(kopplungscode|pairing[ -]?code)", None, 10, False, "wireless-page")
    code = None
    if check("„Pair device with pairing code“", pc, pc and pc.get("text")):
        tap(pc, 2)
        n = screen("pair-dialog")
        cn = next((x for x in n or [] if (x.get("resource-id") or "").endswith("pairing_code") and re.match(r"^\d{6}$", x.get("text", ""))), None) \
            or next((x for x in n or [] if re.match(r"^\d{6}$", x.get("text", ""))), None)
        code = cn and cn.get("text")
        check("Kopplungscode gelesen", code, cn and cn.get("resource-id"))
    if code:
        sh("cmd statusbar expand-notifications")
        enter = None
        end = time.time() + 30
        while time.time() < end and not enter:
            time.sleep(1.5)
            n = screen()
            enter = find(n, r"(?i)^(enter pairing code|pairing-code eingeben|kopplungscode eingeben)$")
            if not enter:
                found = find(n, r"^(Pairing service found|Kopplungsdienst gefunden)$")
                if found:
                    x1, y1, x2, y2 = found["box"]
                    sh(f"input swipe {(x1 + x2) // 2} {(y1 + y2) // 2} {(x1 + x2) // 2} {(y1 + y2) // 2 + 400} 300")
        screen("shade")
        if check("Benachrichtigung: „Enter pairing code“", enter):
            tap(enter, 1.2)
            sh("input text " + code)
            time.sleep(0.8)
            n = screen("shade-code")
            send = next((x for x in n or [] if re.match(r"(?i)^(send|senden)$", (x.get("content-desc") or "").strip())), None)
            log("  Senden-Knopf: " + (send and json.dumps(summary([send]), ensure_ascii=False) or "keiner → Enter"))
            if send:
                tap(send)
            else:
                sh("input keyevent 66")
            res = 0
            for _ in range(20):
                time.sleep(1)
                t = sh("dumpsys notification --noredact | grep android.title")
                if "Pairing successful" in t or "Erfolgreich gekoppelt" in t:
                    res = 1
                    break
                if "Pairing failed" in t or "Koppeln fehlgeschlagen" in t:
                    res = -1
                    break
            screen("shade-result")
            check("Shizuku gekoppelt", res == 1, {1: "erfolgreich", -1: "fehlgeschlagen", 0: "keine Rückmeldung"}[res])
        sh("cmd statusbar collapse")
        sh("input keyevent 4")
        time.sleep(1)
        n = screen("wireless-page-after")
        check("Gekoppelte Geräte zeigen „shizuku“", any((x.get("text") or "").strip().lower() == "shizuku" for x in n or []))


try:
    main()
except Exception as e:  # keep the collected evidence
    import traceback
    log("ABBRUCH: " + "".join(traceback.format_exception(e)))
finally:
    with open(f"{OUT}/status.txt", "w", encoding="utf-8") as f:
        f.write("\n".join(("OK   " if ok else "FAIL ") + name for name, ok in results) + "\n")
    with open(f"{OUT}/log.txt", "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    open(f"{OUT}/done", "w").close()
