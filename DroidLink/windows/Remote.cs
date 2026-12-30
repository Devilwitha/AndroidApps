// DroidLink – remote access ("Fernzugriff"): the phone's ADB from anywhere, not only in the same Wi-Fi.
//
// Three parts speak one small protocol (text lines over TLS, after that raw bytes):
//  - the server (hub, "DroidLink.exe --hub") on a PC that is always on and reachable from the internet;
//  - the DroidLink app on the phone: keeps a control connection to the hub open. For every ADB connection the hub
//    asks for, it opens a data connection and joins it to its own adbd on 127.0.0.1:5555 ("ADB over TCP");
//  - DroidLink.exe on any other PC (RemoteClient): asks the hub for the phone and offers it locally to adb.
// On the hub PC every approved phone gets a local port (127.0.0.1:47811, …) that adb connects to. adb, scrcpy,
// Unreal's Install_*.bat and everything else then work as with Wi-Fi ADB, and the phone still asks once
// ("Allow debugging?") before a new PC may use it.
//
// Protocol version 1. The first line of a connection, answered with one line:
//   PHONE 1 <id> <secret> <name>            → OK <port> | PENDING <code>, WAIT …, then OK <port> | ERR <text>
//       afterwards hub→phone: OPEN <stream>, PING, ASK <pc-id> <code> <pc-name>
//                  phone→hub: PONG, PING, FAIL <stream> <text>, ALLOW <pc-id>, DENY <pc-id>
//   DATA 1 <id> <secret> <stream>           → OK, then raw bytes of the phone's adbd
//   LIST 1 <pc-id> <secret> <pc-name>       → DEV <id> <0|1> <name> … END | PENDING <code>, WAIT …, then DEV … END | ERR <text>
//   CLIENT 1 <pc-id> <secret> <id> <pc-name> → OK, then raw bytes | ERR <text>
//   ADMIN 1 <key> <command>                 only from this PC: STATUS | APPROVE <code> | REJECT <code> | REMOVE <id> | STOP
// "PC steuern" (Desk.cs) – the other direction, the phone controls a PC:
//   HOST 1 <pc-id> <secret> <desk-id> <pc-name> → OK | PENDING <code>, WAIT …, then OK | ERR <text>   (a PC offers itself;
//       <desk-id> is the id of its "PC steuern", the same the app sees in the network)
//       afterwards hub→PC: OPEN <stream>, PING;  PC→hub: PONG, PING, FAIL <stream> <text>
//       hub→phone: ASKDESK <pc-id> <code> <pc-name> (like ASK; the phone answers ALLOW/DENY)
//   HDATA 1 <pc-id> <secret> <stream>       → OK, then raw bytes to the phone
//   DESKS 1 <id> <secret>                   → HOST <pc-id> <desk-id> <pc-name> … END | ERR <text>   (PCs this phone may control)
//   DESK 1 <id> <secret> <pc-id>            → OK, then raw bytes to the PC's "PC steuern" (TLS inside) | ERR <text>
// <id> and <secret> are random hex strings the phone or PC makes itself; the hub only keeps SHA-256 of the secret.
// A new phone waits until it is approved on the hub PC (the app shows the code). A new PC waits until the phone
// allows it (notification in the app) or until it is approved on the hub PC. A HOST from the hub PC itself needs no
// approval; it is offered to every phone of the hub.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using Microsoft.Win32;

namespace DroidLink
{
    /// <summary>Shared helpers of the remote access protocol (same rules as Remote.kt in the app).</summary>
    static class Remote
    {
        public const int HubPort = 47800;
        /// <summary>Local adb ports on the hub PC (one per phone); other PCs use ports from <see cref="FirstClientPort"/>.</summary>
        public const int FirstLocalPort = 47811;
        public const int FirstClientPort = 47841;
        const string CodeChars = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
        const string PfxPassword = "droidlink";

        public static string Hex(byte[] b)
        {
            var sb = new StringBuilder(b.Length * 2);
            foreach (var x in b) sb.Append(x.ToString("x2"));
            return sb.ToString();
        }

        public static byte[] Sha256(byte[] b) { using (var h = SHA256.Create()) return h.ComputeHash(b); }

        public static string Sha256Hex(string s) { return Hex(Sha256(Encoding.UTF8.GetBytes(s))); }

        public static string RandomHex(int bytes)
        {
            var b = new byte[bytes];
            using (var r = RandomNumberGenerator.Create()) r.GetBytes(b);
            return Hex(b);
        }

        /// <summary>Approval code: 6 characters from SHA-256("id:secret"), shown as "ABC-DEF". The app computes the same.</summary>
        public static string Code(string id, string secret)
        {
            var h = Sha256(Encoding.UTF8.GetBytes(id + ":" + secret));
            var sb = new StringBuilder();
            for (int i = 0; i < 6; i++)
            {
                if (i == 3) sb.Append('-');
                sb.Append(CodeChars[h[i] & 31]);
            }
            return sb.ToString();
        }

        /// <summary>"abc def", "ABCDEF" or "abc-def" → "ABC-DEF".</summary>
        public static string NormalizeCode(string code)
        {
            var c = new string((code ?? "").ToUpperInvariant().Where(char.IsLetterOrDigit).ToArray());
            return c.Length == 6 ? c.Substring(0, 3) + "-" + c.Substring(3) : c;
        }

        public static bool IsHex(string s, int min, int max)
        {
            if (s == null || s.Length < min || s.Length > max) return false;
            foreach (char c in s) if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) return false;
            return true;
        }

        /// <summary>Everything after the first <paramref name="fields"/> space-separated fields.</summary>
        public static string Rest(string line, int fields)
        {
            int i = 0;
            for (int f = 0; f < fields; f++)
            {
                i = line.IndexOf(' ', i);
                if (i < 0) return "";
                i++;
            }
            return line.Substring(i).Trim();
        }

        public static string CleanName(string s, string fallback)
        {
            s = new string((s ?? "").Where(c => !char.IsControl(c)).ToArray()).Trim();
            if (s.Length > 60) s = s.Substring(0, 60);
            return s.Length > 0 ? s : fallback;
        }

        /// <summary>One protocol line. Reads byte by byte so that no raw data after it is taken from the stream.</summary>
        public static string ReadLine(Stream s)
        {
            var b = new List<byte>();
            while (true)
            {
                int c = s.ReadByte();
                if (c < 0) return b.Count > 0 ? Encoding.UTF8.GetString(b.ToArray()) : null;
                if (c == '\n') break;
                if (c != '\r') b.Add((byte)c);
                if (b.Count > 4096) throw new IOException("Zeile zu lang");
            }
            return Encoding.UTF8.GetString(b.ToArray());
        }

        public static void WriteLine(Stream s, string line)
        {
            var b = Encoding.UTF8.GetBytes(line.Replace('\n', ' ').Replace('\r', ' ') + "\n");
            s.Write(b, 0, b.Length);
            s.Flush();
        }

        /// <summary>Copies both directions until one side ends, then closes everything.</summary>
        public static void Relay(Stream a, Stream b, params IDisposable[] owners)
        {
            int done = 0;
            Action end = () =>
            {
                if (Interlocked.Increment(ref done) != 1) return;
                try { a.Dispose(); } catch { }
                try { b.Dispose(); } catch { }
                foreach (var o in owners) try { if (o != null) o.Dispose(); } catch { }
            };
            new Thread(() => { Copy(a, b); end(); }) { IsBackground = true, Name = "relay" }.Start();
            new Thread(() => { Copy(b, a); end(); }) { IsBackground = true, Name = "relay" }.Start();
        }

        static void Copy(Stream from, Stream to)
        {
            var buf = new byte[65536];
            try
            {
                int n;
                while ((n = from.Read(buf, 0, buf.Length)) > 0) to.Write(buf, 0, n);
            }
            catch { }
        }

        /// <summary>The hub's TLS certificate (self-signed, made on first start). Apps and PCs pin its SHA-256.</summary>
        public static X509Certificate2 LoadOrCreateCert(string dir)
        {
            return LoadOrCreateCert(dir, "hub-cert.pfx", "CN=DroidLink Fernzugriff");
        }

        public static X509Certificate2 LoadOrCreateCert(string dir, string file, string subject)
        {
            string f = Path.Combine(dir, file);
            if (!File.Exists(f))
            {
                using (var rsa = new RSACng(2048))
                {
                    var req = new CertificateRequest(subject, rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                    using (var c = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-2), DateTimeOffset.UtcNow.AddYears(30)))
                        File.WriteAllBytes(f, c.Export(X509ContentType.Pfx, PfxPassword));
                }
            }
            try { return new X509Certificate2(f, PfxPassword, X509KeyStorageFlags.MachineKeySet); }
            catch (CryptographicException) { return new X509Certificate2(f, PfxPassword, X509KeyStorageFlags.UserKeySet); }
        }

        public static string Fingerprint(X509Certificate c) { return Hex(Sha256(c.GetRawCertData())).ToUpperInvariant(); }

        /// <summary>"AB12 CD34 EF56 7890" – the start of a fingerprint for people to compare.</summary>
        public static string ShortFingerprint(string fp)
        {
            if (string.IsNullOrEmpty(fp)) return "";
            var s = fp.Substring(0, Math.Min(16, fp.Length));
            return string.Join(" ", Enumerable.Range(0, (s.Length + 3) / 4).Select(i => s.Substring(i * 4, Math.Min(4, s.Length - i * 4))));
        }

        /// <summary>TCP connection with a timeout (TcpClient.Connect has none).</summary>
        public static TcpClient Connect(string host, int port, int timeoutMs)
        {
            var tcp = new TcpClient();
            var ar = tcp.BeginConnect(host, port, null, null);
            if (!ar.AsyncWaitHandle.WaitOne(timeoutMs))
            {
                tcp.Close();
                throw new IOException("Keine Verbindung zu " + host + ":" + port + " (Zeitüberschreitung)");
            }
            tcp.EndConnect(ar);
            tcp.NoDelay = true;
            return tcp;
        }

        /// <summary>"host", "host:port" or "[v6]:port" → host and port.</summary>
        public static void ParseAddress(string address, out string host, out int port)
        {
            address = (address ?? "").Trim();
            port = HubPort;
            host = address;
            int colon = address.LastIndexOf(':');
            if (colon > 0 && address.IndexOf(':') == colon || address.StartsWith("[") && colon > address.IndexOf(']'))
            {
                int p;
                if (int.TryParse(address.Substring(colon + 1), out p)) { port = p; host = address.Substring(0, colon); }
            }
            host = host.Trim('[', ']');
        }
    }

    /// <summary>
    /// The server ("hub"): phones and other PCs connect to it. Runs as "DroidLink.exe --hub" (in the background, also
    /// at Windows start) and keeps its state in %LOCALAPPDATA%\DroidLink\hub.txt.
    /// </summary>
    class Hub : IDisposable
    {
        class Device
        {
            public string Id, Name, Hash;
            public int Port;
            public TcpListener Local;
            public Link Link;
            public string LastError;
        }

        class Pc
        {
            public string Id, Name, Hash;
            public readonly HashSet<string> Devices = new HashSet<string>();
        }

        /// <summary>The control connection of an online phone.</summary>
        class Link
        {
            public Device Device;
            public TcpClient Tcp;
            public SslStream Ssl;
            readonly object writeLock = new object();

            public bool Send(string line)
            {
                lock (writeLock)
                {
                    try { Remote.WriteLine(Ssl, line); return true; }
                    catch { Close(); return false; }
                }
            }

            public void Close()
            {
                try { Ssl.Dispose(); } catch { }
                try { Tcp.Close(); } catch { }
            }
        }

        /// <summary>A PC that offers "PC steuern" (HOST connection, while it is online).</summary>
        class Host
        {
            public string Id, DeskId, Name, Hash;
            public bool Local;
            public Link Link;
        }

        /// <summary>A phone or PC that waits for approval.</summary>
        class Pending
        {
            public bool Phone;
            /// <summary>A PC that wants to offer "PC steuern" (the phone gets ASKDESK instead of ASK).</summary>
            public bool Desk;
            public string Code, Id, Hash, Name;
            public DateTime Since = DateTime.UtcNow;
            public readonly ManualResetEvent Decided = new ManualResetEvent(false);
            public bool Approved;
            public string Why;
        }

        /// <summary>A stream the hub asked a phone for (OPEN), until its data connection arrives (DATA).</summary>
        class Wait
        {
            public string DeviceId;
            public readonly ManualResetEvent Ready = new ManualResetEvent(false);
            public SslStream Ssl;
            public TcpClient Tcp;
            public string Error;
        }

        public readonly string Dir;
        public int Port { get; private set; }
        public string Fingerprint { get; private set; }
        /// <summary>Runs "adb &lt;args&gt;" on this PC, to connect the local ports (null: no adb).</summary>
        public Func<string, RunResult> Adb;
        public readonly ManualResetEvent Stopped = new ManualResetEvent(false);
        /// <summary>First local adb port for the phones (the self-test uses other ports than a running server).</summary>
        public int FirstPort = Remote.FirstLocalPort;

        readonly Action<string> log;
        readonly object sync = new object();
        readonly Dictionary<string, Device> devices = new Dictionary<string, Device>();
        readonly Dictionary<string, Pc> pcs = new Dictionary<string, Pc>();
        readonly Dictionary<string, Host> hosts = new Dictionary<string, Host>();
        readonly List<Pending> pending = new List<Pending>();
        readonly Dictionary<string, Wait> waits = new Dictionary<string, Wait>();
        readonly Queue<string> adbQueue = new Queue<string>();
        int nextStream;
        string adminKey;
        X509Certificate2 cert;
        TcpListener listener;
        volatile bool stopped;

        public Hub(string dir, int port, Action<string> log)
        {
            Dir = dir;
            Port = port;
            this.log = log ?? (s => { });
        }

        public static string StateFile(string dir) { return Path.Combine(dir, "hub.txt"); }

        /// <summary>The port saved in hub.txt (0 if none).</summary>
        public static int SavedPort(string dir)
        {
            try
            {
                foreach (var line in File.ReadAllLines(StateFile(dir)))
                    if (line.StartsWith("port ")) return int.Parse(line.Substring(5).Trim());
            }
            catch { }
            return 0;
        }

        public void Start()
        {
            Directory.CreateDirectory(Dir);
            Load();
            cert = Remote.LoadOrCreateCert(Dir);
            Fingerprint = Remote.Fingerprint(cert);
            try
            {
                listener = new TcpListener(IPAddress.IPv6Any, Port);
                listener.Server.DualMode = true;
                listener.Start();
            }
            catch (SocketException e)
            {
                if (e.SocketErrorCode == SocketError.AddressAlreadyInUse) throw new Exception("Port " + Port + " ist belegt – läuft der Fernzugriff-Server schon?");
                listener = new TcpListener(IPAddress.Any, Port);
                listener.Start();
            }
            Port = ((IPEndPoint)listener.LocalEndpoint).Port;
            lock (sync)
            {
                if (adminKey == null) adminKey = Remote.RandomHex(16);
                foreach (var d in devices.Values) StartLocal(d);
                Save();
            }
            new Thread(AcceptLoop) { IsBackground = true, Name = "hub-accept" }.Start();
            new Thread(PingLoop) { IsBackground = true, Name = "hub-ping" }.Start();
            new Thread(AdbLoop) { IsBackground = true, Name = "hub-adb" }.Start();
        }

        public void Dispose()
        {
            if (stopped) return;
            stopped = true;
            try { listener.Stop(); } catch { }
            lock (sync)
            {
                foreach (var d in devices.Values)
                {
                    if (d.Local != null) try { d.Local.Stop(); } catch { }
                    if (d.Link != null) d.Link.Close();
                }
                foreach (var h in hosts.Values) h.Link.Close();
                foreach (var p in pending) p.Decided.Set();
                Monitor.PulseAll(sync);
            }
            Stopped.Set();
        }

        // ------------------------------------------------------------ state (hub.txt)

        void Load()
        {
            string f = StateFile(Dir);
            if (!File.Exists(f)) return;
            foreach (var line in File.ReadAllLines(f, Encoding.UTF8))
            {
                var p = line.Split(' ');
                try
                {
                    if (p[0] == "admin" && p.Length >= 2) adminKey = p[1];
                    else if (p[0] == "device" && p.Length >= 4)
                        devices[p[1]] = new Device { Id = p[1], Port = int.Parse(p[2]), Hash = p[3], Name = Remote.Rest(line, 4) };
                    else if (p[0] == "pc" && p.Length >= 4)
                    {
                        var pc = new Pc { Id = p[1], Hash = p[2], Name = Remote.Rest(line, 4) };
                        if (p[3] != "-") foreach (var d in p[3].Split(',')) pc.Devices.Add(d);
                        pcs[p[1]] = pc;
                    }
                }
                catch { }
            }
        }

        /// <summary>Call inside lock (sync).</summary>
        void Save()
        {
            var lines = new List<string> { "port " + Port, "admin " + adminKey };
            foreach (var d in devices.Values) lines.Add("device " + d.Id + " " + d.Port + " " + d.Hash + " " + d.Name);
            foreach (var pc in pcs.Values)
                lines.Add("pc " + pc.Id + " " + pc.Hash + " " + (pc.Devices.Count > 0 ? string.Join(",", pc.Devices) : "-") + " " + pc.Name);
            string f = StateFile(Dir), tmp = f + ".tmp";
            File.WriteAllLines(tmp, lines, Encoding.UTF8);
            if (File.Exists(f)) File.Replace(tmp, f, null); else File.Move(tmp, f);
        }

        int FreePort()
        {
            int port = FirstPort;
            while (devices.Values.Any(d => d.Port == port)) port++;
            return port;
        }

        // ------------------------------------------------------------ connections

        void AcceptLoop()
        {
            while (!stopped)
            {
                TcpClient c;
                try { c = listener.AcceptTcpClient(); }
                catch { if (stopped) return; Thread.Sleep(200); continue; }
                new Thread(() => Serve(c)) { IsBackground = true, Name = "hub-conn" }.Start();
            }
        }

        void Serve(TcpClient c)
        {
            SslStream s = null;
            bool keep = false;
            string who = "?";
            try
            {
                var ep = (IPEndPoint)c.Client.RemoteEndPoint;
                var addr = ep.Address.IsIPv4MappedToIPv6 ? ep.Address.MapToIPv4() : ep.Address;
                who = addr.ToString();
                c.NoDelay = true;
                c.ReceiveTimeout = 20000;
                c.SendTimeout = 60000;
                s = new SslStream(c.GetStream(), false);
                s.AuthenticateAsServer(cert, false, SslProtocols.Tls12, false);
                string line = Remote.ReadLine(s);
                if (line == null) return;
                var p = line.Split(' ');
                if (p.Length < 2 || p[1] != "1") { Remote.WriteLine(s, "ERR Bitte DroidLink aktualisieren (Protokoll)."); return; }
                switch (p[0])
                {
                    case "PHONE": Phone(c, s, line, who); break;
                    case "DATA": keep = Data(c, s, line); break;
                    case "LIST": List(c, s, line, who); break;
                    case "CLIENT": keep = Client(c, s, line); break;
                    case "HOST": HostConn(c, s, line, who, IPAddress.IsLoopback(addr)); break;
                    case "HDATA": keep = HostData(c, s, line); break;
                    case "DESKS": Desks(s, line); break;
                    case "DESK": keep = DeskConn(c, s, line); break;
                    case "ADMIN": Admin(s, line, IPAddress.IsLoopback(addr)); break;
                    default: Remote.WriteLine(s, "ERR unbekannt"); break;
                }
            }
            catch (AuthenticationException) { }
            catch (IOException) { }
            catch (ObjectDisposedException) { }
            catch (Exception e) { log("Verbindung von " + who + ": " + e.Message); }
            finally
            {
                if (!keep)
                {
                    if (s != null) try { s.Dispose(); } catch { }
                    try { c.Close(); } catch { }
                }
            }
        }

        void Phone(TcpClient c, SslStream s, string line, string who)
        {
            var p = line.Split(' ');
            if (p.Length < 4 || !Remote.IsHex(p[2], 16, 64) || !Remote.IsHex(p[3], 32, 128)) { Remote.WriteLine(s, "ERR Format"); return; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), name = Remote.CleanName(Remote.Rest(line, 4), "Handy");
            Device d;
            Pending pend = null;
            lock (sync)
            {
                if (devices.TryGetValue(id, out d))
                {
                    if (d.Hash != hash) { d = null; }
                }
                else
                {
                    pend = pending.FirstOrDefault(x => x.Phone && x.Id == id && x.Hash == hash);
                    if (pend == null)
                    {
                        pending.RemoveAll(x => x.Phone && x.Id == id || DateTime.UtcNow - x.Since > TimeSpan.FromHours(2));
                        if (pending.Count >= 30) pending.RemoveAt(0);
                        pend = new Pending { Phone = true, Id = id, Hash = hash, Name = name, Code = Remote.Code(id, p[3]) };
                        pending.Add(pend);
                        log("Neues Handy „" + name + "“ (" + who + ") wartet auf Freigabe – Code " + pend.Code +
                            ". Freigeben: DroidLink.exe → Fernzugriff → „Code freigeben“ oder DroidLink.exe --hub-approve " + pend.Code);
                    }
                }
            }
            if (d == null && pend == null) { Remote.WriteLine(s, "ERR Der Server kennt dieses Handy mit einem anderen Schlüssel."); return; }
            if (d == null)
            {
                Remote.WriteLine(s, "PENDING " + pend.Code);
                while (!pend.Decided.WaitOne(25000))
                {
                    if (stopped) return;
                    Remote.WriteLine(s, "WAIT"); // keeps the connection alive; throws when the phone is gone
                }
                if (stopped) return;
                if (!pend.Approved) { Remote.WriteLine(s, "ERR Am Server abgelehnt."); return; }
                lock (sync) devices.TryGetValue(id, out d);
                if (d == null) return;
            }

            var link = new Link { Device = d, Tcp = c, Ssl = s };
            Link old;
            List<Pending> askPcs;
            lock (sync)
            {
                old = d.Link;
                d.Link = link;
                d.LastError = null;
                if (d.Name != name) { d.Name = name; Save(); }
                askPcs = pending.Where(x => !x.Phone).ToList();
            }
            if (old != null) old.Close();
            c.ReceiveTimeout = 150000; // the hub pings every 45 s, the phone answers
            if (!link.Send("OK " + d.Port)) return;
            log("● " + d.Name + " ist online (" + who + ") – adb: 127.0.0.1:" + d.Port);
            QueueAdb("connect 127.0.0.1:" + d.Port);
            foreach (var pc in askPcs) link.Send((pc.Desk ? "ASKDESK " : "ASK ") + pc.Id + " " + pc.Code + " " + pc.Name);

            try
            {
                string l;
                while ((l = Remote.ReadLine(s)) != null)
                {
                    var q = l.Split(' ');
                    switch (q[0])
                    {
                        case "PING": link.Send("PONG"); break;
                        case "FAIL": if (q.Length >= 2) Fail(q[1], Remote.Rest(l, 2)); break;
                        case "ALLOW":
                        case "DENY": if (q.Length >= 2) DecidePc(q[1], q[0] == "ALLOW", d); break;
                    }
                }
            }
            catch { }
            bool current;
            lock (sync)
            {
                current = d.Link == link;
                if (current) d.Link = null;
            }
            if (current && !stopped)
            {
                log("○ " + d.Name + " ist offline");
                QueueAdb("disconnect 127.0.0.1:" + d.Port);
            }
        }

        bool Data(TcpClient c, SslStream s, string line)
        {
            var p = line.Split(' ');
            if (p.Length < 5) { Remote.WriteLine(s, "ERR Format"); return false; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), sid = p[4];
            Wait w;
            lock (sync)
            {
                Device d;
                if (!devices.TryGetValue(id, out d) || d.Hash != hash) { Remote.WriteLine(s, "ERR Schlüssel"); return false; }
                if (!waits.TryGetValue(sid, out w) || w.DeviceId != id) { Remote.WriteLine(s, "ERR Stream"); return false; }
            }
            // "OK" goes out before the relay can write adb data into this connection.
            Remote.WriteLine(s, "OK");
            lock (sync)
            {
                if (!waits.Remove(sid)) return false; // the hub stopped waiting meanwhile
                c.ReceiveTimeout = 0;
                c.SendTimeout = 120000;
                w.Ssl = s;
                w.Tcp = c;
            }
            w.Ready.Set();
            return true;
        }

        void Fail(string sid, string why)
        {
            Wait w;
            lock (sync)
            {
                if (!waits.TryGetValue(sid, out w)) return;
                waits.Remove(sid);
                w.Error = why;
            }
            w.Ready.Set();
        }

        /// <summary>Asks the phone for a new stream to its adbd. Null with an error text if it does not come.</summary>
        SslStream OpenToPhone(Device d, out TcpClient tcp, out string error)
        {
            Link link;
            lock (sync) link = d.Link;
            var s = OpenStream(link, d.Id, out tcp, out error);
            if (s == null && error == null) error = link == null ? "Das Handy ist gerade nicht mit dem Server verbunden." : "Das Handy antwortet nicht.";
            return s;
        }

        /// <summary>OPEN over a control connection (phone or PC) and wait for its data connection (DATA/HDATA).</summary>
        SslStream OpenStream(Link link, string owner, out TcpClient tcp, out string error)
        {
            tcp = null;
            error = null;
            var w = new Wait { DeviceId = owner };
            string sid;
            lock (sync)
            {
                sid = (++nextStream).ToString();
                waits[sid] = w;
            }
            if (link == null || !link.Send("OPEN " + sid))
            {
                lock (sync) waits.Remove(sid);
                return null;
            }
            w.Ready.WaitOne(20000);
            lock (sync)
            {
                waits.Remove(sid);
                if (w.Ssl == null)
                {
                    error = w.Error;
                    return null;
                }
            }
            tcp = w.Tcp;
            return w.Ssl;
        }

        void StartLocal(Device d)
        {
            if (d.Local != null) return;
            try
            {
                var l = new TcpListener(IPAddress.Loopback, d.Port);
                l.Start();
                d.Local = l;
                new Thread(() =>
                {
                    while (!stopped)
                    {
                        TcpClient c;
                        try { c = l.AcceptTcpClient(); }
                        catch { return; }
                        new Thread(() => LocalServe(d, c)) { IsBackground = true, Name = "hub-local" }.Start();
                    }
                }) { IsBackground = true, Name = "hub-listen" }.Start();
            }
            catch (Exception e) { log("✗ Lokaler Port " + d.Port + " für „" + d.Name + "“ ist belegt: " + e.Message); }
        }

        void LocalServe(Device d, TcpClient c)
        {
            TcpClient ptcp;
            string error;
            var ps = OpenToPhone(d, out ptcp, out error);
            if (ps == null)
            {
                bool tell;
                lock (sync) { tell = d.Link != null && d.LastError != error; d.LastError = error; }
                if (tell) log("✗ adb → " + d.Name + ": " + error);
                c.Close();
                return;
            }
            lock (sync) d.LastError = null;
            c.NoDelay = true;
            Remote.Relay(c.GetStream(), ps, c, ptcp);
        }

        void List(TcpClient c, SslStream s, string line, string who)
        {
            var p = line.Split(' ');
            if (p.Length < 4 || !Remote.IsHex(p[2], 16, 64) || !Remote.IsHex(p[3], 32, 128)) { Remote.WriteLine(s, "ERR Format"); return; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), name = Remote.CleanName(Remote.Rest(line, 4), "PC");
            Pc pc;
            Pending pend = null;
            List<Link> ask = null;
            lock (sync)
            {
                pcs.TryGetValue(id, out pc);
                if (pc != null && pc.Hash != hash) { Remote.WriteLine(s, "ERR Der Server kennt diesen PC mit einem anderen Schlüssel."); return; }
                if (pc == null || !pc.Devices.Any(devices.ContainsKey))
                {
                    pend = pending.FirstOrDefault(x => !x.Phone && x.Id == id && x.Hash == hash);
                    if (pend == null)
                    {
                        pending.RemoveAll(x => !x.Phone && x.Id == id || DateTime.UtcNow - x.Since > TimeSpan.FromHours(2));
                        if (pending.Count >= 30) pending.RemoveAt(0);
                        pend = new Pending { Phone = false, Id = id, Hash = hash, Name = name, Code = Remote.Code(id, p[3]) };
                        pending.Add(pend);
                        log("PC „" + name + "“ (" + who + ") möchte zugreifen – Code " + pend.Code + ". Das Handy fragt nach (oder hier freigeben).");
                    }
                    ask = devices.Values.Where(d => d.Link != null).Select(d => d.Link).ToList();
                }
            }
            if (pend != null)
            {
                foreach (var l in ask) l.Send("ASK " + id + " " + pend.Code + " " + name);
                Remote.WriteLine(s, "PENDING " + pend.Code);
                var until = DateTime.UtcNow.AddMinutes(5);
                while (!pend.Decided.WaitOne(25000))
                {
                    if (stopped) return;
                    if (DateTime.UtcNow > until) { Remote.WriteLine(s, "ERR Niemand hat den Zugriff erlaubt (5 Minuten)."); return; }
                    Remote.WriteLine(s, "WAIT");
                }
                if (!pend.Approved) { Remote.WriteLine(s, "ERR " + (pend.Why ?? "Abgelehnt.")); return; }
                lock (sync) pcs.TryGetValue(id, out pc);
                if (pc == null) return;
            }
            List<string> lines;
            lock (sync)
            {
                if (pc.Name != name) { pc.Name = name; Save(); }
                lines = pc.Devices.Where(devices.ContainsKey).Select(x => devices[x])
                    .Select(d => "DEV " + d.Id + " " + (d.Link != null ? "1" : "0") + " " + d.Name).ToList();
            }
            foreach (var l in lines) Remote.WriteLine(s, l);
            Remote.WriteLine(s, "END");
        }

        void DecidePc(string pcId, bool allow, Device by)
        {
            Pending p;
            lock (sync)
            {
                p = pending.FirstOrDefault(x => !x.Phone && x.Id == pcId);
                if (p == null) return;
                pending.Remove(p);
                if (allow)
                {
                    Pc pc;
                    if (!pcs.TryGetValue(pcId, out pc)) { pc = new Pc { Id = pcId, Hash = p.Hash, Name = p.Name }; pcs[pcId] = pc; }
                    pc.Devices.Add(by.Id);
                    Save();
                }
                p.Approved = allow;
                p.Why = allow ? null : "Am Handy „" + by.Name + "“ abgelehnt.";
            }
            p.Decided.Set();
            log(allow ? "✓ PC „" + p.Name + "“ darf auf „" + by.Name + "“ zugreifen (am Handy erlaubt)." : "✗ PC „" + p.Name + "“ am Handy abgelehnt.");
        }

        bool Client(TcpClient c, SslStream s, string line)
        {
            var p = line.Split(' ');
            if (p.Length < 5) { Remote.WriteLine(s, "ERR Format"); return false; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), devId = p[4].ToLowerInvariant();
            Pc pc;
            Device d;
            lock (sync)
            {
                pcs.TryGetValue(id, out pc);
                devices.TryGetValue(devId, out d);
            }
            if (pc == null || pc.Hash != hash || d == null || !pc.Devices.Contains(devId)) { Remote.WriteLine(s, "ERR Kein Zugriff auf dieses Handy."); return false; }
            TcpClient ptcp;
            string error;
            var ps = OpenToPhone(d, out ptcp, out error);
            if (ps == null) { Remote.WriteLine(s, "ERR " + error); return false; }
            Remote.WriteLine(s, "OK");
            c.ReceiveTimeout = 0;
            c.SendTimeout = 120000;
            Remote.Relay(s, ps, c, ptcp);
            return true;
        }

        // ------------------------------------------------------------ "PC steuern": PCs offer themselves to the phones

        /// <summary>Call inside lock (sync): may this phone control this PC?</summary>
        bool Visible(Host h, string deviceId)
        {
            Pc pc;
            return devices.ContainsKey(deviceId) && (h.Local || pcs.TryGetValue(h.Id, out pc) && pc.Devices.Contains(deviceId));
        }

        void HostConn(TcpClient c, SslStream s, string line, string who, bool local)
        {
            var p = line.Split(' ');
            if (p.Length < 5 || !Remote.IsHex(p[2], 16, 64) || !Remote.IsHex(p[3], 32, 128) || !Remote.IsHex(p[4], 8, 64)) { Remote.WriteLine(s, "ERR Format"); return; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), deskId = p[4].ToLowerInvariant(), name = Remote.CleanName(Remote.Rest(line, 5), "PC");
            if (!local)
            {
                Pending pend = null;
                List<Link> ask = null;
                lock (sync)
                {
                    Pc pc;
                    pcs.TryGetValue(id, out pc);
                    if (pc != null && pc.Hash != hash) { Remote.WriteLine(s, "ERR Der Server kennt diesen PC mit einem anderen Schlüssel."); return; }
                    if (pc == null || !pc.Devices.Any(devices.ContainsKey))
                    {
                        pend = pending.FirstOrDefault(x => !x.Phone && x.Id == id && x.Hash == hash);
                        if (pend == null)
                        {
                            pending.RemoveAll(x => !x.Phone && x.Id == id || DateTime.UtcNow - x.Since > TimeSpan.FromHours(2));
                            if (pending.Count >= 30) pending.RemoveAt(0);
                            pend = new Pending { Phone = false, Desk = true, Id = id, Hash = hash, Name = name, Code = Remote.Code(id, p[3]) };
                            pending.Add(pend);
                            log("PC „" + name + "“ (" + who + ") möchte „PC steuern“ anbieten – Code " + pend.Code + ". Das Handy fragt nach (oder hier freigeben).");
                        }
                        ask = devices.Values.Where(d => d.Link != null).Select(d => d.Link).ToList();
                    }
                }
                if (pend != null)
                {
                    foreach (var l in ask) l.Send((pend.Desk ? "ASKDESK " : "ASK ") + id + " " + pend.Code + " " + name);
                    Remote.WriteLine(s, "PENDING " + pend.Code);
                    while (!pend.Decided.WaitOne(25000))
                    {
                        if (stopped) return;
                        Remote.WriteLine(s, "WAIT");
                    }
                    if (stopped) return;
                    if (!pend.Approved) { Remote.WriteLine(s, "ERR " + (pend.Why ?? "Abgelehnt.")); return; }
                }
            }
            var host = new Host { Id = id, DeskId = deskId, Name = name, Hash = hash, Local = local, Link = new Link { Tcp = c, Ssl = s } };
            Host old;
            lock (sync)
            {
                hosts.TryGetValue(id, out old);
                hosts[id] = host;
            }
            if (old != null) old.Link.Close();
            c.ReceiveTimeout = 150000;
            if (!host.Link.Send("OK")) return;
            log("● PC „" + name + "“ bietet „PC steuern“ an" + (local ? " (dieser PC)" : " (" + who + ")"));
            try
            {
                string l;
                while ((l = Remote.ReadLine(s)) != null)
                {
                    var q = l.Split(' ');
                    if (q[0] == "PING") host.Link.Send("PONG");
                    else if (q[0] == "FAIL" && q.Length >= 2) Fail(q[1], Remote.Rest(l, 2));
                }
            }
            catch { }
            bool current;
            lock (sync)
            {
                current = hosts.TryGetValue(id, out old) && old == host;
                if (current) hosts.Remove(id);
            }
            if (current && !stopped) log("○ PC „" + name + "“: „PC steuern“ nicht mehr erreichbar");
        }

        bool HostData(TcpClient c, SslStream s, string line)
        {
            var p = line.Split(' ');
            if (p.Length < 5) { Remote.WriteLine(s, "ERR Format"); return false; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), sid = p[4];
            Wait w;
            lock (sync)
            {
                Host h;
                if (!hosts.TryGetValue(id, out h) || h.Hash != hash) { Remote.WriteLine(s, "ERR Schlüssel"); return false; }
                if (!waits.TryGetValue(sid, out w) || w.DeviceId != "pc:" + id) { Remote.WriteLine(s, "ERR Stream"); return false; }
            }
            Remote.WriteLine(s, "OK");
            lock (sync)
            {
                if (!waits.Remove(sid)) return false;
                c.ReceiveTimeout = 0;
                c.SendTimeout = 120000;
                w.Ssl = s;
                w.Tcp = c;
            }
            w.Ready.Set();
            return true;
        }

        void Desks(SslStream s, string line)
        {
            var p = line.Split(' ');
            if (p.Length < 4) { Remote.WriteLine(s, "ERR Format"); return; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]);
            List<string> lines;
            lock (sync)
            {
                Device d;
                if (!devices.TryGetValue(id, out d) || d.Hash != hash) { Remote.WriteLine(s, "ERR Dieses Handy ist am Server nicht freigegeben."); return; }
                lines = hosts.Values.Where(h => Visible(h, id)).OrderBy(h => h.Name).Select(h => "HOST " + h.Id + " " + h.DeskId + " " + h.Name).ToList();
            }
            foreach (var l in lines) Remote.WriteLine(s, l);
            Remote.WriteLine(s, "END");
        }

        bool DeskConn(TcpClient c, SslStream s, string line)
        {
            var p = line.Split(' ');
            if (p.Length < 5) { Remote.WriteLine(s, "ERR Format"); return false; }
            string id = p[2].ToLowerInvariant(), hash = Remote.Sha256Hex(p[3]), pcId = p[4].ToLowerInvariant();
            Host h;
            lock (sync)
            {
                Device d;
                if (!devices.TryGetValue(id, out d) || d.Hash != hash) { Remote.WriteLine(s, "ERR Dieses Handy ist am Server nicht freigegeben."); return false; }
                if (!hosts.TryGetValue(pcId, out h) || !Visible(h, id))
                {
                    Remote.WriteLine(s, "ERR Der PC ist gerade nicht über den Server erreichbar (läuft dort „PC freigeben“?).");
                    return false;
                }
            }
            TcpClient htcp;
            string error;
            var hs = OpenStream(h.Link, "pc:" + h.Id, out htcp, out error);
            if (hs == null) { Remote.WriteLine(s, "ERR " + (error ?? "Der PC antwortet nicht.")); return false; }
            Remote.WriteLine(s, "OK");
            c.ReceiveTimeout = 0;
            c.SendTimeout = 120000;
            Remote.Relay(s, hs, c, htcp);
            return true;
        }

        void Admin(SslStream s, string line, bool local)
        {
            var p = line.Split(' ');
            if (!local || p.Length < 4 || p[2] != adminKey) { Remote.WriteLine(s, "ERR Nur auf diesem PC."); return; }
            string arg = p.Length > 4 ? p[4] : "";
            switch (p[3].ToUpperInvariant())
            {
                case "STATUS":
                    foreach (var l in StatusLines()) Remote.WriteLine(s, l);
                    Remote.WriteLine(s, "END");
                    break;
                case "APPROVE":
                case "REJECT":
                    {
                        string n = Decide(arg, p[3].ToUpperInvariant() == "APPROVE");
                        Remote.WriteLine(s, n != null ? "OK " + n : "ERR Kein wartendes Gerät mit Code " + Remote.NormalizeCode(arg) + ".");
                        break;
                    }
                case "REMOVE":
                    Remote.WriteLine(s, Remove(arg) ? "OK" : "ERR Unbekannt: " + arg);
                    break;
                case "STOP":
                    Remote.WriteLine(s, "OK");
                    log("Server wird beendet.");
                    new Thread(Dispose) { IsBackground = true }.Start();
                    break;
                default:
                    Remote.WriteLine(s, "ERR Befehl unbekannt");
                    break;
            }
        }

        /// <summary>HUB, DEVICE, PENDING and PC lines (see the protocol at the top).</summary>
        public List<string> StatusLines()
        {
            lock (sync)
            {
                var r = new List<string> { "HUB " + Port + " " + Fingerprint };
                foreach (var d in devices.Values) r.Add("DEVICE " + d.Id + " " + (d.Link != null ? "1" : "0") + " " + d.Port + " " + d.Name);
                foreach (var x in pending) r.Add("PENDING " + x.Code + " " + (x.Phone ? "phone" : "pc") + " " + x.Id + " " + x.Name);
                foreach (var pc in pcs.Values) r.Add("PC " + pc.Id + " " + pc.Devices.Count + " " + pc.Name);
                foreach (var h in hosts.Values) r.Add("HOST " + h.Id + " " + (h.Local ? "1" : "0") + " " + h.Name);
                return r;
            }
        }

        /// <summary>Approves or rejects the phone/PC waiting with this code. Its name, or null if none waits.</summary>
        public string Decide(string code, bool allow)
        {
            code = Remote.NormalizeCode(code);
            Pending p;
            lock (sync)
            {
                p = pending.FirstOrDefault(x => x.Code == code);
                if (p == null) return null;
                pending.Remove(p);
                if (allow)
                {
                    if (p.Phone)
                    {
                        if (!devices.ContainsKey(p.Id))
                        {
                            var d = new Device { Id = p.Id, Hash = p.Hash, Name = p.Name, Port = FreePort() };
                            devices[p.Id] = d;
                            StartLocal(d);
                        }
                    }
                    else
                    {
                        Pc pc;
                        if (!pcs.TryGetValue(p.Id, out pc)) { pc = new Pc { Id = p.Id, Hash = p.Hash, Name = p.Name }; pcs[p.Id] = pc; }
                        foreach (var d in devices.Values) pc.Devices.Add(d.Id);
                    }
                    Save();
                }
                p.Approved = allow;
                p.Why = allow ? null : "Am Server abgelehnt.";
            }
            p.Decided.Set();
            log((allow ? "✓ Freigegeben: " : "✗ Abgelehnt: ") + (p.Phone ? "Handy „" : "PC „") + p.Name + "“ (" + p.Code + ")");
            return p.Name;
        }

        bool Remove(string id)
        {
            id = (id ?? "").ToLowerInvariant();
            Device d = null;
            bool found;
            lock (sync)
            {
                found = devices.TryGetValue(id, out d) || pcs.ContainsKey(id);
                if (d != null)
                {
                    devices.Remove(id);
                    foreach (var pc in pcs.Values) pc.Devices.Remove(id);
                    if (d.Local != null) try { d.Local.Stop(); } catch { }
                    if (d.Link != null) d.Link.Close();
                }
                pcs.Remove(id);
                if (found) Save();
            }
            if (d != null) QueueAdb("disconnect 127.0.0.1:" + d.Port);
            return found;
        }

        void PingLoop()
        {
            while (!stopped)
            {
                lock (sync) Monitor.Wait(sync, 45000);
                if (stopped) return;
                List<Link> links;
                lock (sync) links = devices.Values.Where(d => d.Link != null).Select(d => d.Link).Concat(hosts.Values.Select(h => h.Link)).ToList();
                foreach (var l in links) l.Send("PING");
            }
        }

        // adb connect/disconnect of the local ports, one after the other in the order they happened.
        void QueueAdb(string args)
        {
            if (Adb == null) return;
            lock (adbQueue)
            {
                adbQueue.Enqueue(args);
                Monitor.Pulse(adbQueue);
            }
        }

        void AdbLoop()
        {
            while (!stopped)
            {
                string args;
                lock (adbQueue)
                {
                    while (adbQueue.Count == 0 && !stopped) Monitor.Wait(adbQueue, 5000);
                    if (stopped) return;
                    args = adbQueue.Dequeue();
                }
                var adb = Adb;
                if (adb == null) continue;
                if (args.StartsWith("connect")) Thread.Sleep(1000);
                try
                {
                    var r = adb(args);
                    if (args.StartsWith("connect")) log("  adb " + args + ": " + r.Output.Trim());
                }
                catch (Exception e) { log("  adb " + args + ": " + e.Message); }
            }
        }

        // ------------------------------------------------------------ running hub, from this PC (GUI and command line)

        /// <summary>Sends an ADMIN command to the hub running on this PC. Lines of the answer (STATUS ends with END).</summary>
        public static List<string> AdminCommand(string dir, string command)
        {
            string key = null;
            int port = Remote.HubPort;
            if (!File.Exists(StateFile(dir))) throw new Exception("Auf diesem PC wurde noch kein Fernzugriff-Server gestartet.");
            foreach (var line in File.ReadAllLines(StateFile(dir)))
            {
                if (line.StartsWith("admin ")) key = line.Substring(6).Trim();
                if (line.StartsWith("port ")) int.TryParse(line.Substring(5).Trim(), out port);
            }
            TcpClient tcp;
            try { tcp = Remote.Connect("127.0.0.1", port, 3000); }
            catch { throw new Exception("Der Fernzugriff-Server läuft nicht (Port " + port + ")."); }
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

        /// <summary>Starts "DroidLink.exe --hub" as its own background process (keeps running when this window closes).</summary>
        public static void StartProcess()
        {
            Process.Start(new ProcessStartInfo(System.Windows.Forms.Application.ExecutablePath, "--hub") { UseShellExecute = false, CreateNoWindow = true });
        }

        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        const string RunValue = "DroidLink Fernzugriff";

        public static bool Autostart
        {
            get
            {
                using (var k = Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue(RunValue) != null;
            }
            set
            {
                using (var k = Registry.CurrentUser.CreateSubKey(RunKey))
                {
                    if (value) k.SetValue(RunValue, "\"" + System.Windows.Forms.Application.ExecutablePath + "\" --hub");
                    else if (k.GetValue(RunValue) != null) k.DeleteValue(RunValue);
                }
            }
        }

        /// <summary>Opens the port in the Windows firewall (asks for administrator rights).</summary>
        public static bool OpenFirewall(int port)
        {
            try
            {
                var p = Process.Start(new ProcessStartInfo("netsh",
                    "advfirewall firewall add rule name=\"DroidLink Fernzugriff\" dir=in action=allow protocol=TCP localport=" + port)
                { UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden });
                p.WaitForExit(30000);
                return p.ExitCode == 0;
            }
            catch { return false; }
        }
    }

    /// <summary>
    /// DroidLink.exe on a PC that is not the hub: asks the hub for the phones this PC may use and offers each one on a
    /// local port for adb (127.0.0.1:47841, …). The first time the phone has to allow this PC.
    /// </summary>
    class RemoteClient : IDisposable
    {
        public class Dev
        {
            public string Id, Name;
            public bool Online;
            public int LocalPort;
            public TcpListener Listener;
            public string Serial { get { return "127.0.0.1:" + LocalPort; } }
        }

        public readonly string Host;
        public readonly int Port;
        /// <summary>Pinned certificate fingerprint of the hub (set on the first contact).</summary>
        public string Fingerprint;
        public readonly List<Dev> Devices = new List<Dev>();
        readonly string id, secret, pcName;
        readonly Action<string> log;
        Func<string, RunResult> adb;
        volatile bool closed;
        bool changed;

        public RemoteClient(string address, string fingerprint, string id, string secret, Action<string> log)
        {
            Remote.ParseAddress(address, out Host, out Port);
            Fingerprint = fingerprint ?? "";
            this.id = id;
            this.secret = secret;
            this.log = log ?? (s => { });
            pcName = Remote.CleanName(Environment.MachineName, "PC");
        }

        SslStream Open(out TcpClient tcp)
        {
            tcp = Remote.Connect(Host, Port, 10000);
            tcp.ReceiveTimeout = 60000;
            tcp.SendTimeout = 60000;
            changed = false;
            var s = new SslStream(tcp.GetStream(), false, (snd, certificate, chain, errors) =>
            {
                string fp = Remote.Fingerprint(certificate);
                if (Fingerprint.Length == 0 || fp.StartsWith(Fingerprint.ToUpperInvariant().Replace(" ", "")))
                {
                    Fingerprint = fp;
                    return true;
                }
                changed = true;
                return false;
            });
            try { s.AuthenticateAsClient(Host, null, SslProtocols.Tls12, false); }
            catch (AuthenticationException)
            {
                tcp.Close();
                if (changed) throw new Exception("Der Server hat einen anderen Schlüssel als beim ersten Mal. Wenn du den Server neu eingerichtet hast: Adresse neu eintragen.");
                throw;
            }
            return s;
        }

        /// <summary>Asks the hub for this PC's phones. The first time the phone must allow it (<paramref name="onPending"/> gets the code).</summary>
        public void Refresh(Action<string> onPending)
        {
            TcpClient tcp;
            var devs = new List<Dev>();
            using (var s = Open(out tcp))
            using (tcp)
            {
                Remote.WriteLine(s, "LIST 1 " + id + " " + secret + " " + pcName);
                string l;
                while ((l = Remote.ReadLine(s)) != null)
                {
                    if (l == "END") break;
                    if (l == "WAIT") continue;
                    if (l.StartsWith("PENDING ")) { if (onPending != null) onPending(l.Substring(8).Trim()); continue; }
                    if (l.StartsWith("ERR")) throw new Exception(l.Substring(3).Trim());
                    if (l.StartsWith("DEV "))
                    {
                        var p = l.Split(' ');
                        if (p.Length >= 3) devs.Add(new Dev { Id = p[1], Online = p[2] == "1", Name = Remote.Rest(l, 3) });
                    }
                }
                if (l != "END") throw new IOException("Der Server hat die Verbindung beendet.");
            }
            lock (Devices)
            {
                foreach (var d in devs)
                {
                    var old = Devices.FirstOrDefault(x => x.Id == d.Id);
                    if (old != null) { old.Name = d.Name; old.Online = d.Online; }
                    else Devices.Add(d);
                }
            }
        }

        /// <summary>Opens the local port of every phone and connects adb to it.</summary>
        public void Listen(Func<string, RunResult> adb)
        {
            this.adb = adb;
            List<Dev> list;
            lock (Devices) list = Devices.ToList();
            foreach (var d in list)
            {
                if (d.Listener == null)
                {
                    for (int port = Remote.FirstClientPort; port < Remote.FirstClientPort + 40 && d.Listener == null; port++)
                    {
                        if (list.Any(x => x != d && x.LocalPort == port)) continue;
                        try
                        {
                            var l = new TcpListener(IPAddress.Loopback, port);
                            l.Start();
                            d.Listener = l;
                            d.LocalPort = port;
                        }
                        catch (SocketException) { }
                    }
                    if (d.Listener == null) { log("✗ Kein freier lokaler Port für „" + d.Name + "“."); continue; }
                    var dev = d;
                    new Thread(() => AcceptLoop(dev)) { IsBackground = true, Name = "remote-listen" }.Start();
                }
                if (adb != null && d.Online) log("  adb connect " + d.Serial + ": " + adb("connect " + d.Serial).Output.Trim());
            }
        }

        void AcceptLoop(Dev d)
        {
            while (!closed)
            {
                TcpClient c;
                try { c = d.Listener.AcceptTcpClient(); }
                catch { return; }
                new Thread(() =>
                {
                    TcpClient tcp = null;
                    SslStream s = null;
                    try
                    {
                        s = Open(out tcp);
                        Remote.WriteLine(s, "CLIENT 1 " + id + " " + secret + " " + d.Id + " " + pcName);
                        string r = Remote.ReadLine(s);
                        if (r != "OK") throw new Exception(r != null && r.StartsWith("ERR") ? r.Substring(3).Trim() : "keine Antwort");
                        tcp.ReceiveTimeout = 0;
                        tcp.SendTimeout = 120000;
                        c.NoDelay = true;
                        Remote.Relay(c.GetStream(), s, c, tcp);
                    }
                    catch (Exception e)
                    {
                        log("✗ " + d.Name + ": " + e.Message);
                        if (s != null) s.Dispose();
                        if (tcp != null) tcp.Close();
                        c.Close();
                    }
                }) { IsBackground = true, Name = "remote-conn" }.Start();
            }
        }

        public void Dispose()
        {
            if (closed) return;
            closed = true;
            List<Dev> list;
            lock (Devices) list = Devices.ToList();
            foreach (var d in list)
            {
                if (d.Listener != null) try { d.Listener.Stop(); } catch { }
                if (adb != null && d.LocalPort > 0) try { adb("disconnect " + d.Serial); } catch { }
            }
        }
    }

    /// <summary>Installs APKs (also split APKs) and OBB files on a phone over adb, like Unreal's and Unity's install scripts.</summary>
    static class ApkInstaller
    {
        public class Manifest
        {
            public string Package, VersionName;
            public long VersionCode;
        }

        static readonly Regex ObbName = new Regex(@"^(main|patch)\.(\d+)\.(.+)\.obb$", RegexOptions.IgnoreCase);

        /// <summary>Package name and version from the APK's binary AndroidManifest.xml (null if it cannot be read).</summary>
        public static Manifest ReadManifest(string apk)
        {
            try
            {
                using (var zip = ZipFile.OpenRead(apk))
                {
                    var e = zip.GetEntry("AndroidManifest.xml");
                    if (e == null) return null;
                    using (var s = e.Open())
                    using (var ms = new MemoryStream())
                    {
                        s.CopyTo(ms);
                        return ParseAxml(ms.ToArray());
                    }
                }
            }
            catch { return null; }
        }

        static int U16(byte[] b, int i) { return b[i] | b[i + 1] << 8; }
        static int I32(byte[] b, int i) { return b[i] | b[i + 1] << 8 | b[i + 2] << 16 | b[i + 3] << 24; }

        /// <summary>Android's binary XML: string pool, resource map, then the elements. Only the &lt;manifest&gt; attributes are needed.</summary>
        public static Manifest ParseAxml(byte[] x)
        {
            if (x.Length < 8 || U16(x, 0) != 0x0003) return null;
            string[] strings = null;
            int[] resIds = new int[0];
            int pos = U16(x, 2);
            while (pos + 8 <= x.Length)
            {
                int type = U16(x, pos), size = I32(x, pos + 4);
                if (size < 8 || pos + size > x.Length) break;
                if (type == 0x0001) strings = StringPool(x, pos);
                else if (type == 0x0180)
                {
                    int head = U16(x, pos + 2);
                    resIds = new int[(size - head) / 4];
                    for (int i = 0; i < resIds.Length; i++) resIds[i] = I32(x, pos + head + i * 4);
                }
                else if (type == 0x0102 && strings != null)
                {
                    int nameIdx = I32(x, pos + 20);
                    if (nameIdx >= 0 && nameIdx < strings.Length && strings[nameIdx] == "manifest")
                    {
                        var m = new Manifest();
                        int attrStart = U16(x, pos + 24), attrSize = U16(x, pos + 26), count = U16(x, pos + 28);
                        for (int i = 0, a = pos + 16 + attrStart; i < count; i++, a += attrSize)
                        {
                            int an = I32(x, a + 4), raw = I32(x, a + 8), dataType = x[a + 15], data = I32(x, a + 16);
                            string attr = an >= 0 && an < strings.Length ? strings[an] : "";
                            int res = an >= 0 && an < resIds.Length ? resIds[an] : 0;
                            string rawText = raw >= 0 && raw < strings.Length ? strings[raw] : null;
                            if (attr == "package") m.Package = rawText;
                            else if (attr == "versionCode" || res == 0x0101021b) m.VersionCode = (uint)data;
                            else if (attr == "versionName" || res == 0x0101021c) m.VersionName = rawText ?? (dataType == 0x03 && data >= 0 && data < strings.Length ? strings[data] : data.ToString());
                        }
                        return m.Package != null ? m : null;
                    }
                }
                pos += size;
            }
            return null;
        }

        static string[] StringPool(byte[] x, int pos)
        {
            int head = U16(x, pos + 2), count = I32(x, pos + 8), flags = I32(x, pos + 16), start = I32(x, pos + 20);
            bool utf8 = (flags & 0x100) != 0;
            var r = new string[count];
            for (int i = 0; i < count; i++)
            {
                int p = pos + start + I32(x, pos + head + i * 4);
                try
                {
                    if (utf8)
                    {
                        p += (x[p] & 0x80) != 0 ? 2 : 1; // length in UTF-16 units
                        int n = x[p];
                        if ((n & 0x80) != 0) { n = (n & 0x7F) << 8 | x[p + 1]; p += 2; } else p++;
                        r[i] = Encoding.UTF8.GetString(x, p, n);
                    }
                    else
                    {
                        int n = U16(x, p);
                        if ((n & 0x8000) != 0) { n = (n & 0x7FFF) << 16 | U16(x, p + 2); p += 4; } else p += 2;
                        r[i] = Encoding.Unicode.GetString(x, p, n * 2);
                    }
                }
                catch { r[i] = ""; }
            }
            return r;
        }

        /// <summary>APK and OBB files from files and folders (a folder: its APKs and the OBBs in it and below).</summary>
        public static void Collect(IEnumerable<string> paths, List<string> apks, List<string> obbs)
        {
            foreach (var p in paths)
            {
                if (Directory.Exists(p))
                {
                    apks.AddRange(Directory.GetFiles(p, "*.apk").OrderBy(f => f));
                    obbs.AddRange(Directory.GetFiles(p, "*.obb", SearchOption.AllDirectories).OrderBy(f => f));
                }
                else if (p.EndsWith(".apk", StringComparison.OrdinalIgnoreCase)) apks.Add(p);
                else if (p.EndsWith(".obb", StringComparison.OrdinalIgnoreCase)) obbs.Add(p);
            }
        }

        static string Q(string path) { return "\"" + path + "\""; }

        /// <summary>
        /// Installs the APK(s) (several = split APK in one go), copies the OBBs to /sdcard/Android/obb/&lt;package&gt;/ and
        /// starts the app if wanted. Returns the package name, or null if something failed.
        /// </summary>
        public static string Install(Func<string, int, RunResult> adb, string serial, IEnumerable<string> paths, bool launch, Action<string> log)
        {
            var apks = new List<string>();
            var obbs = new List<string>();
            Collect(paths, apks, obbs);
            if (apks.Count == 0 && obbs.Count == 0) { log("Keine .apk- oder .obb-Dateien gefunden."); return null; }
            string s = "-s " + Q(serial) + " ";
            Manifest info = null;
            foreach (var a in apks)
            {
                info = ReadManifest(a);
                if (info != null) break;
            }
            string pkg = info != null ? info.Package : null;
            if (apks.Count > 0)
            {
                long bytes = apks.Sum(a => new FileInfo(a).Length);
                log("Installiere " + string.Join(", ", apks.Select(Path.GetFileName)) + " (" + (bytes / 1048576.0).ToString("0.0") + " MB" +
                    (info != null ? ", " + info.Package + " " + info.VersionName + " (" + info.VersionCode + ")" : "") + ") …");
                var sw = Stopwatch.StartNew();
                var r = apks.Count == 1
                    ? adb(s + "install -r -d -g " + Q(apks[0]), 3600000)
                    : adb(s + "install-multiple -r -d -g " + string.Join(" ", apks.Select(Q)), 3600000);
                if (!r.Output.Contains("Success"))
                {
                    log("✗ Installation fehlgeschlagen: " + r.Output.Trim());
                    if (r.Output.Contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) log("  Die installierte App ist anders signiert – erst deinstallieren (adb uninstall " + pkg + ").");
                    if (r.Output.Contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) log("  Zu wenig Speicher am Handy.");
                    if (r.Output.Contains("NO_MATCHING_ABIS")) log("  Die APK passt nicht zum Prozessor des Handys (z. B. nur x86 gebaut).");
                    return null;
                }
                log("✓ Installiert (" + sw.Elapsed.TotalSeconds.ToString("0") + " s).");
            }
            foreach (var obb in obbs)
            {
                string name = Path.GetFileName(obb);
                var m = ObbName.Match(name);
                string obbPkg = m.Success ? m.Groups[3].Value : pkg;
                if (obbPkg == null) { log("✗ " + name + ": unbekanntes Paket – die APK mit auswählen oder die OBB „main.<Version>.<Paket>.obb“ nennen."); return null; }
                if (pkg == null) pkg = obbPkg;
                string dir = "/sdcard/Android/obb/" + obbPkg;
                adb(s + "shell mkdir -p " + dir, 30000);
                // An older main/patch OBB of the same package would be loaded instead of the new one.
                if (m.Success)
                {
                    foreach (var old in adb(s + "shell ls " + dir, 30000).Output.Split('\n').Select(l => l.Trim()))
                    {
                        var om = ObbName.Match(old);
                        if (om.Success && old != name && string.Equals(om.Groups[1].Value, m.Groups[1].Value, StringComparison.OrdinalIgnoreCase))
                        {
                            adb(s + "shell rm -f " + dir + "/" + old, 30000);
                            log("  alte " + old + " entfernt");
                        }
                    }
                }
                log("Kopiere " + name + " (" + (new FileInfo(obb).Length / 1048576.0).ToString("0.0") + " MB) nach " + dir + " …");
                var sw = Stopwatch.StartNew();
                var r = adb(s + "push " + Q(obb) + " " + dir + "/" + name, 3600000);
                if (!r.Ok || r.Output.Contains("error")) { log("✗ Kopieren fehlgeschlagen: " + r.Output.Trim()); return null; }
                log("✓ " + name + " kopiert (" + sw.Elapsed.TotalSeconds.ToString("0") + " s).");
            }
            if (launch && pkg != null)
            {
                var r = adb(s + "shell monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 30000);
                log(r.Output.Contains("Events injected") ? "▶ " + pkg + " gestartet." : "App starten: " + r.Output.Trim());
            }
            return pkg;
        }
    }

    /// <summary>Command line of the remote access (for scripts and Claude on the hub PC).</summary>
    static class RemoteCli
    {
        [DllImport("kernel32.dll")] static extern bool AttachConsole(int pid);
        [DllImport("kernel32.dll")] static extern IntPtr GetStdHandle(int n);

        static readonly object logLock = new object();

        /// <summary>DroidLink.exe is a window program: write to the console it was started from (or the redirected output).</summary>
        static void UseConsole()
        {
            if (GetStdHandle(-11) == IntPtr.Zero) AttachConsole(-1);
            try { Console.SetOut(new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false)) { AutoFlush = true }); } catch { }
        }

        public static bool Handles(string a)
        {
            return a == "--hub" || a.StartsWith("--hub-") || a == "--install" || a == "--remote-help" || a.StartsWith("--share");
        }

        public static int Run(string[] args)
        {
            UseConsole();
            if (args[0].StartsWith("--share")) return DeskCli.Run(args);
            try
            {
                switch (args[0])
                {
                    case "--hub": return RunHub(args);
                    case "--hub-status": return Status();
                    case "--hub-approve": return Admin("APPROVE " + Arg(args, 1, "Code"));
                    case "--hub-reject": return Admin("REJECT " + Arg(args, 1, "Code"));
                    case "--hub-remove": return Admin("REMOVE " + Arg(args, 1, "ID"));
                    case "--hub-stop": return Admin("STOP");
                    case "--hub-autostart":
                        Hub.Autostart = Arg(args, 1, "on|off") == "on";
                        Console.WriteLine("Autostart beim Anmelden: " + (Hub.Autostart ? "an" : "aus"));
                        return 0;
                    case "--install": return Install(args);
                    default: Help(); return 0;
                }
            }
            catch (Exception e)
            {
                Console.WriteLine("FEHLER: " + e.Message);
                return 1;
            }
        }

        static string Arg(string[] a, int i, string what)
        {
            if (a.Length <= i) throw new Exception(what + " fehlt.");
            return a[i];
        }

        static void Help()
        {
            Console.WriteLine("DroidLink Fernzugriff:");
            Console.WriteLine("  --hub [port] [--adb PFAD]  Server starten (Standard-Port " + Remote.HubPort + ", Protokoll: %LOCALAPPDATA%\\DroidLink\\hub.log)");
            Console.WriteLine("  --hub-status            Handys, wartende Freigaben und PCs anzeigen");
            Console.WriteLine("  --hub-approve CODE      Handy oder PC freigeben (Code aus der App)");
            Console.WriteLine("  --hub-reject CODE | --hub-remove ID | --hub-stop | --hub-autostart on|off");
            Console.WriteLine("  --install [-s SERIAL] [--launch] DATEI|ORDNER …   APK(s) installieren, OBB nach /sdcard/Android/obb/<Paket>/");
            DeskCli.Help();
        }

        static int Admin(string command)
        {
            var r = Hub.AdminCommand(Tools.DataDir, command);
            foreach (var l in r) Console.WriteLine(l);
            return r.Count > 0 && r[0].StartsWith("OK") ? 0 : 1;
        }

        static int Status()
        {
            var lines = Hub.AdminCommand(Tools.DataDir, "STATUS");
            foreach (var l in lines)
            {
                var p = l.Split(' ');
                switch (p[0])
                {
                    case "HUB": Console.WriteLine("Server läuft auf Port " + p[1] + " · Schlüssel " + Remote.ShortFingerprint(p[2]) + " (" + p[2] + ")"); break;
                    case "DEVICE": Console.WriteLine("  Handy  " + (p[2] == "1" ? "online " : "offline") + "  adb -s 127.0.0.1:" + p[3] + "   " + Remote.Rest(l, 4) + "  [" + p[1] + "]"); break;
                    case "PENDING": Console.WriteLine("  WARTET " + p[1] + "  " + (p[2] == "phone" ? "Handy" : "PC") + " „" + Remote.Rest(l, 4) + "“  → --hub-approve " + p[1]); break;
                    case "PC": Console.WriteLine("  PC     " + Remote.Rest(l, 3) + " (" + p[2] + " Handy/s)  [" + p[1] + "]"); break;
                    case "HOST": Console.WriteLine("  PC steuern: " + Remote.Rest(l, 3) + (p[2] == "1" ? " (dieser PC)" : "") + "  [" + p[1] + "]"); break;
                    default: Console.WriteLine(l); break;
                }
            }
            return 0;
        }

        static int RunHub(string[] args)
        {
            string dir = Tools.DataDir;
            Directory.CreateDirectory(dir);
            string logFile = Path.Combine(dir, "hub.log");
            Action<string> log = t =>
            {
                string line = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + t;
                lock (logLock)
                {
                    try
                    {
                        if (File.Exists(logFile) && new FileInfo(logFile).Length > 2000000) File.Copy(logFile, logFile + ".1", true);
                        if (File.Exists(logFile) && new FileInfo(logFile).Length > 2000000) File.Delete(logFile);
                        File.AppendAllText(logFile, line + Environment.NewLine, Encoding.UTF8);
                    }
                    catch { }
                    try { Console.WriteLine(line); } catch { }
                }
            };
            int port = 0;
            string adbPath = null;
            for (int i = 1; i < args.Length; i++)
            {
                if (args[i] == "--adb" && i + 1 < args.Length) adbPath = args[++i];
                else int.TryParse(args[i], out port);
            }
            if (port <= 0) port = Hub.SavedPort(dir);
            if (port <= 0) port = Remote.HubPort;
            var hub = new Hub(dir, port, log);
            try
            {
                if (adbPath == null) adbPath = FindAdb();
                if (adbPath == null)
                {
                    var tools = new Tools(log);
                    if (!tools.Find()) tools.Download();
                    adbPath = tools.Adb;
                }
                string adb = adbPath;
                hub.Adb = a => Tools.Run(adb, a, 30000);
                log("adb: " + adb);
            }
            catch (Exception e) { log("ADB nicht verfügbar (" + e.Message + ") – die Handys werden nicht automatisch mit adb verbunden."); }
            try { hub.Start(); }
            catch (Exception e) { log("✗ " + e.Message); return 2; }
            log("Fernzugriff-Server " + (Program.Build == "0" ? "(lokal)" : "1.0." + Program.Build) + " läuft auf Port " + hub.Port +
                " · Schlüssel " + Remote.ShortFingerprint(hub.Fingerprint));
            hub.Stopped.WaitOne();
            return 0;
        }

        /// <summary>
        /// The adb that already runs on this PC (its server serves everyone), else one of the Android SDK. Null: use
        /// DroidLink's own (scrcpy). Using the running one avoids two adb versions restarting each other's server.
        /// </summary>
        public static string FindAdb()
        {
            try
            {
                foreach (var p in Process.GetProcessesByName("adb"))
                {
                    try { if (File.Exists(p.MainModule.FileName)) return p.MainModule.FileName; } catch { }
                }
            }
            catch { }
            foreach (var v in new[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" })
            {
                string home = Environment.GetEnvironmentVariable(v);
                if (!string.IsNullOrEmpty(home) && File.Exists(Path.Combine(home, "platform-tools", "adb.exe"))) return Path.Combine(home, "platform-tools", "adb.exe");
            }
            return null;
        }

        static int Install(string[] args)
        {
            string serial = null;
            bool launch = false;
            var files = new List<string>();
            for (int i = 1; i < args.Length; i++)
            {
                if (args[i] == "-s" && i + 1 < args.Length) serial = args[++i];
                else if (args[i] == "--launch") launch = true;
                else files.Add(Path.GetFullPath(args[i]));
            }
            string adb = FindAdb();
            if (adb == null)
            {
                var tools = new Tools(Console.WriteLine);
                if (!tools.Find()) tools.Download();
                adb = tools.Adb;
            }
            if (serial == null)
            {
                var devs = Tools.Run(adb, "devices", 20000).Output.Split('\n').Skip(1)
                    .Select(l => l.Trim().Split('\t')).Where(p => p.Length == 2 && p[1] == "device").Select(p => p[0]).ToList();
                if (devs.Count != 1) throw new Exception(devs.Count == 0 ? "Kein Handy verbunden (adb devices)." : "Mehrere Handys – mit -s SERIAL wählen: " + string.Join(", ", devs));
                serial = devs[0];
            }
            string pkg = ApkInstaller.Install((a, t) => Tools.Run(adb, a, t), serial, files, launch, Console.WriteLine);
            return pkg != null ? 0 : 1;
        }
    }
}
