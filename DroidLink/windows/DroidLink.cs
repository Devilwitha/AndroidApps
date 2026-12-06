// DroidLink – Windows part: shows the phone's screen on the PC and controls it with mouse, keyboard and controller.
// Two ways:
//  1. scrcpy (USB or Wi-Fi ADB): downloads scrcpy (with adb) from GitHub and starts it with the chosen options.
//  2. DroidLink's own transmission (Wi-Fi, or USB through adb forward): connects to the DroidLink app on the phone,
//     shows its JPEG frames and sends touch, keys, text and the Xbox controller (XInput) back.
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
                return SelfTest.Run(args.Length > 1 ? args[1] : "selftest.txt");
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
        public const byte Touch = 1, Key = 2, Text = 3, Scroll = 4, Gamepad = 5, Action = 6, Config = 7, Ping = 8;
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

    enum DeviceKind { Usb, AdbWifi, AdbPaired, App }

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
                TextRenderer.DrawText(e.Graphics, "Warte auf das erste Bild …", Font, ClientRectangle, Color.Gray,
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
        readonly ToolStripLabel info = new ToolStripLabel();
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
            Text = "DroidLink – " + title;
            Icon = MainForm.AppIcon;
            BackColor = Color.Black;
            KeyPreview = true;
            double ratio = link.Height > 0 ? (double)link.Width / link.Height : 9.0 / 19.5;
            int h = Math.Min(Screen.PrimaryScreen.WorkingArea.Height - 120, 900);
            ClientSize = new Size(Math.Max(320, (int)(h * ratio)), h + 30);
            StartPosition = FormStartPosition.CenterScreen;

            var bar = new ToolStrip { GripStyle = ToolStripGripStyle.Hidden, RenderMode = ToolStripRenderMode.System };
            bar.Items.Add(Button("Zurück", () => link.Action(Proto.ActBack)));
            bar.Items.Add(Button("Home", () => link.Action(Proto.ActHome)));
            bar.Items.Add(Button("Übersicht", () => link.Action(Proto.ActRecents)));
            bar.Items.Add(Button("Benachrichtigungen", () => link.Action(Proto.ActNotifications)));
            var quality = new ToolStripDropDownButton("Qualität");
            foreach (var q in new[] { new[] { "720p, 30 fps", "1280", "65", "30" }, new[] { "1080p, 30 fps", "1920", "70", "30" }, new[] { "1080p, 60 fps", "1920", "65", "60" }, new[] { "Spar-Modus (540p)", "960", "50", "24" }, new[] { "Volle Auflösung", "0", "80", "30" } })
            {
                var item = q;
                quality.DropDownItems.Add(item[0], null, (s, e) => link.Config(int.Parse(item[1]), int.Parse(item[2]), int.Parse(item[3])));
            }
            bar.Items.Add(quality);
            bar.Items.Add(Button("Vollbild (F11)", ToggleFullscreen));
            bar.Items.Add(new ToolStripSeparator());
            bar.Items.Add(info);
            Controls.Add(panel);
            Controls.Add(bar);

            link.Frame += OnFrame;
            link.Closed += reason => BeginInvokeSafe(() => { info.Text = reason; MessageBox.Show(this, reason, "DroidLink", MessageBoxButtons.OK, MessageBoxIcon.Information); Close(); });
            panel.MouseDown += OnMouseDown;
            panel.MouseMove += OnMouseMove;
            panel.MouseUp += OnMouseUp;
            panel.MouseWheel += (s, e) => { var p = Norm(e.Location); if (p != null) link.Scroll(p.Value.X, p.Value.Y, 0, e.Delta / 120.0); };
            padTimer.Tick += PollPad;
            padTimer.Start();
            Shown += (s, e) => panel.Focus();
            FormClosed += (s, e) => { padTimer.Stop(); link.Dispose(); };
        }

        static ToolStripButton Button(string text, Action a)
        {
            var b = new ToolStripButton(text);
            b.Click += (s, e) => a();
            return b;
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
                    info.Text = bmp.Width + "×" + bmp.Height + " · " + fps + " fps" + (padSeen ? " · Controller aktiv" : "");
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
    static class Ask
    {
        public static string Text(IWin32Window owner, string title, string label, string value)
        {
            using (var f = new Form { Text = title, FormBorderStyle = FormBorderStyle.FixedDialog, MinimizeBox = false, MaximizeBox = false, StartPosition = FormStartPosition.CenterParent, ClientSize = new Size(360, 120), Font = SystemFonts.MessageBoxFont })
            {
                var l = new Label { Text = label, Left = 12, Top = 12, Width = 336, Height = 34 };
                var t = new TextBox { Text = value ?? "", Left = 12, Top = 48, Width = 336 };
                var ok = new Button { Text = "OK", DialogResult = DialogResult.OK, Left = 192, Top = 82, Width = 75 };
                var cancel = new Button { Text = "Abbrechen", DialogResult = DialogResult.Cancel, Left = 273, Top = 82, Width = 75 };
                f.Controls.AddRange(new Control[] { l, t, ok, cancel });
                f.AcceptButton = ok;
                f.CancelButton = cancel;
                return f.ShowDialog(owner) == DialogResult.OK ? t.Text.Trim() : null;
            }
        }
    }

    class MainForm : Form
    {
        public static readonly Icon AppIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);

        readonly Tools tools;
        readonly ListBox devices = new ListBox { IntegralHeight = false, Font = new Font("Segoe UI", 10f) };
        readonly TextBox log = new TextBox { Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, Font = new Font("Consolas", 9f), BackColor = Color.White };
        readonly ComboBox size = Combo("1280", "1024", "1600", "1920", "Original");
        readonly ComboBox bitrate = Combo("8 Mbit/s", "4 Mbit/s", "16 Mbit/s", "24 Mbit/s");
        readonly ComboBox fps = Combo("60", "30", "90", "120");
        readonly CheckBox audio = new CheckBox { Text = "Ton übertragen (Android 11+)", AutoSize = true };
        readonly CheckBox controller = new CheckBox { Text = "Controller (als echtes Gamepad am Handy)", AutoSize = true };
        readonly CheckBox uhidKeyboard = new CheckBox { Text = "Tastatur als Hardware-Tastatur (für Spiele)", AutoSize = true };
        readonly CheckBox screenOff = new CheckBox { Text = "Handy-Display ausschalten", AutoSize = true };
        readonly CheckBox stayAwake = new CheckBox { Text = "Handy wach halten", AutoSize = true };
        readonly TextBox pairAddr = new TextBox { Width = 150 };
        readonly TextBox pairCode = new TextBox { Width = 80 };
        readonly TextBox connectAddr = new TextBox { Width = 150 };
        readonly List<Control> busyControls = new List<Control>();
        bool busy;

        static ComboBox Combo(params string[] items)
        {
            var c = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 110 };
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
            ClientSize = new Size(980, 680);
            MinimumSize = new Size(900, 600);
            StartPosition = FormStartPosition.CenterScreen;

            var root = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 2, Padding = new Padding(10) };
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 55));
            root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 45));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 62));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 38));
            Controls.Add(root);

            // ---- left: devices
            var left = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 3, ColumnCount = 1 };
            left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            left.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            left.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            left.Controls.Add(new Label { Text = "Handys (USB, WLAN-ADB und DroidLink-App im WLAN)", AutoSize = true, Font = new Font(Font, FontStyle.Bold), Margin = new Padding(0, 0, 0, 6) });
            devices.Dock = DockStyle.Fill;
            devices.DoubleClick += (s, e) => ConnectScrcpyOrApp();
            left.Controls.Add(devices);
            var buttons = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill, WrapContents = true };
            buttons.Controls.Add(Btn("Suchen", Refresh_));
            buttons.Controls.Add(Btn("Mit scrcpy verbinden", ConnectScrcpy));
            buttons.Controls.Add(Btn("Mit DroidLink verbinden", ConnectApp));
            buttons.Controls.Add(Btn("App aufs Handy + einrichten", SetupApp));
            left.Controls.Add(buttons);
            root.Controls.Add(left, 0, 0);

            // ---- right: Wi-Fi ADB and options
            var right = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, AutoScroll = true };
            right.Controls.Add(Heading("WLAN-ADB (für scrcpy)"));
            right.Controls.Add(Hint("Am Handy: Entwickleroptionen → Drahtloses Debugging → „Gerät mit Kopplungscode koppeln“. Adresse (IP:Port) und Code hier eintragen."));
            right.Controls.Add(Row(new Label { Text = "Kopplung", Width = 70, TextAlign = ContentAlignment.MiddleLeft }, pairAddr, pairCode, Btn("Koppeln", Pair)));
            right.Controls.Add(Hint("Danach verbinden mit der Adresse oben auf der Seite „Drahtloses Debugging“ (andere Port-Nummer als beim Koppeln):"));
            right.Controls.Add(Row(new Label { Text = "Adresse", Width = 70, TextAlign = ContentAlignment.MiddleLeft }, connectAddr, Btn("Verbinden", ConnectAdbWifi)));
            right.Controls.Add(Heading("Optionen"));
            right.Controls.Add(Row(new Label { Text = "Größe", Width = 70, TextAlign = ContentAlignment.MiddleLeft }, size, new Label { Text = "Bitrate", AutoSize = true, Margin = new Padding(10, 6, 0, 0) }, bitrate));
            right.Controls.Add(Row(new Label { Text = "Bilder/s", Width = 70, TextAlign = ContentAlignment.MiddleLeft }, fps));
            foreach (var c in new Control[] { audio, controller, uhidKeyboard, screenOff, stayAwake }) right.Controls.Add(c);
            right.Controls.Add(Hint("Größe, Bitrate, Ton und Hardware-Tastatur gelten für scrcpy. In der DroidLink-Übertragung stellst du die Qualität im Fenster ein; " +
                "Controller und Tastatur-Kürzel brauchen dort Shizuku am Handy."));
            root.Controls.Add(right, 1, 0);

            log.Dock = DockStyle.Fill;
            root.Controls.Add(log, 0, 1);
            root.SetColumnSpan(log, 2);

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
        }

        // ---------------------------------------------------------------- small UI helpers

        Button Btn(string text, Action a)
        {
            var b = new Button { Text = text, AutoSize = true, Padding = new Padding(6, 2, 6, 2), Margin = new Padding(0, 4, 8, 4) };
            b.Click += (s, e) => a();
            busyControls.Add(b);
            return b;
        }

        static Label Heading(string t) { return new Label { Text = t, AutoSize = true, Font = new Font("Segoe UI", 10f, FontStyle.Bold), Margin = new Padding(0, 8, 0, 4) }; }

        static Label Hint(string t) { return new Label { Text = t, MaximumSize = new Size(400, 0), AutoSize = true, ForeColor = Color.DimGray, Margin = new Padding(0, 2, 0, 4) }; }

        static FlowLayoutPanel Row(params Control[] cs)
        {
            var p = new FlowLayoutPanel { AutoSize = true, WrapContents = false, Margin = new Padding(0) };
            p.Controls.AddRange(cs);
            return p;
        }

        void Log(string text)
        {
            if (InvokeRequired) { try { BeginInvoke(new Action<string>(Log), text); } catch { } return; }
            log.AppendText(DateTime.Now.ToString("HH:mm:ss") + "  " + text + Environment.NewLine);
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
                    list.Add(new Device { Kind = wifi ? DeviceKind.AdbWifi : DeviceKind.Usb, Serial = serial, Name = model });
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
            a.Add("--video-bit-rate=" + ((string)Ui(() => bitrate.SelectedItem)).Split(' ')[0] + "M");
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
                p.Exited += (s, e) => Log("scrcpy beendet (Code " + p.ExitCode + ")." + (p.ExitCode != 0 ? " Mehr steht in den Zeilen darüber." : ""));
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
                Ui(() => { new ViewerForm(link, title).Show(this); return 0; });
            });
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
            bool yes = Ui(() => MessageBox.Show(this, "DroidLink 1.0." + a.Build + " ist verfügbar (du hast 1.0." + current + ").\n\nJetzt aktualisieren? Das Programm startet danach neu.",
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
        public static int Run(string outFile)
        {
            var report = new StringBuilder();
            bool ok = true;
            Action<bool, string> check = (cond, what) => { report.AppendLine((cond ? "OK   " : "FAIL ") + what); if (!cond) ok = false; };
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
                phone.Join(6000);
                link.Dispose();
                listener.Stop();
                check(received != null && received.SequenceEqual(Expected), "Steuer-Nachrichten Byte für Byte richtig (" + (received == null ? 0 : received.Length) + "/" + Expected.Length + ")");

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
                // Fixed values, independent of the encoder: the touch message must be exactly this.
                var touch = new byte[] { 1, 0, 0x80, 0x00, 0x40, 0x00 };
                if (!all.Take(6).SequenceEqual(touch)) throw new Exception("TouchMsg kodiert falsch: " + BitConverter.ToString(all.Take(6).ToArray()));
                return all.ToArray();
            }
        }
    }
}
