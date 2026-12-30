#!/usr/bin/env python3
"""Stand-in for the remote access server (DroidLink.exe --hub, Remote.cs) in the emulator test.

Speaks the same protocol with the DroidLink app: TLS on port 47800, PHONE/DATA lines, OPEN/ASK/PING to the phone, and
a local adb port 127.0.0.1:47811 whose connections go through the phone to its adbd. DESKS/DESK ("PC steuern") lead to
the stand-in PC on 127.0.0.1:50510 (pc-standin.py). Controlled through files in OUT:
  approve   → the waiting phone gets "OK"           (hub-code.txt: the code the server computed)
  ask       → sends "ASK" for a test PC             (hub-answer.txt: ALLOW/DENY from the phone)
Events go to hub.log.
"""
import hashlib
import os
import select
import socket
import ssl
import sys
import threading
import time

OUT = sys.argv[1]
CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
PC_ID = "ab" * 8
PC_HUB_ID = "cd" * 8  # "PC steuern": the stand-in PC's id at this server
DESK_ID = "0123456789abcdef"  # and its own id (pc-standin.py)

ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(os.path.join(OUT, "hub-cert.pem"), os.path.join(OUT, "hub-key.pem"))

phone = {"id": None, "secret": None, "ctl": None}
send_lock = threading.Lock()
waits = {}
next_sid = [0]


def log(*a):
    with open(os.path.join(OUT, "hub.log"), "a") as f:
        print(time.strftime("%H:%M:%S"), *a, file=f, flush=True)


def code(i, s):
    h = hashlib.sha256(f"{i}:{s}".encode()).digest()
    c = "".join(CHARS[h[k] & 31] for k in range(6))
    return c[:3] + "-" + c[3:]


def readline(s):
    b = b""
    while True:
        c = s.recv(1)
        if not c:
            return b.decode() if b else None
        if c == b"\n":
            return b.decode().rstrip("\r")
        b += c


def send(s, line):
    with send_lock:
        s.sendall((line + "\n").encode())


def relay(a, b):
    """One thread, select-based (an SSL socket must not be read and written from two threads at once)."""
    try:
        while True:
            ready = [b] if b.pending() else select.select([a, b], [], [], 600)[0]
            if not ready:
                break
            for x in ready:
                data = x.recv(65536)
                if not data:
                    raise EOFError
                (b if x is a else a).sendall(data)
    except Exception:
        pass
    for z in (a, b):
        try:
            z.close()
        except Exception:
            pass


def watch_ask(s):
    while phone["ctl"] is s:
        if os.path.exists(os.path.join(OUT, "ask")):
            os.remove(os.path.join(OUT, "ask"))
            send(s, f"ASK {PC_ID} TST-PC1 CI-PC")
            log("ASK gesendet")
        time.sleep(0.5)


def serve(raw):
    try:
        s = ctx.wrap_socket(raw, server_side=True)
        line = readline(s)
        if line is None:
            return
        p = line.split(" ")
        if p[0] == "PHONE":
            i, sec, name = p[2], p[3], " ".join(p[4:])
            c = code(i, sec)
            log("PHONE", name, "Code", c)
            with open(os.path.join(OUT, "hub-code.txt"), "w") as f:
                f.write(c)
            if phone["id"] != i:
                send(s, "PENDING " + c)
                while not os.path.exists(os.path.join(OUT, "approve")):
                    time.sleep(0.5)
                send(s, "WAIT")
            phone.update(id=i, secret=sec, ctl=s)
            send(s, "OK 47811")
            log("ONLINE")
            threading.Thread(target=watch_ask, args=(s,), daemon=True).start()
            while True:
                l = readline(s)
                if l is None:
                    break
                log("PHONE>", l)
                if l == "PING":
                    send(s, "PONG")
                elif l.startswith("ALLOW") or l.startswith("DENY"):
                    with open(os.path.join(OUT, "hub-answer.txt"), "w") as f:
                        f.write(l)
                elif l.startswith("FAIL"):
                    w = waits.get(l.split(" ")[1])
                    if w:
                        w[0].set()
            if phone["ctl"] is s:
                phone["ctl"] = None
            log("OFFLINE")
        elif p[0] == "DESKS":
            # "PC steuern": the stand-in PC (pc-standin.py on port 50510) offers itself through this server
            if p[2] != phone["id"] or p[3] != phone["secret"]:
                s.sendall(b"ERR Dieses Handy ist am Server nicht freigegeben.\n")
            else:
                s.sendall(f"HOST {PC_HUB_ID} {DESK_ID} CI-PC\nEND\n".encode())
                log("DESKS")
            s.close()
        elif p[0] == "DESK":
            if p[2] != phone["id"] or p[3] != phone["secret"] or p[4] != PC_HUB_ID:
                s.sendall(b"ERR Kein Zugriff.\n")
                s.close()
                return
            # from 127.0.0.2: the stand-in PC tells this apart from the emulator's own connections (127.0.0.1)
            c = socket.create_connection(("127.0.0.1", 50510), timeout=5, source_address=("127.0.0.2", 0))
            c.settimeout(None)
            s.sendall(b"OK\n")
            log("DESK")
            relay(c, s)
        elif p[0] == "DATA":
            sid = p[4]
            w = waits.get(sid)
            if p[2] != phone["id"] or p[3] != phone["secret"] or not w:
                s.sendall(b"ERR Stream\n")
                s.close()
                return
            s.sendall(b"OK\n")
            w[1] = s
            w[0].set()
        else:
            s.sendall(b"ERR unbekannt\n")
            s.close()
    except Exception as e:
        log("FEHLER", repr(e))


def local_conn(c):
    ctl = phone["ctl"]
    if ctl is None:
        c.close()
        return
    next_sid[0] += 1
    sid = str(next_sid[0])
    ev = threading.Event()
    waits[sid] = [ev, None]
    send(ctl, "OPEN " + sid)
    ok = ev.wait(20)
    d = waits.pop(sid)[1]
    if not ok or d is None:
        log("kein Stream", sid)
        c.close()
        return
    log("Stream", sid)
    relay(c, d)


def local_loop():
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", 47811))
    srv.listen(8)
    while True:
        c, _ = srv.accept()
        threading.Thread(target=local_conn, args=(c,), daemon=True).start()


threading.Thread(target=local_loop, daemon=True).start()
srv = socket.socket()
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("0.0.0.0", 47800))
srv.listen(16)
log("Hub läuft")
while True:
    raw, addr = srv.accept()
    threading.Thread(target=serve, args=(raw,), daemon=True).start()
