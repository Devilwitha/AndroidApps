// DroidLink – "PC steuern": the DroidLink app on the phone shows this PC's screen, controls it with touch and keyboard
// and plays the PC's sound. Runs as "DroidLink.exe --share" in the background (also at Windows logon).
//
// Two ways in:
//  - same network: TLS on TCP port 50510. The app finds the PC with UDP "DROIDLINK-PC?" to port 50511, answer
//    "DROIDLINK-PC|<pc-id>|<port>|<name>".
//  - from anywhere: through the remote access server (Remote.cs). This PC keeps a HOST connection to the server; the
//    phone asks the server (DESK) for a raw connection to it. Inside runs the same TLS as in the network, so the server
//    only passes bytes on.
//
// Protocol version 1, TLS with this PC's own self-signed key (share-cert.pfx; the app pins it at the first pairing).
// The first line from the app is answered with one line:
//   DESK 1 <phone-id> <token|-> <phone-name>  → OK <pc-id> <token> <pc-name> | PIN <tries left> | ERR <text>
//   PIN <digits>                               (after "PIN …") → OK … | PIN <tries left> | ERR <text>
//   ADMIN 1 <key> <command>                    only from this PC: STATUS | NEWPIN | REMOVE <phone-id> | KICK | STOP
// After OK both sides send messages [type u8][length u32][payload], big-endian:
//   PC → app:  INFO 1      [code u8][UTF-8 text]   code: see Info* (0 = all fine again)
//              SCREEN 2    [width u16][height u16][monitor u8][monitors u8]   size of the shown monitor in pixels
//              FRAME 3     [seq u32][total u32][offset u32][part of the JPEG]  parts of one frame come in order
//              CURSOR 4    [x u16][y u16][visible u8]   0..65535 across the shown monitor
//              AUDIOFMT 5  [rate u32][channels u8][codec u8]   codec 1 = PCM s16le, 2 = IMA ADPCM (Adpcm below)
//              AUDIO 6     [data]
//              PONG 7      [value u32]
//   app → PC:  MOVE 1      [x u16][y u16]   absolute, 0..65535 across the shown monitor
//              BUTTON 2    [button u8: 0 left, 1 right, 2 middle][down u8]
//              WHEEL 3     [vertical i16][horizontal i16]   120 = one notch
//              KEY 4       [Windows virtual-key code u16][down u8]
//              TEXT 5      [UTF-8]
//              CONFIG 6    [longer edge u16, 0 = full][JPEG quality u8][fps u8, 0 = no pictures][codec u8, 0 = no sound][monitor u8]
//              ACK 7       [seq u32]   after the last part of a frame; at most two frames are on the way
//              PING 8      [value u32]
//              REL 9       [dx i16][dy i16]   relative move in pixels of the PC screen (touchpad mode)
//              ACTION 10   [u8]   1 = bring this Windows session to the console (tscon), 2 = lock the PC
// The app mirrors all of this in DeskProtocol.kt.
//
// Written for the C# 5 compiler of the .NET Framework (no newer syntax).

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace DroidLink
{
    /// <summary>Constants and message helpers of "PC steuern" (same values as DeskProtocol.kt).</summary>
    static class DeskProto
    {
        public const int Port = 50510, DiscoveryPort = 50511;
        public const string Hello = "DROIDLINK-PC";
        public const byte SInfo = 1, SScreen = 2, SFrame = 3, SCursor = 4, SAudioFmt = 5, SAudio = 6, SPong = 7;
        public const byte CMove = 1, CButton = 2, CWheel = 3, CKey = 4, CText = 5, CConfig = 6, CAck = 7, CPing = 8, CRel = 9, CAction = 10;
        /// <summary>INFO codes: fine, no picture, disconnected remote desktop session (ACTION 1 helps), no sound, locked.</summary>
        public const byte InfoOk = 0, InfoNoScreen = 1, InfoDisconnected = 2, InfoNoSound = 3, InfoLocked = 4;
        public const byte CodecOff = 0, CodecPcm = 1, CodecAdpcm = 2;
        public const byte ActConsole = 1, ActLock = 2;
        public const int FramePart = 16384;
        public const int MaxMessage = 1 << 20;

        public static byte[] Msg(byte type, byte[] payload)
        {
            var b = new byte[5 + payload.Length];
            b[0] = type;
            PutU32(b, 1, payload.Length);
            Buffer.BlockCopy(payload, 0, b, 5, payload.Length);
            return b;
        }

        public static void PutU16(byte[] b, int i, int v) { b[i] = (byte)(v >> 8); b[i + 1] = (byte)v; }
        public static void PutU32(byte[] b, int i, int v) { b[i] = (byte)(v >> 24); b[i + 1] = (byte)(v >> 16); b[i + 2] = (byte)(v >> 8); b[i + 3] = (byte)v; }
        public static int U16(byte[] b, int i) { return b[i] << 8 | b[i + 1]; }
        public static int I16(byte[] b, int i) { return (short)(b[i] << 8 | b[i + 1]); }
        public static int U32(byte[] b, int i) { return b[i] << 24 | b[i + 1] << 16 | b[i + 2] << 8 | b[i + 3]; }

        public static byte[] Info(byte code, string text)
        {
            var t = Encoding.UTF8.GetBytes(text ?? "");
            var p = new byte[1 + t.Length];
            p[0] = code;
            Buffer.BlockCopy(t, 0, p, 1, t.Length);
            return Msg(SInfo, p);
        }

        public static byte[] Screen(int w, int h, int monitor, int count)
        {
            var p = new byte[6];
            PutU16(p, 0, w); PutU16(p, 2, h); p[4] = (byte)monitor; p[5] = (byte)count;
            return Msg(SScreen, p);
        }

        public static byte[] Cursor(int x, int y, bool visible)
        {
            var p = new byte[5];
            PutU16(p, 0, x); PutU16(p, 2, y); p[4] = (byte)(visible ? 1 : 0);
            return Msg(SCursor, p);
        }

        public static byte[] AudioFormat(int rate, int channels, int codec)
        {
            var p = new byte[6];
            PutU32(p, 0, rate); p[4] = (byte)channels; p[5] = (byte)codec;
            return Msg(SAudioFmt, p);
        }

        public static byte[] FramePartMsg(int seq, byte[] jpeg, int offset, int count)
        {
            var p = new byte[12 + count];
            PutU32(p, 0, seq); PutU32(p, 4, jpeg.Length); PutU32(p, 8, offset);
            Buffer.BlockCopy(jpeg, offset, p, 12, count);
            return Msg(SFrame, p);
        }

        // ---- what the app sends (the self-test plays the app with these; DeskProtocol.kt builds the same bytes)

        public static int Norm(double v) { return (int)Math.Round(Math.Max(0, Math.Min(1, v)) * 65535); }

        public static byte[] Move(double x, double y) { var p = new byte[4]; PutU16(p, 0, Norm(x)); PutU16(p, 2, Norm(y)); return Msg(CMove, p); }
        public static byte[] Button(int button, bool down) { return Msg(CButton, new[] { (byte)button, (byte)(down ? 1 : 0) }); }
        public static byte[] Wheel(int v, int h) { var p = new byte[4]; PutU16(p, 0, v & 0xFFFF); PutU16(p, 2, h & 0xFFFF); return Msg(CWheel, p); }
        public static byte[] Key(int vk, bool down) { var p = new byte[3]; PutU16(p, 0, vk); p[2] = (byte)(down ? 1 : 0); return Msg(CKey, p); }
        public static byte[] Text(string t) { return Msg(CText, Encoding.UTF8.GetBytes(t)); }
        public static byte[] Config(int edge, int quality, int fps, int codec, int monitor)
        {
            var p = new byte[6];
            PutU16(p, 0, edge); p[2] = (byte)quality; p[3] = (byte)fps; p[4] = (byte)codec; p[5] = (byte)monitor;
            return Msg(CConfig, p);
        }
        public static byte[] Ack(int seq) { var p = new byte[4]; PutU32(p, 0, seq); return Msg(CAck, p); }
        public static byte[] Ping(int v) { var p = new byte[4]; PutU32(p, 0, v); return Msg(CPing, p); }
        public static byte[] Rel(int dx, int dy) { var p = new byte[4]; PutU16(p, 0, dx & 0xFFFF); PutU16(p, 2, dy & 0xFFFF); return Msg(CRel, p); }
        public static byte[] Action(int a) { return Msg(CAction, new[] { (byte)a }); }

        /// <summary>Reads one message (type, payload); null at the end of the stream.</summary>
        public static byte[] Read(Stream s, out byte type)
        {
            var head = new byte[5];
            type = 0;
            if (!ReadFully(s, head, 5)) return null;
            type = head[0];
            int len = U32(head, 1);
            if (len < 0 || len > MaxMessage) throw new IOException("Nachricht zu groß (" + len + ")");
            var p = new byte[len];
            if (!ReadFully(s, p, len)) return null;
            return p;
        }

        public static bool ReadFully(Stream s, byte[] b, int count)
        {
            int off = 0;
            while (off < count)
            {
                int n = s.Read(b, off, count - off);
                if (n <= 0) return false;
                off += n;
            }
            return true;
        }

        /// <summary>"DROIDLINK-PC|id|port|name".</summary>
        public static string DiscoveryAnswer(string pcId, int port, string name) { return Hello + "|" + pcId + "|" + port + "|" + name; }
    }

    /// <summary>
    /// IMA ADPCM, 4 bits per sample (a quarter of PCM) for the sound over slow connections. Block for stereo:
    /// [left predictor i16][left index u8][right predictor i16][right index u8], then one byte per frame (low nibble
    /// left, high nibble right). Every block carries the state, so a lost block does not spoil the following ones.
    /// </summary>
    static class Adpcm
    {
        static readonly int[] Steps =
        {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
            157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552,
            1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
            12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        };
        static readonly int[] IndexStep = { -1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8 };

        public class State { public int Predictor, Index; }

        static int Clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }

        public static int Encode(State s, int sample)
        {
            int step = Steps[s.Index], diff = sample - s.Predictor, code = 0;
            if (diff < 0) { code = 8; diff = -diff; }
            int delta = step >> 3;
            if (diff >= step) { code |= 4; diff -= step; delta += step; }
            if (diff >= step >> 1) { code |= 2; diff -= step >> 1; delta += step >> 1; }
            if (diff >= step >> 2) { code |= 1; delta += step >> 2; }
            s.Predictor = Clamp((code & 8) != 0 ? s.Predictor - delta : s.Predictor + delta, -32768, 32767);
            s.Index = Clamp(s.Index + IndexStep[code], 0, 88);
            return code;
        }

        public static int Decode(State s, int code)
        {
            int step = Steps[s.Index], delta = step >> 3;
            if ((code & 4) != 0) delta += step;
            if ((code & 2) != 0) delta += step >> 1;
            if ((code & 1) != 0) delta += step >> 2;
            s.Predictor = Clamp((code & 8) != 0 ? s.Predictor - delta : s.Predictor + delta, -32768, 32767);
            s.Index = Clamp(s.Index + IndexStep[code], 0, 88);
            return s.Predictor;
        }

        /// <summary>Interleaved stereo samples → one block.</summary>
        public static byte[] EncodeStereo(short[] pcm, int frames, State l, State r)
        {
            var b = new byte[6 + frames];
            DeskProto.PutU16(b, 0, l.Predictor & 0xFFFF); b[2] = (byte)l.Index;
            DeskProto.PutU16(b, 3, r.Predictor & 0xFFFF); b[5] = (byte)r.Index;
            for (int i = 0; i < frames; i++) b[6 + i] = (byte)(Encode(l, pcm[2 * i]) | Encode(r, pcm[2 * i + 1]) << 4);
            return b;
        }

        public static short[] DecodeStereo(byte[] b)
        {
            var l = new State { Predictor = DeskProto.I16(b, 0), Index = Clamp(b[2], 0, 88) };
            var r = new State { Predictor = DeskProto.I16(b, 3), Index = Clamp(b[5], 0, 88) };
            int frames = b.Length - 6;
            var pcm = new short[frames * 2];
            for (int i = 0; i < frames; i++)
            {
                pcm[2 * i] = (short)Decode(l, b[6 + i] & 15);
                pcm[2 * i + 1] = (short)Decode(r, b[6 + i] >> 4);
            }
            return pcm;
        }
    }

    /// <summary>A paired phone: may connect without the PIN (with its token).</summary>
    class DeskPhone
    {
        public string Id, TokenHash, Name;
    }

    /// <summary>
    /// The host of "PC steuern": TLS server in the network, discovery, optional connection to the remote access
    /// server, PIN and paired phones (share.txt in %LOCALAPPDATA%\DroidLink).
    /// </summary>
    class DeskHost : IDisposable
    {
        public readonly string Dir;
        public int Port { get; private set; }
        public string PcId { get; private set; }
        public string Pin { get; private set; }
        public string Fingerprint { get; private set; }
        public string Name { get; private set; }
        /// <summary>Remote access server ("host:port") or null; with <see cref="HubLocal"/> it runs on this PC.</summary>
        public string HubAddress;
        public bool HubLocal;
        /// <summary>Pinned key of the server (empty: the one saved in share.txt, or remember it at the first contact).</summary>
        public string HubFingerprint = "";
        public string HubId, HubSecret;
        public string HubState { get { var l = hubLink; return l == null ? "" : l.State; } }
        string savedHubFp = "";
        /// <summary>Discovery answers (off in the self-test, which runs beside a real "--share").</summary>
        public bool Discovery = true;

        readonly Action<string> log;
        readonly object sync = new object();
        readonly Dictionary<string, DeskPhone> phones = new Dictionary<string, DeskPhone>();
        readonly List<DeskSession> sessions = new List<DeskSession>();
        string adminKey;
        X509Certificate2 cert;
        TcpListener listener;
        UdpClient udp;
        DeskHubLink hubLink;
        int wrongPins;
        DateTime lockedUntil = DateTime.MinValue;
        public readonly ManualResetEvent Stopped = new ManualResetEvent(false);
        volatile bool stopped;

        public DeskHost(string dir, int port, Action<string> log)
        {
            Dir = dir;
            Port = port;
            this.log = log ?? (s => { });
            Name = Remote.CleanName(Environment.MachineName, "PC");
        }

        public static string StateFile(string dir) { return Path.Combine(dir, "share.txt"); }

        public void Start()
        {
            Directory.CreateDirectory(Dir);
            Load();
            cert = Remote.LoadOrCreateCert(Dir, "share-cert.pfx", "CN=DroidLink PC");
            Fingerprint = Remote.Fingerprint(cert);
            try
            {
                listener = new TcpListener(IPAddress.IPv6Any, Port);
                listener.Server.DualMode = true;
                listener.Start();
            }
            catch (SocketException e)
            {
                if (e.SocketErrorCode == SocketError.AddressAlreadyInUse) throw new Exception("Port " + Port + " ist belegt – läuft „PC freigeben“ schon?");
                listener = new TcpListener(IPAddress.Any, Port);
                listener.Start();
            }
            Port = ((IPEndPoint)listener.LocalEndpoint).Port;
            lock (sync) Save();
            new Thread(AcceptLoop) { IsBackground = true, Name = "desk-accept" }.Start();
            if (Discovery)
            {
                try
                {
                    udp = new UdpClient(new IPEndPoint(IPAddress.Any, DeskProto.DiscoveryPort));
                    new Thread(DiscoveryLoop) { IsBackground = true, Name = "desk-discovery" }.Start();
                }
                catch (Exception e) { log("Suche im WLAN nicht möglich (UDP " + DeskProto.DiscoveryPort + "): " + e.Message); }
            }
            if (HubAddress != null)
            {
                if (string.IsNullOrEmpty(HubFingerprint)) HubFingerprint = savedHubFp;
                hubLink = new DeskHubLink(this, HubAddress, HubLocal, HubFingerprint, HubId, HubSecret, log);
                hubLink.Start();
            }
        }

        /// <summary>The server's key at the first contact: remembered in share.txt (the settings belong to the window).</summary>
        public void HubKeyPinned(string fp)
        {
            lock (sync) { savedHubFp = fp; Save(); }
        }

        public void Dispose()
        {
            if (stopped) return;
            stopped = true;
            try { listener.Stop(); } catch { }
            if (udp != null) try { udp.Close(); } catch { }
            if (hubLink != null) hubLink.Dispose();
            List<DeskSession> all;
            lock (sync) all = sessions.ToList();
            foreach (var s in all) s.Close();
            Stopped.Set();
        }

        // ------------------------------------------------------------ state (share.txt)

        void Load()
        {
            string f = StateFile(Dir);
            if (File.Exists(f))
            {
                foreach (var line in File.ReadAllLines(f, Encoding.UTF8))
                {
                    var p = line.Split(' ');
                    try
                    {
                        if (p[0] == "id" && p.Length >= 2) PcId = p[1];
                        else if (p[0] == "pin" && p.Length >= 2) Pin = p[1];
                        else if (p[0] == "admin" && p.Length >= 2) adminKey = p[1];
                        else if (p[0] == "hubfp" && p.Length >= 2) savedHubFp = p[1];
                        else if (p[0] == "phone" && p.Length >= 3) phones[p[1]] = new DeskPhone { Id = p[1], TokenHash = p[2], Name = Remote.Rest(line, 3) };
                    }
                    catch { }
                }
            }
            if (string.IsNullOrEmpty(PcId)) PcId = Remote.RandomHex(8);
            if (string.IsNullOrEmpty(Pin)) Pin = NewPinText();
            if (string.IsNullOrEmpty(adminKey)) adminKey = Remote.RandomHex(16);
        }

        /// <summary>Call inside lock (sync).</summary>
        void Save()
        {
            var lines = new List<string> { "port " + Port, "id " + PcId, "pin " + Pin, "admin " + adminKey };
            if (savedHubFp.Length > 0) lines.Add("hubfp " + savedHubFp);
            foreach (var p in phones.Values) lines.Add("phone " + p.Id + " " + p.TokenHash + " " + p.Name);
            string f = StateFile(Dir), tmp = f + ".tmp";
            File.WriteAllLines(tmp, lines, Encoding.UTF8);
            if (File.Exists(f)) File.Replace(tmp, f, null); else File.Move(tmp, f);
        }

        static string NewPinText()
        {
            var b = new byte[4];
            using (var r = System.Security.Cryptography.RandomNumberGenerator.Create()) r.GetBytes(b);
            return ((BitConverter.ToUInt32(b, 0) % 900000) + 100000).ToString();
        }

        public void NewPin()
        {
            lock (sync) { Pin = NewPinText(); wrongPins = 0; Save(); }
            log("Neue PIN für „PC steuern“.");
        }

        public bool RemovePhone(string id)
        {
            DeskSession[] kick;
            lock (sync)
            {
                if (!phones.Remove(id ?? "")) return false;
                Save();
                kick = sessions.Where(s => s.PhoneId == id).ToArray();
            }
            foreach (var s in kick) s.Close();
            return true;
        }

        public List<string> StatusLines()
        {
            lock (sync)
            {
                var r = new List<string> { "SHARE " + Port + " " + Pin + " " + PcId + " " + Fingerprint };
                var hs = HubState;
                if (HubAddress != null) r.Add("HUB " + HubAddress + " " + (hs.Length > 0 ? hs : "…"));
                foreach (var p in phones.Values) r.Add("PHONE " + p.Id + " " + p.Name);
                foreach (var s in sessions) r.Add("SESSION " + s.PhoneId + " " + s.Via + " " + s.PhoneName);
                return r;
            }
        }

        // ------------------------------------------------------------ connections

        void AcceptLoop()
        {
            while (!stopped)
            {
                TcpClient c;
                try { c = listener.AcceptTcpClient(); }
                catch { if (stopped) return; Thread.Sleep(200); continue; }
                new Thread(() =>
                {
                    var ep = (IPEndPoint)c.Client.RemoteEndPoint;
                    var addr = ep.Address.IsIPv4MappedToIPv6 ? ep.Address.MapToIPv4() : ep.Address;
                    c.NoDelay = true;
                    try { c.SendBufferSize = 256 * 1024; } catch { }
                    Serve(c.GetStream(), addr.ToString(), IPAddress.IsLoopback(addr), c);
                }) { IsBackground = true, Name = "desk-conn" }.Start();
            }
        }

        /// <summary>One connection (from the network or through the remote access server): TLS, pairing, then the session.</summary>
        public void Serve(Stream raw, string via, bool local, IDisposable owner)
        {
            SslStream s = null;
            try
            {
                s = new SslStream(raw, false);
                s.ReadTimeout = 30000;
                s.AuthenticateAsServer(cert, false, SslProtocols.Tls12, false);
                string line = Remote.ReadLine(s);
                if (line == null) return;
                var p = line.Split(' ');
                if (p.Length >= 4 && p[0] == "ADMIN" && p[1] == "1")
                {
                    Admin(s, p, local);
                    return;
                }
                if (p.Length < 4 || p[0] != "DESK") { Remote.WriteLine(s, "ERR Unbekannt."); return; }
                if (p[1] != "1") { Remote.WriteLine(s, "ERR Bitte DroidLink aktualisieren (App und DroidLink.exe)."); return; }
                string phoneId = p[2].ToLowerInvariant(), token = p[3], name = Remote.CleanName(Remote.Rest(line, 4), "Handy");
                if (!Remote.IsHex(phoneId, 8, 64)) { Remote.WriteLine(s, "ERR Format"); return; }
                string newToken = Authorize(s, phoneId, token, name, via);
                if (newToken == null) return;
                Remote.WriteLine(s, "OK " + PcId + " " + newToken + " " + Name);
                s.ReadTimeout = 120000; // the app pings every 5 s
                var session = new DeskSession(this, s, owner, phoneId, name, via, log);
                DeskSession[] old;
                lock (sync)
                {
                    old = sessions.Where(x => x.PhoneId == phoneId).ToArray();
                    sessions.Add(session);
                }
                foreach (var o in old) o.Close(); // the same phone again (new network): the old connection is dead
                log("● " + name + " steuert diesen PC (" + via + ")");
                session.Run();
                lock (sync) sessions.Remove(session);
                log("○ " + name + " getrennt");
            }
            catch (AuthenticationException) { }
            catch (IOException) { }
            catch (ObjectDisposedException) { }
            catch (Exception e) { log("Verbindung von " + via + ": " + e.Message); }
            finally
            {
                if (s != null) try { s.Dispose(); } catch { }
                if (owner != null) try { owner.Dispose(); } catch { }
            }
        }

        /// <summary>Token or PIN; returns the token for the phone, or null (answer already sent).</summary>
        string Authorize(SslStream s, string phoneId, string token, string name, string via)
        {
            lock (sync)
            {
                DeskPhone known;
                if (token != "-" && phones.TryGetValue(phoneId, out known) && known.TokenHash == Remote.Sha256Hex(token))
                {
                    if (known.Name != name) { known.Name = name; Save(); }
                    return token;
                }
            }
            int tries = 5;
            while (true)
            {
                lock (sync)
                {
                    if (DateTime.UtcNow < lockedUntil)
                    {
                        Remote.WriteLine(s, "ERR Zu viele falsche PINs – in einer Minute noch einmal versuchen.");
                        return null;
                    }
                }
                Remote.WriteLine(s, "PIN " + tries);
                s.ReadTimeout = 600000; // the person looks for the PIN first
                string l = Remote.ReadLine(s);
                if (l == null || !l.StartsWith("PIN ")) return null;
                string pin = new string(l.Substring(4).Where(char.IsDigit).ToArray());
                lock (sync)
                {
                    if (pin == Pin)
                    {
                        wrongPins = 0;
                        string t = Remote.RandomHex(24);
                        phones[phoneId] = new DeskPhone { Id = phoneId, TokenHash = Remote.Sha256Hex(t), Name = name };
                        Save();
                        log("✓ Handy „" + name + "“ mit der PIN gekoppelt (" + via + ")");
                        return t;
                    }
                    wrongPins++;
                    log("✗ Falsche PIN von „" + name + "“ (" + via + ")");
                    if (wrongPins >= 10) { lockedUntil = DateTime.UtcNow.AddMinutes(1); wrongPins = 0; }
                }
                Thread.Sleep(1000);
                if (--tries <= 0) { Remote.WriteLine(s, "ERR Falsche PIN."); return null; }
            }
        }

        void Admin(SslStream s, string[] p, bool local)
        {
            if (!local || p[2] != adminKey) { Remote.WriteLine(s, "ERR Nur auf diesem PC."); return; }
            string cmd = p[3].ToUpperInvariant(), arg = p.Length > 4 ? p[4] : "";
            switch (cmd)
            {
                case "STATUS":
                    foreach (var l in StatusLines()) Remote.WriteLine(s, l);
                    Remote.WriteLine(s, "END");
                    break;
                case "NEWPIN":
                    NewPin();
                    Remote.WriteLine(s, "OK " + Pin);
                    break;
                case "REMOVE":
                    Remote.WriteLine(s, RemovePhone(arg.ToLowerInvariant()) ? "OK" : "ERR Unbekannt: " + arg);
                    break;
                case "KICK":
                    {
                        DeskSession[] all;
                        lock (sync) all = sessions.ToArray();
                        foreach (var x in all) x.Close();
                        Remote.WriteLine(s, "OK " + all.Length);
                        break;
                    }
                case "STOP":
                    Remote.WriteLine(s, "OK");
                    log("„PC freigeben“ wird beendet.");
                    new Thread(Dispose) { IsBackground = true }.Start();
                    break;
                default:
                    Remote.WriteLine(s, "ERR Befehl unbekannt");
                    break;
            }
        }

        void DiscoveryLoop()
        {
            while (!stopped)
            {
                try
                {
                    var from = new IPEndPoint(IPAddress.Any, 0);
                    var data = udp.Receive(ref from);
                    if (Encoding.ASCII.GetString(data).Trim() != DeskProto.Hello + "?") continue;
                    var answer = Encoding.UTF8.GetBytes(DeskProto.DiscoveryAnswer(PcId, Port, Name));
                    udp.Send(answer, answer.Length, from);
                }
                catch { if (stopped) return; Thread.Sleep(200); }
            }
        }

        // ------------------------------------------------------------ the running "--share" on this PC (GUI, command line)

        /// <summary>Sends an ADMIN command to "--share" on this PC. Lines of the answer (STATUS ends with END).</summary>
        public static List<string> AdminCommand(string dir, string command)
        {
            string key = null;
            int port = DeskProto.Port;
            if (!File.Exists(StateFile(dir))) throw new Exception("„PC freigeben“ wurde auf diesem PC noch nicht gestartet.");
            foreach (var line in File.ReadAllLines(StateFile(dir)))
            {
                if (line.StartsWith("admin ")) key = line.Substring(6).Trim();
                if (line.StartsWith("port ")) int.TryParse(line.Substring(5).Trim(), out port);
            }
            TcpClient tcp;
            try { tcp = Remote.Connect("127.0.0.1", port, 3000); }
            catch { throw new Exception("„PC freigeben“ läuft nicht."); }
            using (tcp)
            using (var s = new SslStream(tcp.GetStream(), false, (a, b, c, d) => true))
            {
                tcp.ReceiveTimeout = 15000;
                s.AuthenticateAsClient("localhost", null, SslProtocols.Tls12, false);
                Remote.WriteLine(s, "ADMIN 1 " + key + " " + command);
                var r = new List<string>();
                string l;
                while ((l = Remote.ReadLine(s)) != null)
                {
                    if (l == "END") break;
                    r.Add(l);
                    if (!command.StartsWith("STATUS")) break;
                }
                return r;
            }
        }

        public static bool Running(string dir)
        {
            try { AdminCommand(dir, "STATUS"); return true; }
            catch { return false; }
        }

        public static void StartProcess()
        {
            Process.Start(new ProcessStartInfo(Application.ExecutablePath, "--share") { UseShellExecute = false, CreateNoWindow = true });
        }

        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        const string RunValue = "DroidLink PC freigeben";

        public static bool Autostart
        {
            get
            {
                using (var k = Microsoft.Win32.Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue(RunValue) != null;
            }
            set
            {
                using (var k = Microsoft.Win32.Registry.CurrentUser.CreateSubKey(RunKey))
                {
                    if (value) k.SetValue(RunValue, "\"" + Application.ExecutablePath + "\" --share");
                    else if (k.GetValue(RunValue) != null) k.DeleteValue(RunValue);
                }
            }
        }

        /// <summary>Firewall rule for DroidLink.exe (TCP 50510 and the UDP search; asks for administrator rights).</summary>
        public static bool OpenFirewall()
        {
            try
            {
                var p = Process.Start(new ProcessStartInfo("netsh",
                    "advfirewall firewall add rule name=\"DroidLink PC freigeben\" dir=in action=allow program=\"" + Application.ExecutablePath + "\" enable=yes")
                { UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden });
                p.WaitForExit(30000);
                return p.ExitCode == 0;
            }
            catch { return false; }
        }
    }

    /// <summary>
    /// This PC's HOST connection to the remote access server: the server asks for a stream (OPEN), the PC opens a data
    /// connection (HDATA) and serves "PC steuern" inside it, like a connection from the network.
    /// </summary>
    class DeskHubLink : IDisposable
    {
        readonly DeskHost desk;
        readonly string host, id, secret;
        readonly int port;
        readonly bool local;
        readonly Action<string> log;
        string fingerprint;
        volatile bool stopped;
        volatile TcpClient control;
        public volatile string State = "";

        public DeskHubLink(DeskHost desk, string address, bool local, string fingerprint, string id, string secret, Action<string> log)
        {
            this.desk = desk;
            Remote.ParseAddress(address, out host, out port);
            this.local = local;
            this.fingerprint = fingerprint ?? "";
            this.id = id;
            this.secret = secret;
            this.log = log;
        }

        public void Start() { new Thread(Loop) { IsBackground = true, Name = "desk-hub" }.Start(); }

        public void Dispose()
        {
            stopped = true;
            var c = control;
            if (c != null) try { c.Close(); } catch { }
        }

        SslStream Open(out TcpClient tcp)
        {
            tcp = Remote.Connect(host, port, 10000);
            tcp.ReceiveTimeout = 60000;
            tcp.SendTimeout = 60000;
            bool changed = false;
            var s = new SslStream(tcp.GetStream(), false, (snd, certificate, chain, errors) =>
            {
                if (local) return true;
                string fp = Remote.Fingerprint(certificate);
                if (fingerprint.Length == 0 || fp.StartsWith(fingerprint.ToUpperInvariant().Replace(" ", "")))
                {
                    if (fingerprint != fp)
                    {
                        fingerprint = fp;
                        desk.HubKeyPinned(fp);
                    }
                    return true;
                }
                changed = true;
                return false;
            });
            try { s.AuthenticateAsClient(host, null, SslProtocols.Tls12, false); }
            catch (AuthenticationException)
            {
                tcp.Close();
                if (changed) throw new Exception("Der Server hat einen anderen Schlüssel als beim ersten Mal.");
                throw;
            }
            return s;
        }

        void Loop()
        {
            int delay = 3000;
            string lastError = null;
            while (!stopped)
            {
                bool accepted = false;
                TcpClient tcp = null;
                try
                {
                    State = "verbindet …";
                    using (var s = Open(out tcp))
                    {
                        control = tcp;
                        tcp.ReceiveTimeout = 150000;
                        var sendLock = new object();
                        Remote.WriteLine(s, "HOST 1 " + id + " " + secret + " " + desk.PcId + " " + desk.Name);
                        string l;
                        while (!stopped && (l = Remote.ReadLine(s)) != null)
                        {
                            var p = l.Split(' ');
                            switch (p[0])
                            {
                                case "OK":
                                    accepted = true;
                                    delay = 3000;
                                    State = "verbunden";
                                    if (lastError != null || !local) log("✓ Über den Fernzugriff-Server erreichbar (" + host + ")");
                                    lastError = null;
                                    break;
                                case "PENDING":
                                    State = "wartet auf Freigabe – Code " + (p.Length > 1 ? p[1] : "?") + " (am Handy erlauben)";
                                    log("Der Fernzugriff-Server fragt das Handy, ob dieser PC sich anmelden darf – Code " + (p.Length > 1 ? p[1] : "?"));
                                    break;
                                case "WAIT": break;
                                case "PING": lock (sendLock) Remote.WriteLine(s, "PONG"); break;
                                case "ERR": throw new Exception(Remote.Rest(l, 1));
                                case "OPEN":
                                    if (p.Length >= 2)
                                    {
                                        string sid = p[1];
                                        var ctl = s;
                                        new Thread(() => OpenStream(sid, ctl, sendLock)) { IsBackground = true, Name = "desk-hub-stream" }.Start();
                                    }
                                    break;
                            }
                        }
                    }
                }
                catch (Exception e)
                {
                    if (stopped) return;
                    string msg = e is IOException || e is SocketException ? "keine Verbindung zu " + host + ":" + port : e.Message;
                    State = "✗ " + msg;
                    if (msg != lastError) log("Fernzugriff-Server für „PC steuern“: " + msg);
                    lastError = msg;
                }
                finally
                {
                    control = null;
                    if (tcp != null) try { tcp.Close(); } catch { }
                }
                if (stopped) return;
                if (accepted) delay = 3000;
                for (int i = 0; i < delay / 500 && !stopped; i++) Thread.Sleep(500);
                delay = Math.Min(delay * 2, 60000);
            }
        }

        void OpenStream(string sid, SslStream ctl, object sendLock)
        {
            TcpClient tcp = null;
            SslStream data = null;
            try
            {
                data = Open(out tcp);
                Remote.WriteLine(data, "HDATA 1 " + id + " " + secret + " " + sid);
                string r = Remote.ReadLine(data);
                if (r != "OK") throw new Exception(r ?? "keine Antwort");
                tcp.ReceiveTimeout = 0;
                tcp.SendTimeout = 120000;
                desk.Serve(data, "Fernzugriff-Server", false, tcp);
            }
            catch (Exception e)
            {
                try { lock (sendLock) Remote.WriteLine(ctl, "FAIL " + sid + " " + e.Message); } catch { }
                if (data != null) try { data.Dispose(); } catch { }
                if (tcp != null) try { tcp.Close(); } catch { }
            }
        }
    }

    /// <summary>One phone controlling this PC: pictures, cursor and sound out, input in.</summary>
    class DeskSession
    {
        public readonly string PhoneId, PhoneName, Via;
        readonly DeskHost host;
        readonly SslStream ssl;
        readonly IDisposable owner;
        readonly Action<string> log;
        readonly object sync = new object();
        readonly Queue<byte[]> urgent = new Queue<byte[]>();
        int urgentAudioBytes;
        byte[] frame, nextFrame;
        int frameSeq, nextSeq, frameOffset;
        int sentSeq, ackedSeq;
        volatile bool closed;
        // settings from the app
        volatile int maxEdge = 1280, quality = 70, fps = 30, codec = DeskProto.CodecOff, monitor;
        readonly ManualResetEvent configChanged = new ManualResetEvent(false);
        readonly HashSet<int> keysDown = new HashSet<int>();
        readonly HashSet<int> buttonsDown = new HashSet<int>();
        LoopbackAudio audio;
        Rectangle shown;

        public DeskSession(DeskHost host, SslStream ssl, IDisposable owner, string phoneId, string phoneName, string via, Action<string> log)
        {
            this.host = host;
            this.ssl = ssl;
            this.owner = owner;
            PhoneId = phoneId;
            PhoneName = phoneName;
            Via = via;
            this.log = log;
        }

        public void Close()
        {
            if (closed) return;
            closed = true;
            lock (sync) Monitor.PulseAll(sync);
            configChanged.Set();
            try { ssl.Dispose(); } catch { }
            if (owner != null) try { owner.Dispose(); } catch { }
        }

        /// <summary>Runs until the phone disconnects.</summary>
        public void Run()
        {
            var writer = new Thread(WriteLoop) { IsBackground = true, Name = "desk-write" };
            var capture = new Thread(CaptureLoop) { IsBackground = true, Name = "desk-capture" };
            writer.Start();
            capture.Start();
            try { ReadLoop(); }
            catch { }
            Close();
            ReleaseAll();
            StopAudio();
            writer.Join(3000);
            capture.Join(3000);
        }

        // ------------------------------------------------------------ sending

        void Send(byte[] msg)
        {
            lock (sync)
            {
                urgent.Enqueue(msg);
                Monitor.Pulse(sync);
            }
        }

        void SendAudio(byte[] msg)
        {
            lock (sync)
            {
                // Slow connection: rather drop old sound than let it lag behind (at most ~0.5 s queued).
                int limit = codec == DeskProto.CodecAdpcm ? 24000 : 96000;
                if (urgentAudioBytes > limit) return;
                urgentAudioBytes += msg.Length;
                urgent.Enqueue(msg);
                Monitor.Pulse(sync);
            }
        }

        void WriteLoop()
        {
            try
            {
                while (!closed)
                {
                    byte[] msg = null;
                    lock (sync)
                    {
                        while (!closed && urgent.Count == 0 && frame == null) Monitor.Wait(sync, 1000);
                        if (closed) return;
                        if (urgent.Count > 0)
                        {
                            msg = urgent.Dequeue();
                            if (msg[0] == DeskProto.SAudio) urgentAudioBytes -= msg.Length;
                        }
                        else if (frame != null)
                        {
                            int n = Math.Min(DeskProto.FramePart, frame.Length - frameOffset);
                            msg = DeskProto.FramePartMsg(frameSeq, frame, frameOffset, n);
                            frameOffset += n;
                            if (frameOffset >= frame.Length)
                            {
                                frame = nextFrame;
                                frameSeq = nextSeq;
                                frameOffset = 0;
                                nextFrame = null;
                            }
                        }
                    }
                    if (msg != null) ssl.Write(msg, 0, msg.Length);
                }
            }
            catch { }
            Close();
        }

        void QueueFrame(byte[] jpeg)
        {
            lock (sync)
            {
                int seq = ++sentSeq;
                if (frame == null) { frame = jpeg; frameSeq = seq; frameOffset = 0; }
                else { nextFrame = jpeg; nextSeq = seq; } // replaces an older frame that has not started yet
                Monitor.Pulse(sync);
            }
        }

        // ------------------------------------------------------------ receiving

        void ReadLoop()
        {
            while (!closed)
            {
                byte type;
                var p = DeskProto.Read(ssl, out type);
                if (p == null) return;
                switch (type)
                {
                    case DeskProto.CMove:
                        if (p.Length >= 4) MoveTo(DeskProto.U16(p, 0), DeskProto.U16(p, 2));
                        break;
                    case DeskProto.CRel:
                        if (p.Length >= 4) DeskInput.MoveBy(DeskProto.I16(p, 0), DeskProto.I16(p, 2));
                        break;
                    case DeskProto.CButton:
                        if (p.Length >= 2 && p[0] <= 2)
                        {
                            bool down = p[1] != 0;
                            lock (buttonsDown) { if (down) buttonsDown.Add(p[0]); else buttonsDown.Remove(p[0]); }
                            DeskInput.Button(p[0], down);
                        }
                        break;
                    case DeskProto.CWheel:
                        if (p.Length >= 4) DeskInput.Wheel(DeskProto.I16(p, 0), DeskProto.I16(p, 2));
                        break;
                    case DeskProto.CKey:
                        if (p.Length >= 3)
                        {
                            int vk = DeskProto.U16(p, 0);
                            bool down = p[2] != 0;
                            lock (keysDown) { if (down) keysDown.Add(vk); else keysDown.Remove(vk); }
                            DeskInput.Key(vk, down);
                        }
                        break;
                    case DeskProto.CText:
                        DeskInput.Text(Encoding.UTF8.GetString(p));
                        break;
                    case DeskProto.CConfig:
                        if (p.Length >= 6) Configure(DeskProto.U16(p, 0), p[2], p[3], p[4], p[5]);
                        break;
                    case DeskProto.CAck:
                        if (p.Length >= 4)
                            lock (sync)
                            {
                                int seq = DeskProto.U32(p, 0);
                                if (seq > ackedSeq) ackedSeq = seq;
                                Monitor.PulseAll(sync);
                            }
                        break;
                    case DeskProto.CPing:
                        if (p.Length >= 4) Send(DeskProto.Msg(DeskProto.SPong, p.Take(4).ToArray()));
                        break;
                    case DeskProto.CAction:
                        if (p.Length >= 1) DoAction(p[0]);
                        break;
                }
            }
        }

        void Configure(int edge, int q, int f, int c, int mon)
        {
            maxEdge = edge;
            quality = Math.Max(20, Math.Min(95, q));
            fps = Math.Min(60, f);
            monitor = mon;
            if (c != codec)
            {
                codec = c;
                if (c == DeskProto.CodecOff) StopAudio(); else StartAudio();
            }
            configChanged.Set();
        }

        void MoveTo(int x, int y)
        {
            var m = shown;
            if (m.Width <= 0) return;
            DeskInput.MoveTo(m.X + (int)((long)x * (m.Width - 1) / 65535), m.Y + (int)((long)y * (m.Height - 1) / 65535));
        }

        void ReleaseAll()
        {
            lock (keysDown) { foreach (var k in keysDown) DeskInput.Key(k, false); keysDown.Clear(); }
            lock (buttonsDown) { foreach (var b in buttonsDown) DeskInput.Button(b, false); buttonsDown.Clear(); }
        }

        void DoAction(int a)
        {
            if (a == DeskProto.ActLock)
            {
                log("PC gesperrt (vom Handy " + PhoneName + ")");
                DeskInput.LockWorkStation();
            }
            else if (a == DeskProto.ActConsole)
            {
                string r = DeskScreen.MoveSessionToConsole();
                log("Sitzung an die Konsole: " + r);
                Send(DeskProto.Info(r.StartsWith("✓") ? DeskProto.InfoOk : DeskProto.InfoDisconnected, r));
            }
        }

        // ------------------------------------------------------------ sound

        void StartAudio()
        {
            lock (sync)
            {
                if (audio != null) return;
                string error;
                var l = new Adpcm.State();
                var r = new Adpcm.State();
                int sentRate = 0, sentCodec = -1;
                audio = LoopbackAudio.Start((pcm, frames, rate) =>
                {
                    int c = codec;
                    if (c == DeskProto.CodecOff || closed) return;
                    if (rate != sentRate || c != sentCodec)
                    {
                        sentRate = rate;
                        sentCodec = c;
                        Send(DeskProto.AudioFormat(rate, 2, c));
                    }
                    byte[] data;
                    if (c == DeskProto.CodecAdpcm) data = Adpcm.EncodeStereo(pcm, frames, l, r);
                    else
                    {
                        data = new byte[frames * 4];
                        Buffer.BlockCopy(pcm, 0, data, 0, data.Length); // little-endian s16 like Windows
                    }
                    SendAudio(DeskProto.Msg(DeskProto.SAudio, data));
                }, out error);
                if (audio == null) Send(DeskProto.Info(DeskProto.InfoNoSound, "Kein Ton: " + error));
            }
        }

        void StopAudio()
        {
            LoopbackAudio a;
            lock (sync) { a = audio; audio = null; }
            if (a != null) a.Dispose();
        }

        // ------------------------------------------------------------ pictures

        void CaptureLoop()
        {
            var grabber = new DeskScreen();
            var jpeg = ImageCodecInfo.GetImageEncoders().First(c => c.MimeType == "image/jpeg");
            byte[] previous = null, current = null;
            int lastW = 0, lastH = 0, lastMon = -1, lastCount = -1, lastCursorX = -1, lastCursorY = -1;
            bool lastCursorVisible = false;
            byte lastInfo = 255;
            var keepAlive = Stopwatch.StartNew();
            var stateCheck = Stopwatch.StartNew();
            string state;
            byte stateCode = DeskScreen.Problem(out state);
            try
            {
                while (!closed)
                {
                    int f = fps;
                    if (f <= 0)
                    {
                        configChanged.WaitOne(1000);
                        configChanged.Reset();
                        continue;
                    }
                    var start = Stopwatch.StartNew();
                    // at most two frames on the way: waits for the app on slow connections instead of piling up
                    lock (sync) while (!closed && sentSeq - ackedSeq >= 2) Monitor.Wait(sync, 500);
                    if (closed) break;

                    if (stateCheck.ElapsedMilliseconds > 1000)
                    {
                        stateCheck.Restart();
                        stateCode = DeskScreen.Problem(out state);
                    }
                    var screens = DeskScreen.Monitors();
                    int mon = Math.Max(0, Math.Min(monitor, screens.Length - 1));
                    var m = screens[mon];
                    shown = m;
                    int edge = maxEdge, w = m.Width, h = m.Height;
                    if (edge > 0 && Math.Max(w, h) > edge)
                    {
                        double sc = (double)edge / Math.Max(w, h);
                        w = Math.Max(2, (int)(w * sc)) & ~1;
                        h = Math.Max(2, (int)(h * sc)) & ~1;
                    }
                    if (m.Width != lastW || m.Height != lastH || mon != lastMon || screens.Length != lastCount)
                    {
                        lastW = m.Width; lastH = m.Height; lastMon = mon; lastCount = screens.Length;
                        Send(DeskProto.Screen(m.Width, m.Height, mon, screens.Length));
                        previous = null;
                    }

                    string error = null;
                    bool ok = stateCode == DeskProto.InfoOk && grabber.Grab(m, w, h, out error);
                    byte info = ok ? DeskProto.InfoOk : stateCode != DeskProto.InfoOk ? stateCode : DeskProto.InfoNoScreen;
                    if (info != lastInfo)
                    {
                        lastInfo = info;
                        Send(DeskProto.Info(info, ok ? "" : stateCode != DeskProto.InfoOk ? state : "Kein Bild vom Bildschirm: " + error));
                    }
                    if (ok)
                    {
                        int cx, cy;
                        bool visible = DeskScreen.CursorIn(m, out cx, out cy);
                        if (cx != lastCursorX || cy != lastCursorY || visible != lastCursorVisible)
                        {
                            lastCursorX = cx; lastCursorY = cy; lastCursorVisible = visible;
                            Send(DeskProto.Cursor(cx, cy, visible));
                        }
                        int len = w * h * 4;
                        if (current == null || current.Length != len) current = new byte[len];
                        Marshal.Copy(grabber.Bits, current, 0, len);
                        bool same = previous != null && previous.Length == len && DeskScreen.Same(previous, current);
                        if (!same || keepAlive.ElapsedMilliseconds > 3000 || configChanged.WaitOne(0))
                        {
                            configChanged.Reset();
                            keepAlive.Restart();
                            using (var bmp = grabber.Bitmap())
                            using (var ms = new MemoryStream())
                            using (var ep = new EncoderParameters(1))
                            {
                                ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)quality);
                                bmp.Save(ms, jpeg, ep);
                                QueueFrame(ms.ToArray());
                            }
                            var t = previous;
                            previous = current;
                            current = t;
                        }
                    }
                    int wait = 1000 / Math.Max(1, ok ? fps : 1) - (int)start.ElapsedMilliseconds;
                    if (wait > 0) configChanged.WaitOne(wait);
                }
            }
            catch (Exception e) { if (!closed) log("Bildschirm: " + e.Message); }
            finally { grabber.Dispose(); }
            Close();
        }
    }
}
