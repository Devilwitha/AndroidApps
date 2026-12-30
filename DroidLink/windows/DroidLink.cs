// DroidLink – Windows part: shows the phone's screen on the PC and controls it with mouse, keyboard and controller.
// Two ways:
//  1. scrcpy (USB or Wi-Fi ADB): downloads scrcpy (with adb) from GitHub and starts it with the chosen options.
//  2. DroidLink's own transmission (Wi-Fi, or USB through adb forward): connects to the DroidLink app on the phone,
//     shows its JPEG frames and sends touch, keys, text and the Xbox controller (XInput) back.
//  3. Remote access (Remote.cs): the phone's ADB from anywhere through a server PC, and APK/OBB installation.
//
// Written for the C# 5 compiler of the .NET Framework (csc.exe, part of every Windows 10/11): no newer syntax.
// Build: build.cmd (locally) or the GitHub workflow build-droidlink.yml.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Bollshii.Ui;

[assembly: AssemblyTitle("DroidLink")]
[assembly: AssemblyDescription("Handy-Bildschirm am PC zeigen und mit Maus, Tastatur und Controller steuern")]
[assembly: AssemblyCompany("Bollshii")]
[assembly: AssemblyProduct("DroidLink")]
[assembly: AssemblyCopyright("Bollshii 2026")]
[assembly: AssemblyVersion("1.0.0.0")]
[assembly: AssemblyFileVersion("1.0.0.0")]
[assembly: AssemblyInformationalVersion("1.0.0")]

namespace DroidLink
{
    static class Program
    {
        // Replaced by the GitHub workflow with the run number.
        public const string Build = "0";

        // Read-only GitHub token (GitHub secret UPDATE_TOKEN), reversed + Base64, filled in by the workflow only.
        const string EmbeddedTokenEnc = "";

        public static string Token
        {
            get
            {
                if (EmbeddedTokenEnc.Length > 0)
                {
                    try
                    {
                        var chars = Encoding.UTF8.GetString(Convert.FromBase64String(EmbeddedTokenEnc)).ToCharArray();
                        Array.Reverse(chars);
                        return new string(chars).Trim();
                    }
                    catch { }
                }
                return Store.DroidSetupToken;
            }
        }

        [STAThread]
        static int Main(string[] args)
        {
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072; // TLS 1.2
            if (args.Length > 0 && args[0] == "--selftest")
                return SelfTest.Run(args.Length > 1 ? args[1] : "selftest.txt", args.Length > 2 ? args[2] : null);
            if (args.Length > 0 && RemoteCli.Handles(args[0]))
                return RemoteCli.Run(args);
            // Developer check of the QR encoder: --qr <text> <mask or -1> <out.txt> [out.png]
            if (args.Length >= 4 && args[0] == "--qr")
            {
                var m = QrCode.Encode(args[1], int.Parse(args[2]));
                File.WriteAllText(args[3], QrCode.Text(m));
                if (args.Length > 4) using (var b = QrCode.Render(m, 8)) b.Save(args[4], ImageFormat.Png);
                return 0;
            }
            // Developer output of the ADPCM reference for the app's unit test: --desk-vector <out.txt>
            if (args.Length >= 2 && args[0] == "--desk-vector")
            {
                DeskSelfTest.PrintVector(args[1]);
                return 0;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new MainForm());
            return 0;
        }
    }

    /// <summary>DroidLink's own protocol (same constants as Protocol.kt in the app).</summary>
    static class Proto
    {
        public const int Port = 50505;
        public const int DiscoveryPort = 50506;
        public const int MsgFrame = 1;
        public const byte Touch = 1, Key = 2, Text = 3, Scroll = 4, Gamepad = 5, Action = 6, Config = 7, Ping = 8, Stop = 9;
        public const byte ActBack = 1, ActHome = 2, ActRecents = 3, ActNotifications = 4, ActQuickSettings = 5, ActPower = 6, ActLock = 7;
        public const int BtnA = 1 << 0, BtnB = 1 << 1, BtnX = 1 << 3, BtnY = 1 << 4, BtnL1 = 1 << 6, BtnR1 = 1 << 7,
            BtnL2 = 1 << 8, BtnR2 = 1 << 9, BtnSelect = 1 << 10, BtnStart = 1 << 11, BtnMode = 1 << 12, BtnL3 = 1 << 13, BtnR3 = 1 << 14;
    }

    class RunResult
    {
        public int ExitCode;
        public string Output;
        public bool Ok { get { return ExitCode == 0; } }
    }

    /// <summary>scrcpy and its adb: downloaded once from GitHub into %LOCALAPPDATA%\DroidLink.</summary>
    class Tools
    {
        public string Dir, Adb, Scrcpy, Version;
        readonly Action<string> log;

        public Tools(Action<string> log) { this.log = log; }

        public static string DataDir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DroidLink"); }
        }

        public bool Find()
        {
            if (!Directory.Exists(DataDir)) return false;
            var dirs = Directory.GetDirectories(DataDir, "scrcpy-win64-*").OrderByDescending(d => d).ToList();
            foreach (var d in dirs)
            {
                if (File.Exists(Path.Combine(d, "scrcpy.exe")) && File.Exists(Path.Combine(d, "adb.exe")))
                {
                    Dir = d;
                    Scrcpy = Path.Combine(d, "scrcpy.exe");
                    Adb = Path.Combine(d, "adb.exe");
                    Version = Path.GetFileName(d).Replace("scrcpy-win64-", "");
                    return true;
                }
            }
            return false;
        }

        /// <summary>Downloads the newest scrcpy for Windows (contains adb) from github.com/Genymobile/scrcpy.</summary>
        public void Download()
        {
            Directory.CreateDirectory(DataDir);
            var a = Net.LatestPublic("Genymobile/scrcpy", n => n.StartsWith("scrcpy-win64-") && n.EndsWith(".zip"));
            log("Lade " + a.Name + " (scrcpy, mit ADB) von GitHub …");
            string zip = Path.Combine(DataDir, a.Name);
            Net.Download(a.BrowserUrl, zip, null, null, p => log("  " + p + " %"));
            string folder = Path.Combine(DataDir, Path.GetFileNameWithoutExtension(a.Name));
            if (Directory.Exists(folder)) Directory.Delete(folder, true); // a half extracted earlier attempt
            ZipFile.ExtractToDirectory(zip, DataDir);
            File.Delete(zip);
            if (!Find()) throw new Exception("scrcpy wurde nicht richtig entpackt.");
            log("scrcpy " + Version + " bereit.");
        }

        public RunResult RunAdb(string args, int timeoutMs = 60000)
        {
            return Run(Adb, args, timeoutMs);
        }

        public static RunResult Run(string exe, string args, int timeoutMs)
        {
            var psi = new ProcessStartInfo(exe, args)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8,
            };
            // adb's own mDNS (finds phones with wireless debugging in the Wi-Fi, needed for the QR pairing).
            psi.EnvironmentVariables["ADB_MDNS_OPENSCREEN"] = "1";
            var sb = new StringBuilder();
            using (var p = new Process { StartInfo = psi })
            {
                DataReceivedEventHandler h = (s, e) => { if (e.Data != null) lock (sb) sb.AppendLine(e.Data); };
                p.OutputDataReceived += h;
                p.ErrorDataReceived += h;
                p.Start();
                p.BeginOutputReadLine();
                p.BeginErrorReadLine();
                if (!p.WaitForExit(timeoutMs))
                {
                    try { p.Kill(); } catch { }
                    lock (sb) sb.AppendLine("(Abbruch nach " + timeoutMs / 1000 + " s)");
                    return new RunResult { ExitCode = -1, Output = sb.ToString().TrimEnd() };
                }
                p.WaitForExit();
                lock (sb) return new RunResult { ExitCode = p.ExitCode, Output = sb.ToString().TrimEnd() };
            }
        }

        /// <summary>Starts scrcpy; its output goes to the log, the window stays independent.</summary>
        public Process StartScrcpy(string args)
        {
            var psi = new ProcessStartInfo(Scrcpy, args)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                WorkingDirectory = Dir,
                StandardOutputEncoding = Encoding.UTF8,
                StandardErrorEncoding = Encoding.UTF8,
            };
            psi.EnvironmentVariables["ADB"] = Adb;
            psi.EnvironmentVariables["ADB_MDNS_OPENSCREEN"] = "1";
            var p = new Process { StartInfo = psi, EnableRaisingEvents = true };
            DataReceivedEventHandler h = (s, e) => { if (!string.IsNullOrEmpty(e.Data)) log("  scrcpy: " + e.Data); };
            p.OutputDataReceived += h;
            p.ErrorDataReceived += h;
            p.Start();
            p.BeginOutputReadLine();
            p.BeginErrorReadLine();
            return p;
        }
    }

    /// <summary>HTTP downloads and GitHub release lookups.</summary>
    static class Net
    {
        public const string Repo = "Devilwitha/AndroidApps";

        static HttpWebRequest Request(string url, string token, string accept)
        {
            var r = (HttpWebRequest)WebRequest.Create(url);
            r.UserAgent = "DroidLink";
            r.AllowAutoRedirect = false;
            r.Timeout = 60000;
            r.ReadWriteTimeout = 300000;
            if (accept != null) r.Accept = accept;
            // The token only goes to api.github.com, never to the download servers it redirects to.
            if (!string.IsNullOrEmpty(token) && r.RequestUri.Host == "api.github.com")
                r.Headers["Authorization"] = "Bearer " + token;
            return r;
        }

        static HttpWebResponse Open(string url, string token, string accept)
        {
            for (int i = 0; i < 6; i++)
            {
                HttpWebResponse resp;
                try
                {
                    resp = (HttpWebResponse)Request(url, token, accept).GetResponse();
                }
                catch (WebException e)
                {
                    var er = e.Response as HttpWebResponse;
                    if (er == null) throw;
                    int code = (int)er.StatusCode;
                    if (code >= 300 && code < 400 && er.Headers["Location"] != null)
                    {
                        url = new Uri(new Uri(url), er.Headers["Location"]).ToString();
                        er.Close();
                        continue;
                    }
                    er.Close();
                    if (code == 404 && url.Contains("api.github.com/repos/" + Repo))
                        throw new Exception("GitHub: Repository nicht gefunden (404) – das Repo ist privat und es fehlt ein Token.");
                    if (code == 401) throw new Exception("GitHub: Token ungültig oder abgelaufen (401).");
                    if (code == 403) throw new Exception("GitHub: Zugriff verweigert oder Limit erreicht (403).");
                    throw new Exception("HTTP " + code + " bei " + url);
                }
                int c = (int)resp.StatusCode;
                if (c >= 300 && c < 400 && resp.Headers["Location"] != null)
                {
                    url = new Uri(new Uri(url), resp.Headers["Location"]).ToString();
                    resp.Close();
                    continue;
                }
                return resp;
            }
            throw new Exception("Zu viele Weiterleitungen: " + url);
        }

        public static string GetString(string url, string token)
        {
            using (var resp = Open(url, token, "application/vnd.github+json"))
            using (var rd = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                return rd.ReadToEnd();
        }

        public static void Download(string url, string file, string token, string accept, Action<int> progress)
        {
            for (int attempt = 1; ; attempt++)
            {
                try { DownloadOnce(url, file, token, accept, progress); return; }
                catch (Exception e)
                {
                    if (attempt >= 3 || e.Message.Contains("401") || e.Message.Contains("404")) throw;
                    Thread.Sleep(2000 * attempt);
                }
            }
        }

        static void DownloadOnce(string url, string file, string token, string accept, Action<int> progress)
        {
            string tmp = file + ".part";
            using (var resp = Open(url, token, accept))
            using (var input = resp.GetResponseStream())
            using (var fs = File.Create(tmp))
            {
                long total = resp.ContentLength;
                long done = 0;
                int last = -1;
                var buf = new byte[81920];
                int n;
                while ((n = input.Read(buf, 0, buf.Length)) > 0)
                {
                    fs.Write(buf, 0, n);
                    done += n;
                    if (total > 0 && progress != null)
                    {
                        int pct = (int)(done * 100 / total);
                        if (pct / 20 != last / 20) { last = pct; progress(pct); }
                    }
                }
            }
            if (File.Exists(file)) File.Delete(file);
            File.Move(tmp, file);
        }

        static object Json(string s) { return new JavaScriptSerializer { MaxJsonLength = int.MaxValue }.DeserializeObject(s); }

        public class Asset
        {
            public string Name, ApiUrl, BrowserUrl;
            public int Build;
        }

        static int BuildOf(string tag)
        {
            int n;
            int dot = tag.LastIndexOf('.');
            return dot >= 0 && int.TryParse(tag.Substring(dot + 1), out n) ? n : 0;
        }

        static IEnumerable<Asset> Assets(Dictionary<string, object> release)
        {
            var list = release["assets"] as object[];
            if (list == null) yield break;
            foreach (Dictionary<string, object> a in list)
            {
                yield return new Asset
                {
                    Build = BuildOf(Convert.ToString(release["tag_name"])),
                    Name = Convert.ToString(a["name"]),
                    ApiUrl = Convert.ToString(a["url"]),
                    BrowserUrl = Convert.ToString(a["browser_download_url"]),
                };
            }
        }

        /// <summary>Newest release of this repo whose tag starts with prefix and that has the file.</summary>
        public static Asset LatestOwn(string tagPrefix, string fileName, string token)
        {
            var refs = Json(GetString("https://api.github.com/repos/" + Repo + "/git/matching-refs/tags/" + tagPrefix + "-v", token)) as object[];
            var tags = new List<KeyValuePair<int, string>>();
            if (refs != null)
            {
                foreach (Dictionary<string, object> r in refs)
                {
                    string tag = Convert.ToString(r["ref"]).Replace("refs/tags/", "");
                    int b = BuildOf(tag);
                    if (tag.StartsWith(tagPrefix + "-v") && b > 0) tags.Add(new KeyValuePair<int, string>(b, tag));
                }
            }
            foreach (var t in tags.OrderByDescending(x => x.Key).Take(8))
            {
                Dictionary<string, object> rel;
                try { rel = Json(GetString("https://api.github.com/repos/" + Repo + "/releases/tags/" + t.Value, token)) as Dictionary<string, object>; }
                catch { continue; }
                if (rel == null) continue;
                var a = Assets(rel).FirstOrDefault(x => x.Name == fileName);
                if (a != null) return a;
            }
            throw new Exception("Kein fertiges Release von " + fileName + " auf GitHub gefunden.");
        }

        public static Asset LatestPublic(string repo, Func<string, bool> match)
        {
            var r = Json(GetString("https://api.github.com/repos/" + repo + "/releases/latest", null)) as Dictionary<string, object>;
            var a = r == null ? null : Assets(r).FirstOrDefault(x => match(x.Name));
            if (a == null) throw new Exception("Keine passende Datei in den Releases von " + repo + " gefunden.");
            return a;
        }
    }

    /// <summary>Settings (key=value in %APPDATA%\DroidLink\settings.txt).</summary>
    static class Store
    {
        static string Dir { get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DroidLink"); } }
        static Dictionary<string, string> values;

        static Dictionary<string, string> Values
        {
            get
            {
                if (values != null) return values;
                values = new Dictionary<string, string>();
                try
                {
                    string f = Path.Combine(Dir, "settings.txt");
                    if (File.Exists(f))
                        foreach (var line in File.ReadAllLines(f, Encoding.UTF8))
                        {
                            int i = line.IndexOf('=');
                            if (i > 0) values[line.Substring(0, i)] = line.Substring(i + 1);
                        }
                }
                catch { }
                return values;
            }
        }

        public static string Get(string key, string def)
        {
            string v;
            return Values.TryGetValue(key, out v) ? v : def;
        }

        public static void Set(string key, string value)
        {
            Values[key] = value ?? "";
            try
            {
                Directory.CreateDirectory(Dir);
                File.WriteAllLines(Path.Combine(Dir, "settings.txt"), Values.Select(kv => kv.Key + "=" + kv.Value), Encoding.UTF8);
            }
            catch { }
        }

        /// <summary>The GitHub token DroidSetup stored for this Windows user (DPAPI), for the private repo.</summary>
        public static string DroidSetupToken
        {
            get
            {
                try
                {
                    string f = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DroidSetup", "token.bin");
                    if (!File.Exists(f)) return "";
                    return Encoding.UTF8.GetString(ProtectedData.Unprotect(File.ReadAllBytes(f), null, DataProtectionScope.CurrentUser));
                }
                catch { return ""; }
            }
        }
    }

    enum DeviceKind { Usb, AdbWifi, AdbPaired, Remote, App }

    /// <summary>A phone found over ADB (USB/Wi-Fi) or a DroidLink app in the local network.</summary>
    class Device
    {
        public DeviceKind Kind;
        public string Serial;   // adb serial (USB serial or ip:port)
        public string Name;
        public string Host;     // app: IP address
        public int Port;

        public override string ToString()
        {
            switch (Kind)
            {
                case DeviceKind.Usb: return "USB · " + Name + "  (" + Serial + ")";
                case DeviceKind.AdbWifi: return "WLAN-ADB · " + Name + "  (" + Serial + ")";
                case DeviceKind.AdbPaired: return "WLAN-ADB, gekoppelt · " + Name + "  (" + Serial + ", nicht verbunden)";
                case DeviceKind.Remote: return "Fernzugriff · " + Name + "  (" + Serial + ")";
                default: return "DroidLink-App · " + Name + "  (" + Host + ")";
            }
        }
    }

    /// <summary>Finds DroidLink apps in the local network (UDP broadcast, answer from the app).</summary>
    static class Discovery
    {
        public static List<Device> Find(int timeoutMs)
        {
            var found = new List<Device>();
            using (var udp = new UdpClient(0))
            {
                udp.EnableBroadcast = true;
                var msg = Encoding.ASCII.GetBytes("DROIDLINK?");
                foreach (var target in BroadcastAddresses())
                {
                    try { udp.Send(msg, msg.Length, new IPEndPoint(target, Proto.DiscoveryPort)); } catch { }
                }
                var end = DateTime.UtcNow.AddMilliseconds(timeoutMs);
                while (DateTime.UtcNow < end)
                {
                    udp.Client.ReceiveTimeout = Math.Max(50, (int)(end - DateTime.UtcNow).TotalMilliseconds);
                    try
                    {
                        var from = new IPEndPoint(IPAddress.Any, 0);
                        var data = udp.Receive(ref from);
                        var d = Parse(Encoding.UTF8.GetString(data), from.Address.ToString());
                        if (d != null && !found.Any(x => x.Host == d.Host)) found.Add(d);
                    }
                    catch (SocketException) { break; }
                }
            }
            return found;
        }

        /// <summary>"DROIDLINK|name|port|pin" from the app.</summary>
        public static Device Parse(string answer, string host)
        {
            var p = answer.Split('|');
            int port;
            if (p.Length < 3 || p[0] != "DROIDLINK" || !int.TryParse(p[2], out port)) return null;
            return new Device { Kind = DeviceKind.App, Name = p[1], Host = host, Port = port };
        }

        static IEnumerable<IPAddress> BroadcastAddresses()
        {
            yield return IPAddress.Broadcast;
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                    var ip = ua.Address.GetAddressBytes();
                    var mask = ua.IPv4Mask.GetAddressBytes();
                    var b = new byte[4];
                    for (int i = 0; i < 4; i++) b[i] = (byte)(ip[i] | ~mask[i]);
                    yield return new IPAddress(b);
                }
            }
        }
    }

    /// <summary>Connection to the DroidLink app: receives JPEG frames, sends input.</summary>
    class LinkClient : IDisposable
    {
        TcpClient tcp;
        NetworkStream stream;
        readonly object sendLock = new object();
        readonly ManualResetEvent ended = new ManualResetEvent(false);
        volatile bool closed;
        public int Width, Height;
        public string Name;
        public event Action<Bitmap> Frame;
        public event Action<string> Closed;

        /// <summary>Connects and does the handshake; throws with a readable message.</summary>
        public void Connect(string host, int port, string pin)
        {
            tcp = new TcpClient();
            tcp.NoDelay = true;
            var ar = tcp.BeginConnect(host, port, null, null);
            if (!ar.AsyncWaitHandle.WaitOne(5000)) { tcp.Close(); throw new Exception("Keine Verbindung zu " + host + ":" + port + " (läuft die Übertragung in der App?)."); }
            tcp.EndConnect(ar);
            stream = tcp.GetStream();
            var hello = Encoding.ASCII.GetBytes("DROIDLINK 1 " + (pin ?? "") + "\n");
            stream.Write(hello, 0, hello.Length);
            stream.ReadTimeout = 8000;
            string line = ReadLine();
            stream.ReadTimeout = Timeout.Infinite;
            if (line == null) throw new Exception("Das Handy hat die Verbindung beendet.");
            if (line.StartsWith("ERR")) throw new Exception(line.Substring(3).Trim());
            var p = line.Split(' ');
            if (p.Length < 3 || p[0] != "OK") throw new Exception("Unerwartete Antwort: " + line);
            Width = int.Parse(p[1]);
            Height = int.Parse(p[2]);
            Name = p.Length > 3 ? p[3].Replace('_', ' ') : host;
            var t = new Thread(ReadLoop) { IsBackground = true, Name = "droidlink-read" };
            t.Start();
        }

        string ReadLine()
        {
            var sb = new StringBuilder();
            while (sb.Length < 300)
            {
                int b = stream.ReadByte();
                if (b < 0) return null;
                if (b == '\n') return sb.ToString().Trim();
                sb.Append((char)b);
            }
            return null;
        }

        void ReadExactly(byte[] buf, int count)
        {
            int off = 0;
            while (off < count)
            {
                int n = stream.Read(buf, off, count - off);
                if (n <= 0) throw new IOException("Verbindung beendet");
                off += n;
            }
        }

        void ReadLoop()
        {
            string reason = "Verbindung beendet.";
            try
            {
                var head = new byte[5];
                var buf = new byte[1 << 20];
                while (!closed)
                {
                    ReadExactly(head, 5);
                    int len = (head[1] << 24) | (head[2] << 16) | (head[3] << 8) | head[4];
                    if (head[0] != Proto.MsgFrame || len <= 0 || len > 64 << 20) throw new IOException("Unbekannte Daten vom Handy.");
                    if (buf.Length < len) buf = new byte[len];
                    ReadExactly(buf, len);
                    Bitmap bmp;
                    using (var ms = new MemoryStream(buf, 0, len))
                    using (var img = Image.FromStream(ms, false, false))
                        bmp = new Bitmap(img);
                    Width = bmp.Width;
                    Height = bmp.Height;
                    var h = Frame;
                    if (h != null) h(bmp); else bmp.Dispose();
                }
            }
            catch (Exception e)
            {
                if (!closed) reason = e is IOException ? "Verbindung beendet." : e.Message;
            }
            closed = true;
            ended.Set();
            var c = Closed;
            if (c != null) c(reason);
        }

        void Send(byte[] data)
        {
            if (closed) return;
            try { lock (sendLock) stream.Write(data, 0, data.Length); }
            catch { }
        }

        static void U16(List<byte> b, int v) { b.Add((byte)(v >> 8)); b.Add((byte)v); }

        public static byte[] TouchMsg(int action, double x, double y)
        {
            var b = new List<byte> { Proto.Touch, (byte)action };
            U16(b, (int)Math.Round(Math.Max(0, Math.Min(1, x)) * 65535));
            U16(b, (int)Math.Round(Math.Max(0, Math.Min(1, y)) * 65535));
            return b.ToArray();
        }

        public static byte[] KeyMsg(int action, int keyCode, int meta)
        {
            var b = new List<byte> { Proto.Key, (byte)action };
            U16(b, keyCode);
            U16(b, meta);
            return b.ToArray();
        }

        public static byte[] TextMsg(string text)
        {
            var t = Encoding.UTF8.GetBytes(text);
            var b = new List<byte> { Proto.Text };
            U16(b, t.Length);
            b.AddRange(t);
            return b.ToArray();
        }

        public static byte[] ScrollMsg(double x, double y, double h, double v)
        {
            var b = new List<byte> { Proto.Scroll };
            U16(b, (int)Math.Round(Math.Max(0, Math.Min(1, x)) * 65535));
            U16(b, (int)Math.Round(Math.Max(0, Math.Min(1, y)) * 65535));
            U16(b, (short)Math.Round(h * 100));
            U16(b, (short)Math.Round(v * 100));
            return b.ToArray();
        }

        public static byte[] GamepadMsg(int buttons, int lx, int ly, int rx, int ry, int lt, int rt, int hat)
        {
            var b = new List<byte> { Proto.Gamepad, (byte)(buttons >> 24), (byte)(buttons >> 16), (byte)(buttons >> 8), (byte)buttons };
            U16(b, lx); U16(b, ly); U16(b, rx); U16(b, ry); U16(b, lt); U16(b, rt);
            b.Add((byte)hat);
            return b.ToArray();
        }

        public static byte[] ConfigMsg(int maxEdge, int quality, int fps)
        {
            var b = new List<byte> { Proto.Config };
            U16(b, maxEdge);
            b.Add((byte)quality);
            b.Add((byte)fps);
            return b.ToArray();
        }

        public void Touch(int action, double x, double y) { Send(TouchMsg(action, x, y)); }
        public void Key(int action, int code, int meta) { Send(KeyMsg(action, code, meta)); }
        public void Text(string t) { if (!string.IsNullOrEmpty(t)) Send(TextMsg(t)); }
        public void Scroll(double x, double y, double h, double v) { Send(ScrollMsg(x, y, h, v)); }
        public void Gamepad(int buttons, int lx, int ly, int rx, int ry, int lt, int rt, int hat) { Send(GamepadMsg(buttons, lx, ly, rx, ry, lt, rt, hat)); }
        public void Action(byte action) { Send(new[] { Proto.Action, action }); }
        public void Config(int maxEdge, int quality, int fps) { Send(ConfigMsg(maxEdge, quality, fps)); }

        /// <summary>
        /// Ends the transmission on the phone (screen capture off) and waits until the phone hangs up, so the
        /// message is not lost by closing too early. True if the phone ended the connection within the time.
        /// </summary>
        public bool StopTransmission(int waitMs)
        {
            Send(new[] { Proto.Stop });
            return ended.WaitOne(waitMs);
        }

        public void Dispose()
        {
            closed = true;
            try { if (tcp != null) tcp.Close(); } catch { }
        }
    }

    /// <summary>Xbox controllers (and others with XInput support) of the PC.</summary>
    static class XInput
    {
        [StructLayout(LayoutKind.Sequential)]
        public struct Gamepad
        {
            public ushort Buttons;
            public byte LeftTrigger, RightTrigger;
            public short ThumbLX, ThumbLY, ThumbRX, ThumbRY;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct State
        {
            public uint Packet;
            public Gamepad Pad;
        }

        [DllImport("xinput1_4.dll", EntryPoint = "XInputGetState")]
        static extern int GetState14(int index, out State state);

        [DllImport("xinput9_1_0.dll", EntryPoint = "XInputGetState")]
        static extern int GetState910(int index, out State state);

        static int api; // 0 unknown, 1 = 1.4, 2 = 9.1.0, -1 none

        public static bool TryGet(int index, out State s)
        {
            s = new State();
            try
            {
                if (api == 0 || api == 1)
                {
                    try { int r = GetState14(index, out s); api = 1; return r == 0; }
                    catch (DllNotFoundException) { api = 2; }
                }
                if (api == 2) return GetState910(index, out s) == 0;
            }
            catch { api = -1; }
            return false;
        }

        /// <summary>XInput state in DroidLink's controller format.</summary>
        public static void Convert(Gamepad p, out int buttons, out int lx, out int ly, out int rx, out int ry, out int lt, out int rt, out int hat)
        {
            int b = p.Buttons;
            buttons = 0;
            if ((b & 0x1000) != 0) buttons |= Proto.BtnA;
            if ((b & 0x2000) != 0) buttons |= Proto.BtnB;
            if ((b & 0x4000) != 0) buttons |= Proto.BtnX;
            if ((b & 0x8000) != 0) buttons |= Proto.BtnY;
            if ((b & 0x0100) != 0) buttons |= Proto.BtnL1;
            if ((b & 0x0200) != 0) buttons |= Proto.BtnR1;
            if ((b & 0x0020) != 0) buttons |= Proto.BtnSelect;
            if ((b & 0x0010) != 0) buttons |= Proto.BtnStart;
            if ((b & 0x0040) != 0) buttons |= Proto.BtnL3;
            if ((b & 0x0080) != 0) buttons |= Proto.BtnR3;
            if (p.LeftTrigger > 30) buttons |= Proto.BtnL2;
            if (p.RightTrigger > 30) buttons |= Proto.BtnR2;
            bool up = (b & 1) != 0, down = (b & 2) != 0, left = (b & 4) != 0, right = (b & 8) != 0;
            hat = up && right ? 2 : down && right ? 4 : down && left ? 6 : up && left ? 8 : up ? 1 : right ? 3 : down ? 5 : left ? 7 : 0;
            // XInput: Y up positive; HID: Y down positive.
            lx = p.ThumbLX + 32768;
            ly = 32767 - p.ThumbLY;
            rx = p.ThumbRX + 32768;
            ry = 32767 - p.ThumbRY;
            lt = p.LeftTrigger * 32767 / 255;
            rt = p.RightTrigger * 32767 / 255;
        }
    }

    /// <summary>Windows keys → Android key codes (special keys; letters are sent as text).</summary>
    static class Keymap
    {
        public static int Android(Keys k)
        {
            switch (k)
            {
                case Keys.Enter: return 66;
                case Keys.Back: return 67;
                case Keys.Delete: return 112;
                case Keys.Tab: return 61;
                case Keys.Escape: return 4; // Android "Back"
                case Keys.Up: return 19;
                case Keys.Down: return 20;
                case Keys.Left: return 21;
                case Keys.Right: return 22;
                case Keys.Home: return 122;
                case Keys.End: return 123;
                case Keys.PageUp: return 92;
                case Keys.PageDown: return 93;
                case Keys.Insert: return 124;
                case Keys.VolumeUp: return 24;
                case Keys.VolumeDown: return 25;
                case Keys.VolumeMute: return 164;
                case Keys.MediaPlayPause: return 85;
                case Keys.MediaNextTrack: return 87;
                case Keys.MediaPreviousTrack: return 88;
                case Keys.Space: return 62;
            }
            if (k >= Keys.F1 && k <= Keys.F12) return 131 + (k - Keys.F1);
            if (k >= Keys.A && k <= Keys.Z) return 29 + (k - Keys.A);
            if (k >= Keys.D0 && k <= Keys.D9) return 7 + (k - Keys.D0);
            return 0;
        }

        /// <summary>Android meta state for Shift/Ctrl/Alt.</summary>
        public static int Meta(Keys modifiers)
        {
            int m = 0;
            if ((modifiers & Keys.Shift) != 0) m |= 0x41;
            if ((modifiers & Keys.Control) != 0) m |= 0x3000;
            if ((modifiers & Keys.Alt) != 0) m |= 0x12;
            return m;
        }
    }

    /// <summary>Picture of the phone; scales it to the window and knows where the picture is (for mouse input).</summary>
    class FramePanel : Control
    {
        Bitmap frame;
        public Rectangle Picture { get; private set; }

        public FramePanel()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.Selectable, true);
            BackColor = Color.Black;
            TabStop = true;
        }

        public void SetFrame(Bitmap bmp)
        {
            var old = frame;
            frame = bmp;
            if (old != null) old.Dispose();
            Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            e.Graphics.Clear(Color.Black);
            var f = frame;
            if (f == null)
            {
                TextRenderer.DrawText(e.Graphics, "Warte auf das erste Bild …", Font, ClientRectangle, Theme.Dim,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
                return;
            }
            double s = Math.Min((double)ClientSize.Width / f.Width, (double)ClientSize.Height / f.Height);
            int w = (int)(f.Width * s), h = (int)(f.Height * s);
            Picture = new Rectangle((ClientSize.Width - w) / 2, (ClientSize.Height - h) / 2, w, h);
            e.Graphics.InterpolationMode = s > 1.2 ? InterpolationMode.Bilinear : InterpolationMode.HighQualityBilinear;
            e.Graphics.PixelOffsetMode = PixelOffsetMode.Half;
            e.Graphics.DrawImage(f, Picture);
        }

        protected override bool IsInputKey(Keys keyData) { return true; }

        protected override void OnResize(EventArgs e) { base.OnResize(e); Invalidate(); }

        protected override void Dispose(bool disposing)
        {
            if (disposing && frame != null) frame.Dispose();
            base.Dispose(disposing);
        }
    }

    /// <summary>Window of the own transmission: picture, mouse, keyboard and controller.</summary>
    class ViewerForm : Form
    {
        readonly LinkClient link;
        readonly FramePanel panel = new FramePanel { Dock = DockStyle.Fill };
        readonly string baseTitle;
        static readonly Font IconFont = LoadIconFont();
        readonly ToolStripButton stopButton;
        readonly System.Windows.Forms.Timer padTimer = new System.Windows.Forms.Timer { Interval = 8 };
        bool mouseDown, pending, fullscreen;
        int frames, fps;
        DateTime fpsStart = DateTime.UtcNow;
        uint lastPacket = uint.MaxValue;
        bool padSeen;
        long lastMove;
        FormBorderStyle oldBorder;
        FormWindowState oldState;

        public ViewerForm(LinkClient link, string title)
        {
            this.link = link;
            baseTitle = "DroidLink – " + title;
            Text = baseTitle;
            Icon = MainForm.AppIcon;
            BackColor = Color.Black;
            KeyPreview = true;
            double ratio = link.Height > 0 ? (double)link.Width / link.Height : 9.0 / 19.5;
            int h = Math.Min(Screen.PrimaryScreen.WorkingArea.Height - 120, 900);
            ClientSize = new Size(Math.Max(Theme.Px(380), (int)(h * ratio)), h + Theme.Px(38));
            StartPosition = FormStartPosition.CenterScreen;

            // Icon bar (Segoe MDL2 Assets, Windows 10/11) so that everything fits next to a narrow phone picture.
            var bar = new ToolStrip { GripStyle = ToolStripGripStyle.Hidden, Padding = new Padding(Theme.Px(6), Theme.Px(3), Theme.Px(6), Theme.Px(3)) };
            bar.Items.Add(Icon_("", "Zurück", "Zurück (Rechtsklick)", () => link.Action(Proto.ActBack)));
            bar.Items.Add(Icon_("", "Home", "Home (Mittelklick)", () => link.Action(Proto.ActHome)));
            bar.Items.Add(Icon_("", "Übersicht", "Zuletzt verwendete Apps", () => link.Action(Proto.ActRecents)));
            bar.Items.Add(Icon_("", "Benachr.", "Benachrichtigungen", () => link.Action(Proto.ActNotifications)));
            bar.Items.Add(new ToolStripSeparator());
            var quality = new ToolStripDropDownButton(IconFont != null ? "" : "Qualität") { ToolTipText = "Qualität", ShowDropDownArrow = IconFont == null };
            if (IconFont != null) quality.Font = IconFont;
            foreach (var q in new[] { new[] { "720p, 30 fps", "1280", "65", "30" }, new[] { "1080p, 30 fps", "1920", "70", "30" }, new[] { "1080p, 60 fps", "1920", "65", "60" }, new[] { "Spar-Modus (540p)", "960", "50", "24" }, new[] { "Volle Auflösung", "0", "80", "30" } })
            {
                var item = q;
                var mi = new ToolStripMenuItem(item[0], null, (s, e) => link.Config(int.Parse(item[1]), int.Parse(item[2]), int.Parse(item[3]))) { Font = Theme.Font(9.5f) };
                quality.DropDownItems.Add(mi);
            }
            bar.Items.Add(quality);
            bar.Items.Add(Icon_("", "Vollbild", "Vollbild (F11)", ToggleFullscreen));
            stopButton = Button("■ Stoppen", StopTransmission);
            stopButton.Alignment = ToolStripItemAlignment.Right;
            stopButton.Tag = "danger";
            stopButton.ForeColor = Theme.DangerText;
            stopButton.Font = Theme.Semibold(9.5f);
            stopButton.Padding = new Padding(Theme.Px(8), Theme.Px(2), Theme.Px(8), Theme.Px(2));
            stopButton.ToolTipText = "Übertragung stoppen: beendet die Bildschirmaufnahme am Handy. Fenster schließen trennt nur.";
            bar.Items.Add(stopButton);
            Controls.Add(panel);
            Controls.Add(bar);

            link.Frame += OnFrame;
            link.Closed += reason => BeginInvokeSafe(() =>
            {
                if (Stopped) return; // StopTransmission closes the window itself
                Info(reason);
                DarkMessage.Show(this, reason, "DroidLink", MessageBoxButtons.OK, MessageBoxIcon.Information);
                Close();
            });
            panel.MouseDown += OnMouseDown;
            panel.MouseMove += OnMouseMove;
            panel.MouseUp += OnMouseUp;
            panel.MouseWheel += (s, e) => { var p = Norm(e.Location); if (p != null) link.Scroll(p.Value.X, p.Value.Y, 0, e.Delta / 120.0); };
            padTimer.Tick += PollPad;
            padTimer.Start();
            Shown += (s, e) => panel.Focus();
            FormClosed += (s, e) => { padTimer.Stop(); link.Dispose(); };
            Theme.Apply(this);
        }

        /// <summary>Status in the title bar (picture size, frame rate, …).</summary>
        void Info(string text) { Text = baseTitle + " · " + text; }

        static Font LoadIconFont()
        {
            try
            {
                var f = new Font("Segoe MDL2 Assets", 11f);
                return f.Name == "Segoe MDL2 Assets" ? f : null;
            }
            catch { return null; }
        }

        /// <summary>Icon button with a tooltip; plain text where the icon font is missing.</summary>
        static ToolStripButton Icon_(string glyph, string fallback, string tip, Action a)
        {
            var b = Button(IconFont != null ? glyph : fallback, a);
            if (IconFont != null) b.Font = IconFont;
            b.ToolTipText = tip;
            b.Padding = new Padding(Theme.Px(6), Theme.Px(2), Theme.Px(6), Theme.Px(2));
            return b;
        }

        static ToolStripButton Button(string text, Action a)
        {
            var b = new ToolStripButton(text);
            b.Click += (s, e) => a();
            return b;
        }

        /// <summary>True once the transmission was stopped from here (button or main window).</summary>
        public bool Stopped { get; private set; }

        /// <summary>Ends the transmission on the phone, then closes the window.</summary>
        public void StopTransmission()
        {
            if (Stopped) return;
            Stopped = true;
            stopButton.Enabled = false;
            Info("stoppe die Übertragung …");
            ThreadPool.QueueUserWorkItem(_ =>
            {
                link.StopTransmission(2500);
                BeginInvokeSafe(Close);
            });
        }

        void BeginInvokeSafe(Action a)
        {
            if (IsDisposed || !IsHandleCreated) return;
            try { BeginInvoke(a); } catch { }
        }

        void OnFrame(Bitmap bmp)
        {
            // Only one picture waits for the window: a slow window skips frames instead of piling them up.
            if (pending) { bmp.Dispose(); return; }
            pending = true;
            BeginInvokeSafe(() =>
            {
                pending = false;
                panel.SetFrame(bmp);
                frames++;
                var now = DateTime.UtcNow;
                if ((now - fpsStart).TotalSeconds >= 1)
                {
                    fps = frames;
                    frames = 0;
                    fpsStart = now;
                    Info(bmp.Width + "×" + bmp.Height + " · " + fps + " fps" + (padSeen ? " · Controller aktiv" : ""));
                }
            });
        }

        PointF? Norm(Point p)
        {
            var r = panel.Picture;
            if (r.Width <= 0 || r.Height <= 0) return null;
            return new PointF(Math.Max(0, Math.Min(1, (float)(p.X - r.X) / r.Width)), Math.Max(0, Math.Min(1, (float)(p.Y - r.Y) / r.Height)));
        }

        void OnMouseDown(object sender, MouseEventArgs e)
        {
            panel.Focus();
            if (e.Button == MouseButtons.Right) { link.Action(Proto.ActBack); return; }
            if (e.Button == MouseButtons.Middle) { link.Action(Proto.ActHome); return; }
            if (e.Button != MouseButtons.Left) return;
            var p = Norm(e.Location);
            if (p == null || !panel.Picture.Contains(e.Location)) return;
            mouseDown = true;
            link.Touch(0, p.Value.X, p.Value.Y);
        }

        void OnMouseMove(object sender, MouseEventArgs e)
        {
            if (!mouseDown) return;
            long now = Stopwatch.GetTimestamp();
            if (now - lastMove < Stopwatch.Frequency / 200) return; // at most 200 moves per second
            lastMove = now;
            var p = Norm(e.Location);
            if (p != null) link.Touch(2, p.Value.X, p.Value.Y);
        }

        void OnMouseUp(object sender, MouseEventArgs e)
        {
            if (!mouseDown || e.Button != MouseButtons.Left) return;
            mouseDown = false;
            var p = Norm(e.Location);
            if (p != null) link.Touch(1, p.Value.X, p.Value.Y);
        }

        protected override void OnKeyDown(KeyEventArgs e)
        {
            if (e.KeyCode == Keys.F11) { ToggleFullscreen(); e.Handled = true; return; }
            if (e.Control && e.KeyCode == Keys.V)
            {
                // Paste the PC clipboard as text on the phone.
                try { if (Clipboard.ContainsText()) link.Text(Clipboard.GetText()); } catch { }
                e.Handled = true;
                return;
            }
            bool printable = !e.Control && !e.Alt && Keymap.Android(e.KeyCode) != 0 &&
                ((e.KeyCode >= Keys.A && e.KeyCode <= Keys.Z) || (e.KeyCode >= Keys.D0 && e.KeyCode <= Keys.D9) || e.KeyCode == Keys.Space);
            int code = Keymap.Android(e.KeyCode);
            // Letters, digits and space come as text (KeyPress, with the PC keyboard layout); the rest as keys.
            if (code != 0 && !printable)
            {
                link.Key(0, code, Keymap.Meta(e.Modifiers));
                e.Handled = true;
                e.SuppressKeyPress = e.Control || e.Alt || code == 66 || code == 67 || code == 61 || code == 4;
            }
            base.OnKeyDown(e);
        }

        protected override void OnKeyUp(KeyEventArgs e)
        {
            int code = Keymap.Android(e.KeyCode);
            bool printable = !e.Control && !e.Alt &&
                ((e.KeyCode >= Keys.A && e.KeyCode <= Keys.Z) || (e.KeyCode >= Keys.D0 && e.KeyCode <= Keys.D9) || e.KeyCode == Keys.Space);
            if (code != 0 && !printable) link.Key(1, code, Keymap.Meta(e.Modifiers));
            base.OnKeyUp(e);
        }

        protected override void OnKeyPress(KeyPressEventArgs e)
        {
            if (e.KeyChar >= ' ' && e.KeyChar != (char)127) link.Text(e.KeyChar.ToString());
            e.Handled = true;
            base.OnKeyPress(e);
        }

        void PollPad(object sender, EventArgs e)
        {
            XInput.State s;
            if (!XInput.TryGet(0, out s)) return;
            if (s.Packet == lastPacket) return;
            lastPacket = s.Packet;
            padSeen = true;
            int buttons, lx, ly, rx, ry, lt, rt, hat;
            XInput.Convert(s.Pad, out buttons, out lx, out ly, out rx, out ry, out lt, out rt, out hat);
            link.Gamepad(buttons, lx, ly, rx, ry, lt, rt, hat);
        }

        void ToggleFullscreen()
        {
            if (!fullscreen)
            {
                oldBorder = FormBorderStyle;
                oldState = WindowState;
                FormBorderStyle = FormBorderStyle.None;
                WindowState = FormWindowState.Normal;
                WindowState = FormWindowState.Maximized;
            }
            else
            {
                FormBorderStyle = oldBorder;
                WindowState = oldState;
            }
            fullscreen = !fullscreen;
        }
    }

    /// <summary>Small input dialog (PIN, addresses).</summary>
    /// <summary>
    /// QR code for "Pair device with QR code" of wireless debugging: byte mode, error correction level M, versions
    /// 1–10. Follows ISO/IEC 18004 like the reference implementation by Project Nayuki (MIT).
    /// </summary>
    static class QrCode
    {
        static readonly int[] EccPerBlock = { -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26 };
        static readonly int[] Blocks = { -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5 };

        class Grid
        {
            public readonly int Ver, Size;
            public readonly bool[,] Dark, Fixed; // [y, x]
            public Grid(int ver) { Ver = ver; Size = ver * 4 + 17; Dark = new bool[Size, Size]; Fixed = new bool[Size, Size]; }
            public void Set(int x, int y, bool dark) { Dark[y, x] = dark; Fixed[y, x] = true; }
        }

        /// <summary>Modules ([y, x], true = dark) of the smallest code for the text; mask -1 picks the best one.</summary>
        public static bool[,] Encode(string text, int mask = -1)
        {
            byte[] data = Encoding.UTF8.GetBytes(text);
            int ver = 1;
            while (ver <= 10 && 4 + (ver < 10 ? 8 : 16) + data.Length * 8 > DataCodewords(ver) * 8) ver++;
            if (ver > 10) throw new ArgumentException("Text zu lang für den QR-Code");
            var bits = new List<bool>();
            Append(bits, 4, 4); // byte mode
            Append(bits, data.Length, ver < 10 ? 8 : 16);
            foreach (byte b in data) Append(bits, b, 8);
            int capacity = DataCodewords(ver) * 8;
            Append(bits, 0, Math.Min(4, capacity - bits.Count));
            Append(bits, 0, (8 - bits.Count % 8) % 8);
            for (int pad = 0xEC; bits.Count < capacity; pad ^= 0xEC ^ 0x11) Append(bits, pad, 8);
            var codewords = new byte[bits.Count / 8];
            for (int i = 0; i < bits.Count; i++) if (bits[i]) codewords[i >> 3] |= (byte)(1 << (7 - (i & 7)));

            var g = new Grid(ver);
            DrawFunctions(g);
            DrawCodewords(g, AddEcc(codewords, ver));
            if (mask < 0)
            {
                int best = int.MaxValue;
                for (int m = 0; m < 8; m++)
                {
                    ApplyMask(g, m);
                    DrawFormat(g, m);
                    int p = Penalty(g);
                    if (p < best) { best = p; mask = m; }
                    ApplyMask(g, m); // XOR again = undo
                }
            }
            ApplyMask(g, mask);
            DrawFormat(g, mask);
            return g.Dark;
        }

        /// <summary>Black on white with the quiet zone of 4 modules.</summary>
        public static Bitmap Render(bool[,] m, int scale)
        {
            int n = m.GetLength(0), quiet = 4, size = (n + 2 * quiet) * scale;
            var bmp = new Bitmap(size, size);
            using (var gr = Graphics.FromImage(bmp))
            {
                gr.Clear(Color.White);
                for (int y = 0; y < n; y++)
                    for (int x = 0; x < n; x++)
                        if (m[y, x]) gr.FillRectangle(Brushes.Black, (x + quiet) * scale, (y + quiet) * scale, scale, scale);
            }
            return bmp;
        }

        /// <summary>Rows of 0 and 1 (tests).</summary>
        public static string Text(bool[,] m)
        {
            var sb = new StringBuilder();
            for (int y = 0; y < m.GetLength(0); y++)
            {
                for (int x = 0; x < m.GetLength(1); x++) sb.Append(m[y, x] ? '1' : '0');
                sb.Append('\n');
            }
            return sb.ToString();
        }

        static int RawModules(int ver)
        {
            int r = (16 * ver + 128) * ver + 64;
            if (ver >= 2)
            {
                int n = ver / 7 + 2;
                r -= (25 * n - 10) * n - 55;
                if (ver >= 7) r -= 36;
            }
            return r;
        }

        static int DataCodewords(int ver) { return RawModules(ver) / 8 - EccPerBlock[ver] * Blocks[ver]; }

        static void Append(List<bool> bits, int value, int len)
        {
            for (int i = len - 1; i >= 0; i--) bits.Add(((value >> i) & 1) != 0);
        }

        static bool Bit(int x, int i) { return ((x >> i) & 1) != 0; }

        static byte[] AddEcc(byte[] data, int ver)
        {
            int nb = Blocks[ver], ecc = EccPerBlock[ver], raw = RawModules(ver) / 8;
            int shortBlocks = nb - raw % nb, shortLen = raw / nb;
            var div = RsDivisor(ecc);
            var blocks = new List<byte[]>();
            for (int i = 0, k = 0; i < nb; i++)
            {
                int len = shortLen - ecc + (i < shortBlocks ? 0 : 1);
                var dat = new byte[len];
                Array.Copy(data, k, dat, 0, len);
                k += len;
                var block = new byte[shortLen + 1];
                Array.Copy(dat, block, len);
                Array.Copy(RsRemainder(dat, div), 0, block, block.Length - ecc, ecc);
                blocks.Add(block);
            }
            var result = new List<byte>();
            for (int i = 0; i < blocks[0].Length; i++)
                for (int j = 0; j < blocks.Count; j++)
                    if (i != shortLen - ecc || j >= shortBlocks) result.Add(blocks[j][i]);
            return result.ToArray();
        }

        static byte[] RsDivisor(int degree)
        {
            var r = new byte[degree];
            r[degree - 1] = 1;
            int root = 1;
            for (int i = 0; i < degree; i++)
            {
                for (int j = 0; j < degree; j++)
                {
                    r[j] = Mul(r[j], root);
                    if (j + 1 < degree) r[j] ^= r[j + 1];
                }
                root = Mul(root, 2);
            }
            return r;
        }

        static byte[] RsRemainder(byte[] data, byte[] div)
        {
            var r = new byte[div.Length];
            foreach (byte b in data)
            {
                int f = b ^ r[0];
                Array.Copy(r, 1, r, 0, r.Length - 1);
                r[r.Length - 1] = 0;
                for (int i = 0; i < r.Length; i++) r[i] ^= Mul(div[i], f);
            }
            return r;
        }

        static byte Mul(int x, int y)
        {
            int z = 0;
            for (int i = 7; i >= 0; i--)
            {
                z = (z << 1) ^ ((z >> 7) * 0x11D);
                z ^= ((y >> i) & 1) * x;
            }
            return (byte)z;
        }

        static void DrawFunctions(Grid g)
        {
            int n = g.Size;
            for (int i = 0; i < n; i++) { g.Set(6, i, i % 2 == 0); g.Set(i, 6, i % 2 == 0); }
            Finder(g, 3, 3);
            Finder(g, n - 4, 3);
            Finder(g, 3, n - 4);
            var pos = AlignPositions(g.Ver);
            int c = pos.Length;
            for (int i = 0; i < c; i++)
                for (int j = 0; j < c; j++)
                    if (!(i == 0 && j == 0 || i == 0 && j == c - 1 || i == c - 1 && j == 0)) Align(g, pos[i], pos[j]);
            DrawFormat(g, 0);
            DrawVersion(g);
        }

        static void Finder(Grid g, int x, int y)
        {
            for (int dy = -4; dy <= 4; dy++)
                for (int dx = -4; dx <= 4; dx++)
                {
                    int d = Math.Max(Math.Abs(dx), Math.Abs(dy)), xx = x + dx, yy = y + dy;
                    if (xx >= 0 && xx < g.Size && yy >= 0 && yy < g.Size) g.Set(xx, yy, d != 2 && d != 4);
                }
        }

        static void Align(Grid g, int x, int y)
        {
            for (int dy = -2; dy <= 2; dy++)
                for (int dx = -2; dx <= 2; dx++) g.Set(x + dx, y + dy, Math.Max(Math.Abs(dx), Math.Abs(dy)) != 1);
        }

        static int[] AlignPositions(int ver)
        {
            if (ver == 1) return new int[0];
            int n = ver / 7 + 2, size = ver * 4 + 17;
            int step = (ver * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
            var r = new int[n];
            r[0] = 6;
            for (int i = n - 1, pos = size - 7; i >= 1; i--, pos -= step) r[i] = pos;
            return r;
        }

        static void DrawFormat(Grid g, int mask)
        {
            int data = mask; // level M has the format bits 00
            int rem = data;
            for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >> 9) * 0x537);
            int bits = (data << 10 | rem) ^ 0x5412;
            int n = g.Size;
            for (int i = 0; i <= 5; i++) g.Set(8, i, Bit(bits, i));
            g.Set(8, 7, Bit(bits, 6));
            g.Set(8, 8, Bit(bits, 7));
            g.Set(7, 8, Bit(bits, 8));
            for (int i = 9; i < 15; i++) g.Set(14 - i, 8, Bit(bits, i));
            for (int i = 0; i < 8; i++) g.Set(n - 1 - i, 8, Bit(bits, i));
            for (int i = 8; i < 15; i++) g.Set(8, n - 15 + i, Bit(bits, i));
            g.Set(8, n - 8, true);
        }

        static void DrawVersion(Grid g)
        {
            if (g.Ver < 7) return;
            int rem = g.Ver;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
            int bits = g.Ver << 12 | rem;
            for (int i = 0; i < 18; i++)
            {
                bool b = Bit(bits, i);
                int a = g.Size - 11 + i % 3, c = i / 3;
                g.Set(a, c, b);
                g.Set(c, a, b);
            }
        }

        static void DrawCodewords(Grid g, byte[] data)
        {
            int i = 0, n = g.Size;
            for (int right = n - 1; right >= 1; right -= 2)
            {
                if (right == 6) right = 5;
                for (int vert = 0; vert < n; vert++)
                    for (int j = 0; j < 2; j++)
                    {
                        int x = right - j;
                        bool up = ((right + 1) & 2) == 0;
                        int y = up ? n - 1 - vert : vert;
                        if (!g.Fixed[y, x] && i < data.Length * 8)
                        {
                            g.Dark[y, x] = Bit(data[i >> 3], 7 - (i & 7));
                            i++;
                        }
                    }
            }
        }

        static void ApplyMask(Grid g, int m)
        {
            for (int y = 0; y < g.Size; y++)
                for (int x = 0; x < g.Size; x++)
                {
                    bool inv;
                    switch (m)
                    {
                        case 0: inv = (x + y) % 2 == 0; break;
                        case 1: inv = y % 2 == 0; break;
                        case 2: inv = x % 3 == 0; break;
                        case 3: inv = (x + y) % 3 == 0; break;
                        case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                        case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                        case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                        default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                    }
                    if (inv && !g.Fixed[y, x]) g.Dark[y, x] = !g.Dark[y, x];
                }
        }

        /// <summary>The standard's penalty (runs, 2×2 blocks, finder-like patterns, dark share): lower reads better.</summary>
        static int Penalty(Grid g)
        {
            int n = g.Size, p = 0;
            for (int line = 0; line < n; line++)
                for (int col = 0; col < 2; col++)
                {
                    int run = 0;
                    bool last = false;
                    for (int i = 0; i < n; i++)
                    {
                        bool c = col == 0 ? g.Dark[line, i] : g.Dark[i, line];
                        if (i > 0 && c == last) { run++; if (run == 5) p += 3; else if (run > 5) p++; }
                        else { run = 1; last = c; }
                    }
                }
            for (int y = 0; y + 1 < n; y++)
                for (int x = 0; x + 1 < n; x++)
                {
                    bool c = g.Dark[y, x];
                    if (c == g.Dark[y, x + 1] && c == g.Dark[y + 1, x] && c == g.Dark[y + 1, x + 1]) p += 3;
                }
            bool[] pa = { true, false, true, true, true, false, true, false, false, false, false };
            bool[] pb = { false, false, false, false, true, false, true, true, true, false, true };
            for (int line = 0; line < n; line++)
                for (int start = 0; start + 11 <= n; start++)
                    for (int col = 0; col < 2; col++)
                    {
                        bool ma = true, mb = true;
                        for (int k = 0; k < 11 && (ma || mb); k++)
                        {
                            bool c = col == 0 ? g.Dark[line, start + k] : g.Dark[start + k, line];
                            if (c != pa[k]) ma = false;
                            if (c != pb[k]) mb = false;
                        }
                        if (ma) p += 40;
                        if (mb) p += 40;
                    }
            int dark = 0;
            foreach (bool c in g.Dark) if (c) dark++;
            int total = n * n;
            p += ((Math.Abs(dark * 20 - total * 10) + total - 1) / total - 1) * 10;
            return p;
        }
    }

    /// <summary>One line of "adb mdns services": instance name, service type and address.</summary>
    class MdnsService
    {
        public string Name, Type, Addr;
    }

    static class Mdns
    {
        public static List<MdnsService> Parse(string output)
        {
            var list = new List<MdnsService>();
            foreach (var raw in (output ?? "").Split('\n'))
            {
                var p = raw.Trim().Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (p.Length < 3 || !p[1].StartsWith("_adb")) continue;
                list.Add(new MdnsService { Name = p[0], Type = p[1], Addr = p[p.Length - 1] });
            }
            return list;
        }

        /// <summary>Random text for the QR code (no characters that need escaping in WIFI:…;;).</summary>
        public static string RandomText(int length)
        {
            const string chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
            var bytes = new byte[length];
            using (var rng = new RNGCryptoServiceProvider()) rng.GetBytes(bytes);
            return new string(bytes.Select(b => chars[b % chars.Length]).ToArray());
        }

        /// <summary>What the phone scans: Android's format for pairing with wireless debugging.</summary>
        public static string QrText(string name, string password)
        {
            return "WIFI:T:ADB;S:" + name + ";P:" + password + ";;";
        }
    }

    /// <summary>Shows the pairing QR code while DroidLink waits for the phone (modeless; closing it cancels).</summary>
    class QrPairForm : Form
    {
        readonly Label status = new Label { Dock = DockStyle.Bottom, Height = Theme.Px(44), TextAlign = ContentAlignment.MiddleCenter, Font = Theme.Semibold(10f), ForeColor = Theme.Teal };
        public volatile bool Cancelled;

        public QrPairForm(Bitmap qr)
        {
            Text = "Mit QR-Code koppeln – DroidLink";
            Icon = MainForm.AppIcon;
            Font = new Font("Segoe UI", 9.5f);
            ClientSize = new Size(Theme.Px(460), Theme.Px(640));
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = MinimizeBox = false;
            StartPosition = FormStartPosition.CenterParent;
            var info = new Label
            {
                Dock = DockStyle.Top, Height = Theme.Px(104), Padding = new Padding(Theme.Px(18), Theme.Px(14), Theme.Px(18), 0),
                Text = "Am Handy: Einstellungen → Entwickleroptionen → Drahtloses Debugging → „Gerät über QR-Code koppeln“ " +
                       "und diesen Code scannen.\nPC und Handy müssen im selben WLAN sein. Fragt Windows nach dem Netzwerkzugriff für adb: „Zulassen“.",
            };
            // The code itself stays black on white (with its quiet zone), as scanners expect.
            var card = new CardPanel { Dock = DockStyle.Fill, Padding = new Padding(Theme.Px(16)) };
            var pic = new PictureBox { Dock = DockStyle.Fill, Image = qr, SizeMode = PictureBoxSizeMode.Zoom, BackColor = Theme.Card };
            card.Controls.Add(pic);
            var middle = new Panel { Dock = DockStyle.Fill, Padding = new Padding(Theme.Px(24), 0, Theme.Px(24), 0) };
            middle.Controls.Add(card);
            var footer = new Panel { Dock = DockStyle.Bottom, Height = Theme.Px(62), BackColor = Theme.Card };
            var cancel = new DarkButton("Abbrechen");
            cancel.Location = new Point(ClientSize.Width - cancel.PreferredSize.Width - Theme.Px(18), (footer.Height - cancel.PreferredSize.Height) / 2);
            cancel.Click += (s, e) => Close();
            footer.Controls.Add(cancel);
            Controls.Add(middle);
            Controls.Add(info);
            Controls.Add(status);
            Controls.Add(footer);
            CancelButton = cancel;
            SetStatus("Warte auf das Handy …");
            FormClosing += (s, e) => Cancelled = true;
            Theme.Apply(this);
        }

        public void SetStatus(string text)
        {
            if (IsDisposed) return;
            if (InvokeRequired) { try { BeginInvoke(new Action<string>(SetStatus), text); } catch { } return; }
            status.Text = text;
        }
    }

    static class Ask
    {
        public static string Text(IWin32Window owner, string title, string label, string value)
        {
            int pad = Theme.Px(20), w = Theme.Px(400);
            using (var f = new Form { Text = title, FormBorderStyle = FormBorderStyle.FixedDialog, MinimizeBox = false, MaximizeBox = false, ShowInTaskbar = false, StartPosition = FormStartPosition.CenterParent, Font = Theme.Font(9.75f) })
            {
                var l = new Label { Text = label, Left = pad, Top = pad, Width = w - 2 * pad, Height = Theme.Px(24) };
                var t = new TextBox { Text = value ?? "", Left = pad, Top = pad + Theme.Px(30), Width = w - 2 * pad, Font = Theme.Font(11f) };
                var footer = new Panel { Dock = DockStyle.Bottom, Height = Theme.Px(62), BackColor = Theme.Card };
                var ok = new DarkButton("OK", ButtonKind.Primary) { DialogResult = DialogResult.OK, AutoSize = false, Size = new Size(Theme.Px(96), Theme.Px(34)) };
                var cancel = new DarkButton("Abbrechen") { DialogResult = DialogResult.Cancel, AutoSize = false, Size = new Size(Theme.Px(110), Theme.Px(34)) };
                cancel.Location = new Point(w - pad - cancel.Width, Theme.Px(14));
                ok.Location = new Point(cancel.Left - Theme.Px(8) - ok.Width, Theme.Px(14));
                footer.Controls.Add(ok);
                footer.Controls.Add(cancel);
                f.ClientSize = new Size(w, t.Top + Theme.Px(34) + pad + footer.Height);
                f.Controls.AddRange(new Control[] { l, t, footer });
                f.AcceptButton = ok;
                f.CancelButton = cancel;
                Theme.Apply(f);
                return f.ShowDialog(owner) == DialogResult.OK ? t.Text.Trim() : null;
            }
        }
    }

    partial class MainForm : Form
    {
        public static readonly Icon AppIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);

        readonly Tools tools;
        readonly DarkList devices = new DarkList
        {
            Font = new Font("Segoe UI", 10f),
            Cue = "Noch kein Handy gefunden.\nUSB-Kabel anstecken (USB-Debugging an) oder in der DroidLink-App „Übertragung starten“, dann „Suchen“.",
        };
        readonly RichTextBox log = Theme.LogBox();
        readonly ComboBox size = Combo("1280", "1024", "1600", "1920", "Original");
        readonly ComboBox bitrate = Combo("8 Mbit/s", "4 Mbit/s", "16 Mbit/s", "24 Mbit/s");
        readonly ComboBox fps = Combo("60", "30", "90", "120");
        readonly CheckBox audio = new DarkCheck { Text = "Ton übertragen (Android 11+)" };
        readonly CheckBox controller = new DarkCheck { Text = "Controller (als echtes Gamepad am Handy)" };
        readonly CheckBox uhidKeyboard = new DarkCheck { Text = "Tastatur als Hardware-Tastatur (für Spiele)" };
        readonly CheckBox screenOff = new DarkCheck { Text = "Handy-Display ausschalten" };
        readonly CheckBox stayAwake = new DarkCheck { Text = "Handy wach halten" };
        readonly TextBox pairAddr = new TextBox { Width = Theme.Px(140) };
        readonly TextBox pairCode = new TextBox { Width = Theme.Px(70) };
        readonly TextBox connectAddr = new TextBox { Width = Theme.Px(140) };
        readonly List<Control> busyControls = new List<Control>();
        bool busy;
        // Transmissions started from here, for "Übertragung stoppen".
        readonly DarkButton stopAll;
        readonly List<ViewerForm> viewers = new List<ViewerForm>();
        readonly List<Process> scrcpyRunning = new List<Process>();
        readonly HashSet<Process> scrcpyStopped = new HashSet<Process>();

        static ComboBox Combo(params string[] items)
        {
            var c = new DarkCombo { Width = 120 };
            c.Items.AddRange(items);
            c.SelectedIndex = 0;
            return c;
        }

        public MainForm()
        {
            tools = new Tools(Log);
            Text = "DroidLink " + (Program.Build == "0" ? "(lokal)" : "1.0." + Program.Build) + " – Handy am PC steuern";
            Icon = AppIcon;
            Font = new Font("Segoe UI", 9.5f);
            ClientSize = new Size(Theme.Px(1040), Theme.Px(740));
            MinimumSize = new Size(Theme.Px(920), Theme.Px(640));
            StartPosition = FormStartPosition.CenterScreen;

            var root = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 2, Padding = new Padding(Theme.Px(10)) };
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 55));
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 45));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 64));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 36));
            Controls.Add(root);
            Controls.Add(new AppHeader("DroidLink", "Handy-Bildschirm am PC – steuern mit Maus, Tastatur und Controller",
                Program.Build == "0" ? "lokal" : "Version 1.0." + Program.Build, AppIcon));

            // ---- left: devices
            var left = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 3, ColumnCount = 1 };
            left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            left.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            left.Controls.Add(Heading("Handys", "USB, WLAN-ADB und DroidLink-App im WLAN"));
            devices.Dock = DockStyle.Fill;
            devices.Margin = new Padding(0, Theme.Px(4), 0, Theme.Px(8));
            devices.DoubleClick += (s, e) => ConnectScrcpyOrApp();
            left.Controls.Add(devices);
            var buttons = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill, WrapContents = true, Margin = new Padding(0) };
            buttons.Controls.Add(Btn("Suchen", Refresh_));
            buttons.Controls.Add(Btn("Mit scrcpy verbinden", ConnectScrcpy, ButtonKind.Primary));
            buttons.Controls.Add(Btn("Mit DroidLink verbinden", ConnectApp, ButtonKind.Primary));
            buttons.Controls.Add(Btn("App aufs Handy + einrichten", SetupApp));
            // Not a busy control: stopping must work while something else runs.
            stopAll = new DarkButton("■ Übertragung stoppen", ButtonKind.Danger) { Enabled = false };
            stopAll.Click += (s, e) => StopAll();
            buttons.Controls.Add(stopAll);
            left.Controls.Add(buttons);
            root.Controls.Add(Card(left), 0, 0);

            // ---- right: Wi-Fi ADB and options as two tabs (no scrolling)
            var wifi = Page();
            wifi.Controls.Add(Hint("Am einfachsten mit QR-Code: am Handy Entwickleroptionen → Drahtloses Debugging → „Gerät über QR-Code koppeln“ und den Code scannen."));
            wifi.Controls.Add(Btn("Mit QR-Code koppeln", PairQr, ButtonKind.Primary));
            wifi.Controls.Add(Hint("Oder mit Kopplungscode: „Gerät mit Kopplungscode koppeln“, Adresse (IP:Port) und Code hier eintragen."));
            wifi.Controls.Add(Row(FieldLabel("Kopplung"), pairAddr, pairCode, Btn("Koppeln", Pair)));
            wifi.Controls.Add(Hint("Danach verbinden mit der Adresse oben auf der Seite „Drahtloses Debugging“ (andere Port-Nummer als beim Koppeln):"));
            wifi.Controls.Add(Row(FieldLabel("Adresse"), connectAddr, Btn("Verbinden", ConnectAdbWifi)));
            var options = Page();
            options.Controls.Add(Row(FieldLabel("Größe"), size, new Label { Text = "Bitrate", AutoSize = true, Margin = new Padding(Theme.Px(10), 0, 0, 0) }, bitrate));
            options.Controls.Add(Row(FieldLabel("Bilder/s"), fps));
            foreach (var c in new Control[] { audio, controller, uhidKeyboard, screenOff, stayAwake }) options.Controls.Add(c);
            options.Controls.Add(Hint("Größe, Bitrate, Ton und Hardware-Tastatur gelten für scrcpy. In der DroidLink-Übertragung stellst du die Qualität im Fenster ein; " +
                "Controller und Tastatur-Kürzel brauchen dort Shizuku am Handy."));
            var tabs = new DarkTabs(Theme.Card, Theme.Card);
            tabs.AddPage("WLAN-ADB", wifi);
            tabs.AddPage("Fernzugriff", RemotePage());
            tabs.AddPage("PC freigeben", SharePage());
            tabs.AddPage("Installieren", InstallPage());
            tabs.AddPage("scrcpy-Optionen", options);
            root.Controls.Add(Card(tabs), 1, 0);

            // ---- bottom: log
            var logPanel = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 2, ColumnCount = 1 };
            logPanel.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            logPanel.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            logPanel.Controls.Add(new Label { Text = "PROTOKOLL", AutoSize = true, ForeColor = Theme.Dim, Font = Theme.Semibold(8.5f), Margin = new Padding(0, 0, 0, Theme.Px(6)) });
            log.Dock = DockStyle.Fill;
            log.BackColor = Theme.Card;
            log.Margin = new Padding(0);
            logPanel.Controls.Add(log);
            var logCard = Card(logPanel);
            root.Controls.Add(logCard, 0, 1);
            root.SetColumnSpan(logCard, 2);

            LoadOptions();
            FormClosing += (s, e) => SaveOptions();
            Shown += (s, e) => RunBusy(() =>
            {
                try
                {
                    string old = Application.ExecutablePath + ".old";
                    if (File.Exists(old)) File.Delete(old);
                }
                catch { }
                CheckSelfUpdate();
                FindDevices();
            });
            Theme.Apply(this);
        }

        // ---------------------------------------------------------------- small UI helpers

        DarkButton Btn(string text, Action a, ButtonKind kind = ButtonKind.Normal)
        {
            var b = new DarkButton(text, kind);
            b.Click += (s, e) => a();
            busyControls.Add(b);
            return b;
        }

        static CardPanel Card(Control content)
        {
            content.Dock = DockStyle.Fill;
            var c = new CardPanel { Dock = DockStyle.Fill };
            c.Controls.Add(content);
            return c;
        }

        /// <summary>Section title with a dim note next to it.</summary>
        static Control Heading(string title, string note)
        {
            var p = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0, Theme.Px(4), 0, Theme.Px(4)) };
            p.Controls.Add(new Label { Text = title, AutoSize = true, Font = Theme.Semibold(11.5f), ForeColor = Theme.Text, Margin = new Padding(0) });
            p.Controls.Add(new Label { Text = note, AutoSize = true, ForeColor = Theme.Dim, Margin = new Padding(Theme.Px(6), Theme.Px(5), 0, 0) });
            return p;
        }

        static FlowLayoutPanel Page()
        {
            return new FlowLayoutPanel { FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true, Padding = new Padding(0, Theme.Px(10), 0, 0) };
        }

        static Label Hint(string t) { return new Label { Text = t, MaximumSize = new Size(Theme.Px(400), 0), AutoSize = true, ForeColor = Theme.Dim, Margin = new Padding(0, Theme.Px(4), 0, Theme.Px(4)) }; }

        static Label FieldLabel(string t) { return new Label { Text = t, Width = Theme.Px(68), AutoSize = false, TextAlign = ContentAlignment.MiddleLeft }; }

        /// <summary>A row of fields and buttons, all centred on the button height.</summary>
        static FlowLayoutPanel Row(params Control[] cs)
        {
            var p = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0) };
            int line = Theme.Px(34);
            foreach (var c in cs)
            {
                if (c is DarkButton) continue;
                int h = c is Label && !c.AutoSize ? line : c.PreferredSize.Height;
                if (c is Label && !c.AutoSize) c.Height = line;
                c.Margin = new Padding(c.Margin.Left, Theme.Px(4) + Math.Max(0, (line - h) / 2), Theme.Px(6), Theme.Px(4));
            }
            p.Controls.AddRange(cs);
            return p;
        }

        void Log(string text)
        {
            if (InvokeRequired) { try { BeginInvoke(new Action<string>(Log), text); } catch { } return; }
            Theme.AppendLog(log, DateTime.Now.ToString("HH:mm:ss") + "  ", text);
        }

        T Ui<T>(Func<T> f) { return InvokeRequired ? (T)Invoke(f) : f(); }

        void RunBusy(Action work)
        {
            if (busy) { Log("Bitte warten – es läuft noch etwas."); return; }
            busy = true;
            foreach (var c in busyControls) c.Enabled = false;
            Task.Run(() =>
            {
                try { work(); }
                catch (Exception e) { Log("✗ " + e.Message); }
                finally
                {
                    Ui(() =>
                    {
                        busy = false;
                        foreach (var c in busyControls) c.Enabled = true;
                        return 0;
                    });
                }
            });
        }

        void LoadOptions()
        {
            Pick(size, Store.Get("size", "1280"));
            Pick(bitrate, Store.Get("bitrate", "8 Mbit/s"));
            Pick(fps, Store.Get("fps", "60"));
            audio.Checked = Store.Get("audio", "1") == "1";
            controller.Checked = Store.Get("controller", "1") == "1";
            uhidKeyboard.Checked = Store.Get("uhidKeyboard", "0") == "1";
            screenOff.Checked = Store.Get("screenOff", "0") == "1";
            stayAwake.Checked = Store.Get("stayAwake", "1") == "1";
            connectAddr.Text = Store.Get("connectAddr", "");
        }

        static void Pick(ComboBox c, string v) { int i = c.Items.IndexOf(v); if (i >= 0) c.SelectedIndex = i; }

        void SaveOptions()
        {
            Store.Set("size", (string)size.SelectedItem);
            Store.Set("bitrate", (string)bitrate.SelectedItem);
            Store.Set("fps", (string)fps.SelectedItem);
            Store.Set("audio", audio.Checked ? "1" : "0");
            Store.Set("controller", controller.Checked ? "1" : "0");
            Store.Set("uhidKeyboard", uhidKeyboard.Checked ? "1" : "0");
            Store.Set("screenOff", screenOff.Checked ? "1" : "0");
            Store.Set("stayAwake", stayAwake.Checked ? "1" : "0");
            Store.Set("connectAddr", connectAddr.Text.Trim());
        }

        Device Selected { get { return Ui(() => devices.SelectedItem as Device); } }

        // ---------------------------------------------------------------- devices

        void EnsureTools()
        {
            if (tools.Find()) return;
            tools.Download();
        }

        void Refresh_() { RunBusy(FindDevices); }

        void FindDevices()
        {
            var list = new List<Device>();
            Log("Suche Handys …");
            try
            {
                EnsureTools();
                var r = tools.RunAdb("devices -l", 20000);
                foreach (var line in r.Output.Split('\n').Skip(1))
                {
                    var parts = line.Trim().Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                    if (parts.Length < 2) continue;
                    string serial = parts[0];
                    if (parts[1] == "unauthorized") { Log("  " + serial + ": am Handy „USB-Debugging zulassen“ bestätigen."); continue; }
                    if (parts[1] != "device") continue;
                    string model = parts.FirstOrDefault(p => p.StartsWith("model:"));
                    model = model != null ? model.Substring(6).Replace('_', ' ') : serial;
                    // Wireless debugging serials look like "adb-XXXX._adb-tls-connect._tcp" or "ip:port".
                    bool wifi = serial.Contains(":") || serial.Contains("_adb-tls-connect");
                    // Remote access: the server's or this PC's local port for a phone (Remote.cs).
                    bool remote = serial.StartsWith("127.0.0.1:478");
                    list.Add(new Device { Kind = remote ? DeviceKind.Remote : wifi ? DeviceKind.AdbWifi : DeviceKind.Usb, Serial = serial, Name = model });
                }
                // Paired phones with wireless debugging on, not connected yet.
                var m = tools.RunAdb("mdns services", 10000);
                foreach (var line in m.Output.Split('\n'))
                {
                    if (!line.Contains("_adb-tls-connect")) continue;
                    var parts = line.Trim().Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                    var addr = parts.LastOrDefault(p => p.Contains(":") && char.IsDigit(p[0]));
                    if (addr == null || list.Any(d => d.Serial == addr || d.Serial == parts[0])) continue;
                    list.Add(new Device { Kind = DeviceKind.AdbPaired, Serial = addr, Name = parts[0].Split('.')[0] });
                }
            }
            catch (Exception e) { Log("ADB/scrcpy nicht verfügbar: " + e.Message); }
            try
            {
                foreach (var d in Discovery.Find(1500)) list.Add(d);
            }
            catch (Exception e) { Log("Suche im WLAN fehlgeschlagen: " + e.Message); }
            Ui(() =>
            {
                devices.Items.Clear();
                foreach (var d in list) devices.Items.Add(d);
                if (devices.Items.Count > 0) devices.SelectedIndex = 0;
                return 0;
            });
            Log(list.Count == 0
                ? "Kein Handy gefunden. USB: Kabel und USB-Debugging prüfen. WLAN: in der DroidLink-App „Übertragung starten“ oder unten koppeln."
                : list.Count + " gefunden.");
        }

        void Pair()
        {
            string addr = pairAddr.Text.Trim(), code = pairCode.Text.Trim();
            if (addr.Length == 0 || code.Length == 0) { Log("Adresse und Kopplungscode eintragen."); return; }
            RunBusy(() =>
            {
                EnsureTools();
                var r = tools.RunAdb("pair " + addr + " " + code, 30000);
                Log(r.Output);
                if (r.Output.Contains("Successfully paired")) Log("✓ Gekoppelt. Jetzt mit der Adresse der Seite „Drahtloses Debugging“ verbinden.");
                FindDevices();
            });
        }

        /// <summary>
        /// "Pair device with QR code" like Android Studio: the phone scans WIFI:T:ADB;S:name;P:password;; and then offers a
        /// pairing service with that name in the Wi-Fi (mDNS). adb finds it, pairs with the password and connects.
        /// </summary>
        void PairQr()
        {
            if (busy) { Log("Bitte warten – es läuft noch etwas."); return; }
            string name = "droidlink-" + Mdns.RandomText(6), password = Mdns.RandomText(10);
            var form = new QrPairForm(QrCode.Render(QrCode.Encode(Mdns.QrText(name, password)), 8));
            form.Show(this);
            RunBusy(() =>
            {
                try { PairQrWork(form, name, password); }
                finally { Ui(() => { if (!form.IsDisposed) form.Close(); return 0; }); }
            });
        }

        void PairQrWork(QrPairForm form, string name, string password)
        {
            EnsureTools();
            string check = tools.RunAdb("mdns check", 15000).Output;
            if (check.Contains("unavailable") || check.Contains("ERROR"))
            {
                // A server started without mDNS (e.g. by another program): start it again with mDNS.
                Log("ADB sucht nicht im WLAN (" + check.Split('\n')[0].Trim() + ") – starte ADB neu …");
                tools.RunAdb("kill-server", 15000);
                tools.RunAdb("start-server", 30000);
                check = tools.RunAdb("mdns check", 15000).Output;
            }
            Log("mDNS: " + check.Split('\n')[0].Trim());
            Log("QR-Code angezeigt – am Handy unter Drahtloses Debugging „Gerät über QR-Code koppeln“ scannen.");

            MdnsService pairing = null;
            var end = DateTime.Now.AddMinutes(3);
            while (pairing == null && !form.Cancelled && DateTime.Now < end)
            {
                pairing = Mdns.Parse(tools.RunAdb("mdns services", 10000).Output)
                    .FirstOrDefault(s => s.Name == name && s.Type.StartsWith("_adb-tls-pairing"));
                if (pairing == null) Thread.Sleep(1000);
            }
            if (form.Cancelled) { Log("QR-Kopplung abgebrochen."); return; }
            if (pairing == null)
            {
                Log("✗ In 3 Minuten hat kein Handy den Code gescannt (oder ADB sieht es nicht im WLAN: gleiches WLAN? Windows-Firewall für adb erlaubt?). " +
                    "Alternativ mit Kopplungscode koppeln.");
                return;
            }
            form.SetStatus("Handy gefunden (" + pairing.Addr + ") – kopple …");
            var r = tools.RunAdb("pair " + pairing.Addr + " " + password, 30000);
            Log(r.Output);
            if (!r.Output.Contains("Successfully paired")) { Log("✗ Kopplung fehlgeschlagen – noch einmal versuchen."); return; }

            // adb usually connects to a freshly paired phone by itself; otherwise connect to its mDNS service.
            form.SetStatus("Gekoppelt – verbinde …");
            string ip = pairing.Addr.Substring(0, pairing.Addr.LastIndexOf(':'));
            string serial = null;
            var until = DateTime.Now.AddSeconds(40);
            while (serial == null && DateTime.Now < until && !form.Cancelled)
            {
                var services = Mdns.Parse(tools.RunAdb("mdns services", 10000).Output)
                    .Where(s => s.Type.StartsWith("_adb-tls-connect") && s.Addr.StartsWith(ip + ":")).ToList();
                serial = ConnectedSerial(ip, services);
                if (serial == null && services.Count > 0)
                {
                    Log(tools.RunAdb("connect " + services[0].Addr, 20000).Output);
                    serial = ConnectedSerial(ip, services);
                }
                if (serial == null) Thread.Sleep(1500);
            }
            if (serial != null)
            {
                Log("✓ Per QR-Code gekoppelt und verbunden (" + serial + "). Jetzt „Mit scrcpy verbinden“.");
                Ui(() => { connectAddr.Text = serial.Contains("_adb") ? connectAddr.Text : serial; return 0; });
            }
            else Log("✓ Gekoppelt. Zum Verbinden die Adresse oben auf der Seite „Drahtloses Debugging“ unten bei „Adresse“ eintragen.");
            FindDevices();
        }

        /// <summary>The adb serial of the phone with this IP once it is connected (ip:port or its mDNS name).</summary>
        string ConnectedSerial(string ip, List<MdnsService> connectServices)
        {
            foreach (var line in tools.RunAdb("devices", 15000).Output.Split('\n').Skip(1))
            {
                var p = line.Trim().Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (p.Length < 2 || p[1] != "device") continue;
                if (p[0].StartsWith(ip + ":") || connectServices.Any(s => p[0].StartsWith(s.Name))) return p[0];
            }
            return null;
        }

        void ConnectAdbWifi()
        {
            string addr = connectAddr.Text.Trim();
            if (addr.Length == 0) { Log("Adresse (IP:Port) eintragen."); return; }
            RunBusy(() =>
            {
                EnsureTools();
                var r = tools.RunAdb("connect " + addr, 20000);
                Log(r.Output);
                FindDevices();
            });
        }

        void ConnectScrcpyOrApp()
        {
            var d = Selected;
            if (d == null) return;
            if (d.Kind == DeviceKind.App) ConnectApp(); else ConnectScrcpy();
        }

        string ScrcpyArgs(Device d)
        {
            var a = new List<string> { "-s", "\"" + d.Serial + "\"", "--window-title", "\"DroidLink – " + d.Name.Replace("\"", "") + "\"" };
            string s = (string)Ui(() => size.SelectedItem);
            if (s != "Original") a.Add("--max-size=" + s);
            int mbit = int.Parse(((string)Ui(() => bitrate.SelectedItem)).Split(' ')[0]);
            // Over the internet a high bit rate only makes the picture lag.
            if (d.Kind == DeviceKind.Remote && mbit > 4) { mbit = 4; Log("Fernzugriff: Bitrate auf 4 Mbit/s begrenzt (Internet)."); }
            a.Add("--video-bit-rate=" + mbit + "M");
            a.Add("--max-fps=" + Ui(() => fps.SelectedItem));
            if (!Ui(() => audio.Checked)) a.Add("--no-audio");
            if (Ui(() => controller.Checked)) a.Add("--gamepad=uhid");
            a.Add(Ui(() => uhidKeyboard.Checked) ? "--keyboard=uhid" : "--keyboard=sdk");
            if (Ui(() => screenOff.Checked)) a.Add("--turn-screen-off");
            if (Ui(() => stayAwake.Checked)) a.Add("--stay-awake");
            return string.Join(" ", a);
        }

        void ConnectScrcpy()
        {
            var d = Selected;
            if (d == null) { Log("Erst ein Handy auswählen (USB oder WLAN-ADB)."); return; }
            if (d.Kind == DeviceKind.App) { Log("Dieses Handy ist nur über die DroidLink-App erreichbar: „Mit DroidLink verbinden“ – oder per USB/WLAN-ADB verbinden."); return; }
            SaveOptions();
            RunBusy(() =>
            {
                EnsureTools();
                if (d.Kind == DeviceKind.AdbPaired)
                {
                    var c = tools.RunAdb("connect " + d.Serial, 20000);
                    Log(c.Output);
                    if (!c.Output.Contains("connected")) return;
                }
                string args = ScrcpyArgs(d);
                Log("Starte scrcpy " + tools.Version + ": " + args);
                var p = tools.StartScrcpy(args);
                lock (scrcpyRunning) scrcpyRunning.Add(p);
                p.Exited += (s, e) => ScrcpyExited(p);
                if (p.HasExited) ScrcpyExited(p);
                UpdateStop();
                Log("Steuerung: Maus = Touch, Rechtsklick = Zurück, Mittelklick = Home, Tastatur tippt; Alt+F = Vollbild, Alt+O = Handy-Display aus. Controller: " +
                    (Ui(() => controller.Checked) ? "wird als Gamepad ans Handy weitergegeben." : "aus."));
            });
        }

        void ConnectApp()
        {
            var d = Selected;
            string host;
            int port = Proto.Port;
            string pin = "";
            bool viaAdb = d != null && d.Kind != DeviceKind.App;
            if (d != null && d.Kind == DeviceKind.App)
            {
                host = d.Host;
                port = d.Port;
            }
            else if (viaAdb)
            {
                host = "127.0.0.1"; // adb forward: the app trusts it without PIN
            }
            else
            {
                host = Ask.Text(this, "DroidLink", "IP-Adresse des Handys (steht in der DroidLink-App):", Store.Get("lastHost", ""));
                if (string.IsNullOrEmpty(host)) return;
            }
            if (!viaAdb)
            {
                pin = Ask.Text(this, "DroidLink", "PIN aus der DroidLink-App:", "");
                if (pin == null) return;
            }
            string title = d != null ? d.Name : host;
            Store.Set("lastHost", host);
            RunBusy(() =>
            {
                if (viaAdb)
                {
                    EnsureTools();
                    var f = tools.RunAdb("-s \"" + d.Serial + "\" forward tcp:" + Proto.Port + " tcp:" + Proto.Port, 15000);
                    if (!f.Ok) { Log("Weiterleitung über ADB fehlgeschlagen: " + f.Output); return; }
                    Log("Über ADB weitergeleitet (USB/WLAN-ADB, ohne PIN).");
                }
                var link = new LinkClient();
                try
                {
                    link.Connect(host, port, pin);
                }
                catch (Exception e)
                {
                    link.Dispose();
                    Log("✗ " + e.Message + (viaAdb ? " In der DroidLink-App zuerst „Übertragung starten“." : ""));
                    return;
                }
                Log("✓ Verbunden mit " + link.Name + " (" + link.Width + "×" + link.Height + ").");
                Ui(() =>
                {
                    var v = new ViewerForm(link, title);
                    viewers.Add(v);
                    v.FormClosed += (s, e) =>
                    {
                        viewers.Remove(v);
                        Log(v.Stopped ? "■ DroidLink-Übertragung gestoppt – das Handy nimmt den Bildschirm nicht mehr auf."
                                      : "DroidLink-Fenster geschlossen (nur getrennt – die App am Handy ist weiter bereit, bis du sie stoppst).");
                        UpdateStop();
                    };
                    v.Show(this);
                    UpdateStop();
                    return 0;
                });
            });
        }

        // ---------------------------------------------------------------- stop

        /// <summary>Stops every transmission started from this window: DroidLink windows and scrcpy.</summary>
        void StopAll()
        {
            var vs = viewers.ToList();
            List<Process> ps;
            lock (scrcpyRunning) ps = scrcpyRunning.ToList();
            if (vs.Count == 0 && ps.Count == 0) { Log("Es läuft keine Übertragung von diesem PC aus."); UpdateStop(); return; }
            stopAll.Enabled = false;
            foreach (var v in vs) v.StopTransmission();
            foreach (var p in ps)
            {
                var proc = p;
                lock (scrcpyRunning) scrcpyStopped.Add(proc);
                Task.Run(() =>
                {
                    // Closing its window lets scrcpy end cleanly (the phone's display comes back on); kill it only if it hangs.
                    try
                    {
                        if (!proc.HasExited && !(proc.CloseMainWindow() && proc.WaitForExit(3000))) proc.Kill();
                    }
                    catch { }
                });
            }
            Log("Stoppe " + (vs.Count + ps.Count) + " Übertragung(en) …");
        }

        void ScrcpyExited(Process p)
        {
            bool known, byUser;
            lock (scrcpyRunning)
            {
                known = scrcpyRunning.Remove(p);
                byUser = scrcpyStopped.Remove(p);
            }
            if (!known) return;
            int code = -1;
            try { code = p.ExitCode; } catch { }
            if (byUser) Log("■ scrcpy gestoppt.");
            else Log("scrcpy beendet (Code " + code + ")." + (code != 0 ? " Mehr steht in den Zeilen darüber." : ""));
            UpdateStop();
        }

        /// <summary>The stop button is active while something from here transmits.</summary>
        void UpdateStop()
        {
            if (InvokeRequired) { try { BeginInvoke(new Action(UpdateStop)); } catch { } return; }
            if (IsDisposed) return;
            int n;
            lock (scrcpyRunning) n = scrcpyRunning.Count;
            stopAll.Enabled = n > 0 || viewers.Count > 0;
        }

        /// <summary>Installs the DroidLink app over ADB and grants what only ADB can grant.</summary>
        void SetupApp()
        {
            var d = Selected;
            if (d == null || d.Kind == DeviceKind.App || d.Kind == DeviceKind.AdbPaired) { Log("Erst ein per USB oder WLAN-ADB verbundenes Handy auswählen."); return; }
            RunBusy(() =>
            {
                EnsureTools();
                const string pkg = "com.bollshii.droidlink";
                string apk = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "DroidLink.apk");
                if (!File.Exists(apk))
                {
                    var a = Net.LatestOwn("droidlink", "DroidLink.apk", Program.Token);
                    apk = Path.Combine(Tools.DataDir, "DroidLink.apk");
                    Log("Lade DroidLink.apk 1.0." + a.Build + " von GitHub …");
                    Net.Download(a.ApiUrl, apk, Program.Token, "application/octet-stream", p => Log("  " + p + " %"));
                }
                string s = "-s \"" + d.Serial + "\" ";
                Log("Installiere DroidLink …");
                var r = tools.RunAdb(s + "install -r \"" + apk + "\"", 180000);
                Log(r.Output);
                if (!r.Output.Contains("Success")) return;
                // Switch wireless debugging on from the app, screen capture without asking, accessibility service on.
                tools.RunAdb(s + "shell pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS");
                tools.RunAdb(s + "shell pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
                tools.RunAdb(s + "shell appops set " + pkg + " PROJECT_MEDIA allow");
                string svc = pkg + "/" + pkg + ".ControlService";
                string current = tools.RunAdb(s + "shell settings get secure enabled_accessibility_services").Output.Trim();
                if (current == "null") current = "";
                if (!current.Contains(svc))
                {
                    string value = current.Length == 0 ? svc : current + ":" + svc;
                    tools.RunAdb(s + "shell settings put secure enabled_accessibility_services " + value);
                    tools.RunAdb(s + "shell settings put secure accessibility_enabled 1");
                }
                tools.RunAdb(s + "shell am start -n " + pkg + "/.MainActivity");
                Log("✓ DroidLink ist eingerichtet: Bedienungshilfe an, Bildschirmaufnahme ohne Nachfrage, Drahtloses Debugging schaltbar.");
            });
        }

        // ---------------------------------------------------------------- update

        void CheckSelfUpdate()
        {
            int current;
            int.TryParse(Program.Build, out current);
            if (current == 0) return;
            Net.Asset a;
            try { a = Net.LatestOwn("droidlink", "DroidLink.exe", Program.Token); }
            catch (Exception e) { Log("(Update-Prüfung übersprungen: " + e.Message + ")"); return; }
            if (a.Build <= current) { Log("DroidLink ist aktuell (1.0." + current + ")."); return; }
            bool yes = Ui(() => DarkMessage.Show(this, "DroidLink 1.0." + a.Build + " ist verfügbar (du hast 1.0." + current + ").\n\nJetzt aktualisieren? Das Programm startet danach neu.",
                "DroidLink-Update", MessageBoxButtons.YesNo, MessageBoxIcon.Information) == DialogResult.Yes);
            if (!yes) return;
            string exe = Application.ExecutablePath, fresh = exe + ".new", old = exe + ".old";
            Log("Lade DroidLink 1.0." + a.Build + " …");
            Net.Download(a.ApiUrl, fresh, Program.Token, "application/octet-stream", p => Log("  " + p + " %"));
            if (new FileInfo(fresh).Length < 10000) throw new Exception("Download unvollständig.");
            if (File.Exists(old)) File.Delete(old);
            File.Move(exe, old);
            File.Move(fresh, exe);
            Process.Start(exe);
            Ui(() => { Close(); return 0; });
        }
    }

    /// <summary>
    /// Checks without a phone (CI on Windows): handshake, frames and every input message against a fake phone,
    /// the controller and key mapping, and the parsing of discovery answers. Exit code 0 = all fine.
    /// </summary>
    static class SelfTest
    {
        public static int Run(string outFile, string apk)
        {
            var report = new StringBuilder();
            bool ok = true;
            Action<bool, string> check = (cond, what) => { report.AppendLine((cond ? "OK   " : "FAIL ") + what); if (!cond) ok = false; };
            Action<string> note = what => report.AppendLine("NOTE " + what);
            try
            {
                var listener = new TcpListener(IPAddress.Loopback, 0);
                listener.Start();
                int port = ((IPEndPoint)listener.LocalEndpoint).Port;
                byte[] received = null;
                string hello = null;
                var phone = new Thread(() =>
                {
                    using (var c = listener.AcceptTcpClient())
                    using (var s = c.GetStream())
                    {
                        var sb = new StringBuilder();
                        int b;
                        while ((b = s.ReadByte()) >= 0 && b != '\n') sb.Append((char)b);
                        hello = sb.ToString();
                        var ok2 = Encoding.ASCII.GetBytes("OK 640 360 Test_Phone\n");
                        s.Write(ok2, 0, ok2.Length);
                        for (int i = 0; i < 3; i++)
                        {
                            byte[] jpg;
                            using (var bmp = new Bitmap(640, 360))
                            using (var g = Graphics.FromImage(bmp))
                            using (var ms = new MemoryStream())
                            {
                                g.Clear(Color.FromArgb(40 * i, 120, 200));
                                bmp.Save(ms, ImageFormat.Jpeg);
                                jpg = ms.ToArray();
                            }
                            var head = new byte[] { 1, (byte)(jpg.Length >> 24), (byte)(jpg.Length >> 16), (byte)(jpg.Length >> 8), (byte)jpg.Length };
                            s.Write(head, 0, 5);
                            s.Write(jpg, 0, jpg.Length);
                        }
                        // Read what the PC sends back (fixed length of the test messages below).
                        var buf = new MemoryStream();
                        var tmp = new byte[256];
                        s.ReadTimeout = 5000;
                        try
                        {
                            while (buf.Length < Expected.Length)
                            {
                                int n = s.Read(tmp, 0, tmp.Length);
                                if (n <= 0) break;
                                buf.Write(tmp, 0, n);
                            }
                        }
                        catch { }
                        received = buf.ToArray();
                    }
                }) { IsBackground = true };
                phone.Start();

                int frames = 0;
                var got = new ManualResetEvent(false);
                var link = new LinkClient();
                link.Frame += bmp => { if (bmp.Width == 640 && bmp.Height == 360) frames++; bmp.Dispose(); if (frames == 3) got.Set(); };
                link.Connect("127.0.0.1", port, "1234");
                check(hello == "DROIDLINK 1 1234", "Handshake gesendet: " + hello);
                check(link.Width == 640 && link.Height == 360 && link.Name == "Test Phone", "Antwort gelesen: " + link.Width + "x" + link.Height + " " + link.Name);
                check(got.WaitOne(5000), "3 JPEG-Bilder empfangen und dekodiert (" + frames + ")");
                link.Touch(0, 0.5, 0.25);
                link.Touch(1, 1.0, 0.0);
                link.Key(0, 66, 0);
                link.Text("Hä");
                link.Scroll(0.5, 0.5, 0, -1);
                link.Gamepad(Proto.BtnA | Proto.BtnStart, 65535, 0, 32768, 32767, 32767, 0, 3);
                link.Action(Proto.ActHome);
                link.Config(1280, 70, 30);
                // Stop: the fake phone hangs up as soon as it has every byte up to the stop message (well before its
                // 5 s read timeout), so the PC sees the end of the connection within 3 s.
                bool hungUp = link.StopTransmission(3000);
                phone.Join(6000);
                link.Dispose();
                listener.Stop();
                check(received != null && received.SequenceEqual(Expected), "Steuer-Nachrichten Byte für Byte richtig (" + (received == null ? 0 : received.Length) + "/" + Expected.Length + ")");
                check(hungUp, "Übertragung stoppen: Stopp gesendet und das Handy hat aufgelegt");

                // Controller: A + right on the D-pad, left stick full right/up, triggers.
                var pad = new XInput.Gamepad { Buttons = 0x1000 | 0x0008, LeftTrigger = 255, RightTrigger = 0, ThumbLX = 32767, ThumbLY = 32767, ThumbRX = 0, ThumbRY = -32768 };
                int bt, lx, ly, rx, ry, lt, rt, hat;
                XInput.Convert(pad, out bt, out lx, out ly, out rx, out ry, out lt, out rt, out hat);
                check(bt == (Proto.BtnA | Proto.BtnL2) && hat == 3 && lx == 65535 && ly == 0 && rx == 32768 && ry == 65535 && lt == 32767 && rt == 0,
                    "Controller umgerechnet: buttons=" + bt + " hat=" + hat + " lx=" + lx + " ly=" + ly + " rx=" + rx + " ry=" + ry + " lt=" + lt);
                check(Keymap.Android(Keys.Enter) == 66 && Keymap.Android(Keys.F1) == 131 && Keymap.Android(Keys.Escape) == 4 && Keymap.Android(Keys.A) == 29,
                    "Tasten umgerechnet");
                var dev = Discovery.Parse("DROIDLINK|Galaxy Z Fold|50505|1", "192.168.1.20");
                check(dev != null && dev.Name == "Galaxy Z Fold" && dev.Port == 50505 && dev.Host == "192.168.1.20", "Antwort der Suche gelesen");
                check(Discovery.Parse("HELLO", "1.2.3.4") == null, "Fremde Antworten ignoriert");

                // QR code: the same modules as the reference library (python-qrcode 8.2, level M, byte mode) for all masks.
                string[] qrRef =
                {
                    "c0dfffab52fdc57eb591c67fb456aaea799d9435", "f4e41df9472c0f6be23d45df92e7ac80888122a0",
                    "97a22fdad2a2ed802660db205085737da8602e49", "d704e881e9189e43708a362b9e1aae190be2c0bf",
                    "e9652fa183074557e89e628f02e13370fbbf9075", "223162e814f530e6ee7d0158a1a62dccaa92df71",
                    "378976c4e26af7f0fc801cb1a9ffe08a2be2fec8", "9da279666c40b40b43e88d52ea62a6d820fe5b83",
                };
                string qrText = Mdns.QrText("droidlink-TEST01", "Pass123456");
                int qrSame = 0;
                using (var sha = SHA1.Create())
                    for (int m = 0; m < 8; m++)
                    {
                        string hex = BitConverter.ToString(sha.ComputeHash(Encoding.ASCII.GetBytes(QrCode.Text(QrCode.Encode(qrText, m))))).Replace("-", "").ToLowerInvariant();
                        if (hex == qrRef[m]) qrSame++;
                    }
                check(qrSame == 8, "QR-Code wie die Referenz (" + qrSame + "/8 Masken)");
                var auto = QrCode.Encode(qrText);
                check(auto.GetLength(0) == 33, "QR-Code für die Kopplung: Version 4 (" + auto.GetLength(0) + " Module)");
                var svc = Mdns.Parse("List of discovered mdns services\ndroidlink-TEST01\t_adb-tls-pairing._tcp\t192.168.1.20:37099\n" +
                                     "adb-R5CX123-Ab12Cd\t_adb-tls-connect._tcp\t192.168.1.20:41235\n");
                check(svc.Count == 2 && svc[0].Name == "droidlink-TEST01" && svc[0].Type.StartsWith("_adb-tls-pairing") && svc[0].Addr == "192.168.1.20:37099" &&
                      svc[1].Type.StartsWith("_adb-tls-connect"), "mDNS-Liste von adb gelesen");
                string rnd = Mdns.RandomText(10);
                check(rnd.Length == 10 && rnd.All(char.IsLetterOrDigit), "Zufallstext für den QR-Code: " + rnd.Length + " Zeichen");

                RemoteSelfTest.Run(check, apk);
                DeskSelfTest.Run(check, note);
            }
            catch (Exception e)
            {
                check(false, "Ausnahme: " + e);
            }
            report.AppendLine(ok ? "ALLES OK" : "FEHLER");
            File.WriteAllText(outFile, report.ToString(), Encoding.UTF8);
            return ok ? 0 : 1;
        }

        static byte[] Expected
        {
            get
            {
                var all = new List<byte>();
                all.AddRange(LinkClient.TouchMsg(0, 0.5, 0.25));
                all.AddRange(LinkClient.TouchMsg(1, 1.0, 0.0));
                all.AddRange(LinkClient.KeyMsg(0, 66, 0));
                all.AddRange(LinkClient.TextMsg("Hä"));
                all.AddRange(LinkClient.ScrollMsg(0.5, 0.5, 0, -1));
                all.AddRange(LinkClient.GamepadMsg(Proto.BtnA | Proto.BtnStart, 65535, 0, 32768, 32767, 32767, 0, 3));
                all.AddRange(new[] { Proto.Action, Proto.ActHome });
                all.AddRange(LinkClient.ConfigMsg(1280, 70, 30));
                all.Add(Proto.Stop);
                // Fixed values, independent of the encoder: the touch message must be exactly this.
                var touch = new byte[] { 1, 0, 0x80, 0x00, 0x40, 0x00 };
                if (!all.Take(6).SequenceEqual(touch)) throw new Exception("TouchMsg kodiert falsch: " + BitConverter.ToString(all.Take(6).ToArray()));
                return all.ToArray();
            }
        }
    }
}
