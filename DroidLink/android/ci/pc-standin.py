#!/usr/bin/env python3
"""Stand-in for "PC freigeben" (DroidLink.exe --share, windows/Desk.cs) in the emulator test.

Speaks the same protocol with the DroidLink app: TLS on port 50510, "DESK 1 …" with PIN 123456 and a token, then
messages [type u8][length u32][payload]. Sends a test picture (in parts, the next one after the app's ACK), the cursor,
two monitors and a 440 Hz tone (PCM or IMA ADPCM, as the app asks in CONFIG). Everything the app sends goes to pc.log
in readable form ("MOVE x y", "BUTTON b down", "TEXT …", "CONFIG …", "ACK n", …).
Files in OUT: "pc-info" → the PC reports a disconnected remote desktop session (INFO 2) until ACTION 1 comes.
"""
import math
import os
import select
import socket
import ssl
import struct
import sys
import threading
import time

OUT = sys.argv[1]
JPEG = open(sys.argv[2], "rb").read()
PIN = "123456"
DESK_ID = "0123456789abcdef"
NAME = "CI-PC"
tokens = {}
log_lock = threading.Lock()

ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
ctx.load_cert_chain(os.path.join(OUT, "pc-cert.pem"), os.path.join(OUT, "pc-key.pem"))


def log(*a):
    with log_lock:
        with open(os.path.join(OUT, "pc.log"), "a", encoding="utf-8") as f:
            print(time.strftime("%H:%M:%S"), *a, file=f, flush=True)


def readline(s):
    b = b""
    while True:
        c = s.recv(1)
        if not c:
            return None
        if c == b"\n":
            return b.decode("utf-8").rstrip("\r")
        b += c


def msg(t, payload):
    return struct.pack(">BI", t, len(payload)) + payload


STEPS = [7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130,
         143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282,
         1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
         9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767]
INDEX = [-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8]


def adpcm_encode(st, sample):
    step = STEPS[st[1]]
    diff = sample - st[0]
    code = 0
    if diff < 0:
        code, diff = 8, -diff
    delta = step >> 3
    if diff >= step:
        code |= 4; diff -= step; delta += step
    if diff >= step >> 1:
        code |= 2; diff -= step >> 1; delta += step >> 1
    if diff >= step >> 2:
        code |= 1; delta += step >> 2
    st[0] = max(-32768, min(32767, st[0] - delta if code & 8 else st[0] + delta))
    st[1] = max(0, min(88, st[1] + INDEX[code]))
    return code


class Session:
    """One thread, select-based (an SSL socket must not be read and written from two threads at once)."""

    def __init__(self, s, via):
        self.s = s
        self.via = via
        self.acked = 0
        self.sent = 0
        self.fps = 0
        self.codec = 0
        self.fmt = None
        self.woken = False
        self.last_info = None
        self.phase = 0.0
        self.l = [0, 0]
        self.r = [0, 0]
        self.next_frame = 0.0
        self.next_audio = 0.0

    def picture(self, now):
        info = os.path.exists(os.path.join(OUT, "pc-info")) and not self.woken
        if info != self.last_info:
            self.last_info = info
            text = "Die Windows-Sitzung ist getrennt (Remotedesktop geschlossen). „Bildschirm wecken“ holt sie an die Konsole." if info else ""
            self.s.sendall(msg(1, bytes([2 if info else 0]) + text.encode()))
        if self.fps <= 0 or info or self.sent - self.acked >= 2 or now < self.next_frame:
            return
        self.sent += 1
        self.next_frame = now + 1.0 / min(self.fps, 10)
        cx = int(32767 + 20000 * math.sin(self.sent / 5))
        self.s.sendall(msg(4, struct.pack(">HHB", cx, 30000, 1)))
        for off in range(0, len(JPEG), 16384):
            self.s.sendall(msg(3, struct.pack(">III", self.sent, len(JPEG), off) + JPEG[off:off + 16384]))

    def sound(self, now):
        if self.codec == 0 or now < self.next_audio:
            return
        if self.fmt != self.codec:
            self.fmt = self.codec
            self.s.sendall(msg(5, struct.pack(">IBB", 48000, 2, self.fmt)))
        self.next_audio = max(self.next_audio + 0.02, now - 0.1)
        samples = []
        for _ in range(960):  # 20 ms
            samples.append(int(9000 * math.sin(self.phase)))
            self.phase += 2 * math.pi * 440 / 48000
        if self.fmt == 2:
            head = struct.pack(">hBhB", self.l[0], self.l[1], self.r[0], self.r[1])
            data = head + bytes(adpcm_encode(self.l, v) | (adpcm_encode(self.r, v) << 4) for v in samples)
        else:
            data = b"".join(struct.pack("<hh", v, v) for v in samples)
        self.s.sendall(msg(6, data))

    def run(self):
        self.s.sendall(msg(2, struct.pack(">HHBB", 1920, 1080, 0, 2)))
        buf = b""
        try:
            while True:
                ready = self.s.pending() or select.select([self.s], [], [], 0.005)[0]
                if ready:
                    data = self.s.recv(65536)
                    if not data:
                        break
                    buf += data
                while len(buf) >= 5:
                    t, n = struct.unpack(">BI", buf[:5])
                    if len(buf) < 5 + n:
                        break
                    p = buf[5:5 + n]
                    buf = buf[5 + n:]
                    self.handle(t, p)
                now = time.time()
                self.sound(now)
                self.picture(now)
        except Exception as e:
            log("ENDE", repr(e))
        log("GETRENNT", self.via)

    def handle(self, t, p):
        if t == 1:
            log("MOVE", *struct.unpack(">HH", p))
        elif t == 2:
            log("BUTTON", p[0], p[1])
        elif t == 3:
            log("WHEEL", *struct.unpack(">hh", p))
        elif t == 4:
            vk, down = struct.unpack(">HB", p)
            log("KEY", vk, down)
        elif t == 5:
            log("TEXT", p.decode("utf-8"))
        elif t == 6:
            edge, q, fps, codec, mon = struct.unpack(">HBBBB", p)
            self.fps, self.codec = fps, codec
            log("CONFIG", edge, q, fps, codec, mon, self.via)
        elif t == 7:
            self.acked = max(self.acked, struct.unpack(">I", p)[0])
            if self.acked % 10 == 1:
                log("ACK", self.acked, self.via)
        elif t == 8:
            self.s.sendall(msg(7, p))
        elif t == 9:
            log("REL", *struct.unpack(">hh", p))
        elif t == 10:
            log("ACTION", p[0])
            if p[0] == 1:
                self.woken = True
        else:
            log("UNBEKANNT", t, len(p))


def serve(raw, addr):
    via = "server" if addr[0] == "127.0.0.2" else "wlan"  # the hub stand-in connects from 127.0.0.2
    try:
        s = ctx.wrap_socket(raw, server_side=True)
        line = readline(s)
        if not line:
            return
        p = line.split(" ")
        if p[0] != "DESK" or len(p) < 4:
            s.sendall(b"ERR unbekannt\n")
            return
        phone, token, name = p[2], p[3], " ".join(p[4:])
        if token != "-" and tokens.get(phone) == token:
            log("TOKEN OK", name, via)
        else:
            tries = 5
            while True:
                s.sendall(f"PIN {tries}\n".encode())
                l = readline(s)
                if l is None:
                    return
                if l == "PIN " + PIN:
                    token = os.urandom(24).hex()
                    tokens[phone] = token
                    log("PIN OK", name, via)
                    break
                log("PIN FALSCH", l)
                tries -= 1
                if tries == 0:
                    s.sendall(b"ERR Falsche PIN.\n")
                    return
        s.sendall(f"OK {DESK_ID} {token} {NAME}\n".encode())
        Session(s, via).run()
    except Exception as e:
        log("FEHLER", repr(e))


srv = socket.socket()
srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(("0.0.0.0", 50510))
srv.listen(8)
log("PC läuft")
while True:
    raw, addr = srv.accept()
    threading.Thread(target=serve, args=(raw, addr), daemon=True).start()
