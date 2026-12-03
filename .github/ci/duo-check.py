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


NODE = re.compile(r"<node\b([^>]*)>")
ATTR = re.compile(r'([\w:-]+)="([^"]*)"')
shot = [0]


def screen(name=None):
    xml = adb("exec-out", "uiautomator", "dump", "/dev/tty", timeout=40)
    if "<hierarchy" not in xml:
        return None
    if name:
        shot[0] += 1
        base = f"{OUT}/{shot[0]:02d}-{name}"
        with open(base + ".xml", "w", encoding="utf-8") as f:
            f.write(xml)
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
        with open(base + ".png", "wb") as f:
            f.write(png)
    nodes = []
    for m in NODE.finditer(xml):
        a = {k: html.unescape(v) for k, v in ATTR.findall(m.group(1))}
        b = [int(x) for x in re.findall(r"-?\d+", a.get("bounds", ""))]
        a["box"] = b if len(b) == 4 else [0, 0, 0, 0]
        nodes.append(a)
    if name:
        log(f"  [{name}] " + json.dumps(summary(nodes), ensure_ascii=False)[:4000])
    return nodes


def summary(nodes):
    out = []
    for n in nodes:
        label = (n.get("text") or n.get("content-desc") or "").strip()
        if label:
            out.append([label[:70], n.get("class", "").split(".")[-1], n.get("enabled"), n.get("checked"),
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


def main():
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
              f"pm enable {SHIZUKU}/moe.shizuku.manager.receiver.BootCompleteReceiver",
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

    # --- Duo's wizard
    sh("input keyevent 224")
    sh("wm dismiss-keyguard")
    sh(f"am start -n {DUO}/.MainActivity")
    time.sleep(5)
    n = screen("duo-start")
    c = find(n, r"^Continue$")
    if check("Duo Seite 1: „Continue“", c, c and c.get("enabled")):
        tap(c)
    n = screen("duo-custom")
    c = find(n, r"^Continue to connection$")
    if check("Duo Seite 2: „Continue to connection“", c, c and c.get("enabled")):
        tap(c, 2.5)
    n = screen("duo-connection")
    a = wait(r"^Shizuku connected and authorized$", DUO, 20, True, "duo-authorized")
    check("Duo: „Shizuku connected and authorized“ (Freigabe ohne Dialog)", a)
    n = screen()
    chip = find(n, r"^Fold 8")
    if chip:
        tap(chip)
        log("  (Emulator: Profil „Fold 8“ gewählt)")
    apply = wait(r"^(Apply required wallpapers|Retry wallpaper setup)$", DUO, 25, True, "duo-apply")
    if check("Duo: „Apply required wallpapers“", apply, apply and apply.get("enabled")):
        tap(apply)
        idle_fail = 0
        msg = None
        for _ in range(30):
            time.sleep(1.5)
            n = screen()
            if n is None:
                idle_fail += 1
                continue
            msg = next((x.get("text") for x in n if (x.get("text") or "").startswith(
                ("Setup failed", "Wallpaper setup timed out", "Could not start setup", "Wallpaper setup requires",
                 "Required wallpaper", "Wallpaper"))), None)
            if msg or find(n, r"^Ready for the animation$"):
                break
        screen("duo-after-apply")
        log(f"  Dumps ohne Ruhezustand während des Setzens: {idle_fail}; Meldung: {msg}")
        check("Duo: Ergebnis des Hintergrund-Setzens sichtbar (auf dem Emulator ein Fehler erwartet)", msg is not None, msg)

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
    sh(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p {SHIZUKU}")
    time.sleep(3)
    screen("shizuku-home")
    p = wait(r"(?i)^(kopplung|pairing)$", SHIZUKU, 15, True, "shizuku-pairing-button")
    if check("Shizuku: Knopf „Pairing“", p):
        tap(p, 2.5)
        screen("shizuku-pairing-tutorial")
    sh("am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS --es :settings:fragment_args_key toggle_adb_wireless")
    time.sleep(2.5)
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
