// DroidSetup – Windows tool for the apps in this repository.
// Gets ADB, connects the phone (USB or Wi-Fi), installs DroidAgent, DroidIsland, DroidLink, DroidPlay, Termux, GameNative, Dolphin,
// grants the rights that only ADB can give, sets up Termux + local ADB for DroidAgent, Duo Fold Live with its
// guard in Termux, fetches DroidLink.exe for the PC and offers a small ADB terminal.
//
// Written for the C# 5 compiler of the .NET Framework (csc.exe, part of every Windows 10/11), so it runs
// without installing anything. Build: build.cmd (locally) or the GitHub workflow build-droidsetup.yml.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Bollshii.Ui;

[assembly: AssemblyTitle("DroidSetup")]
[assembly: AssemblyDescription("Installiert und richtet DroidAgent, DroidIsland, DroidLink, DroidPlay, Termux, GameNative und Duo Fold Live per ADB ein")]
[assembly: AssemblyCompany("Bollshii")]
[assembly: AssemblyProduct("DroidSetup")]
[assembly: AssemblyCopyright("Bollshii 2026")]
[assembly: AssemblyVersion("1.0.0.0")]
[assembly: AssemblyFileVersion("1.0.0.0")]
[assembly: AssemblyInformationalVersion("1.0.0")]

namespace DroidSetup
{
    static class Program
    {
        // Replaced by the GitHub workflow with the run number.
        public const string Build = "0";

        // Read-only GitHub token (GitHub secret UPDATE_TOKEN), reversed + Base64, filled in by the workflow only.
        const string EmbeddedTokenEnc = "";

        public static string EmbeddedToken
        {
            get
            {
                if (EmbeddedTokenEnc.Length == 0) return "";
                try
                {
                    var chars = Encoding.UTF8.GetString(Convert.FromBase64String(EmbeddedTokenEnc)).ToCharArray();
                    Array.Reverse(chars);
                    return new string(chars).Trim();
                }
                catch { return ""; }
            }
        }

        [STAThread]
        static void Main()
        {
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072; // TLS 1.2
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new MainForm());
        }
    }

    /// <summary>Result of one adb call.</summary>
    class AdbResult
    {
        public int ExitCode;
        public string Output;
        public bool Ok { get { return ExitCode == 0; } }
    }

    /// <summary>Finds or downloads adb.exe and runs it.</summary>
    class Adb
    {
        public string Exe;
        readonly Action<string> log;

        public Adb(Action<string> log) { this.log = log; }

        static string DataDir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "DroidSetup"); }
        }

        public bool Find()
        {
            var candidates = new List<string>();
            string exeDir = AppDomain.CurrentDomain.BaseDirectory;
            candidates.Add(Path.Combine(exeDir, "platform-tools", "adb.exe"));
            candidates.Add(Path.Combine(DataDir, "platform-tools", "adb.exe"));
            string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            candidates.Add(Path.Combine(local, "Android", "Sdk", "platform-tools", "adb.exe"));
            foreach (var env in new[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" })
            {
                string v = Environment.GetEnvironmentVariable(env);
                if (!string.IsNullOrEmpty(v)) candidates.Add(Path.Combine(v, "platform-tools", "adb.exe"));
            }
            string path = Environment.GetEnvironmentVariable("PATH") ?? "";
            foreach (var dir in path.Split(';'))
            {
                if (dir.Trim().Length == 0) continue;
                try { candidates.Add(Path.Combine(dir.Trim(), "adb.exe")); } catch { }
            }
            foreach (var c in candidates)
            {
                if (File.Exists(c)) { Exe = c; return true; }
            }
            return false;
        }

        /// <summary>Downloads Google's platform-tools (adb) into %LOCALAPPDATA%\DroidSetup.</summary>
        public void Download()
        {
            Directory.CreateDirectory(DataDir);
            string zip = Path.Combine(DataDir, "platform-tools.zip");
            log("Lade ADB (Android platform-tools) von Google herunter …");
            Net.Download("https://dl.google.com/android/repository/platform-tools-latest-windows.zip", zip, null, null, null);
            string target = Path.Combine(DataDir, "platform-tools");
            if (Directory.Exists(target)) Directory.Delete(target, true);
            ZipFile.ExtractToDirectory(zip, DataDir);
            File.Delete(zip);
            Exe = Path.Combine(target, "adb.exe");
            log("ADB bereit: " + Exe);
        }

        public AdbResult Run(string args, int timeoutMs = 120000)
        {
            var psi = new ProcessStartInfo(Exe, args)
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
                bool done = p.WaitForExit(timeoutMs);
                if (!done)
                {
                    try { p.Kill(); } catch { }
                    lock (sb) sb.AppendLine("(Abbruch nach " + timeoutMs / 1000 + " s)");
                    return new AdbResult { ExitCode = -1, Output = sb.ToString().TrimEnd() };
                }
                p.WaitForExit();
                lock (sb) return new AdbResult { ExitCode = p.ExitCode, Output = sb.ToString().TrimEnd() };
            }
        }

        /// <summary>Runs adb and writes its raw stdout into a file (screenshots).</summary>
        public bool RunToFile(string args, string file)
        {
            var psi = new ProcessStartInfo(Exe, args)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
            };
            using (var p = Process.Start(psi))
            using (var fs = File.Create(file))
            {
                p.ErrorDataReceived += (s, e) => { };
                p.BeginErrorReadLine();
                p.StandardOutput.BaseStream.CopyTo(fs);
                p.WaitForExit(60000);
                return p.ExitCode == 0;
            }
        }
    }

    /// <summary>HTTP downloads and GitHub release lookups.</summary>
    static class Net
    {
        public const string Repo = "Devilwitha/AndroidApps";

        static HttpWebRequest Request(string url, string token, string accept)
        {
            var r = (HttpWebRequest)WebRequest.Create(url);
            r.UserAgent = "DroidSetup";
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
                        throw new Exception("GitHub: Repository nicht gefunden (404). Das Repo ist privat – im Feld „Token“ einen GitHub-Token mit Leserecht (Contents: Read-only) eintragen.");
                    if (code == 401) throw new Exception("GitHub: Token ungültig oder abgelaufen (401).");
                    if (code == 403) throw new Exception("GitHub: Zugriff verweigert oder Limit erreicht (403). Token prüfen oder später erneut versuchen.");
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
                        if (pct / 10 != last / 10) { last = pct; progress(pct); }
                    }
                }
            }
            if (File.Exists(file)) File.Delete(file);
            File.Move(tmp, file);
        }

        static object Json(string s) { return new JavaScriptSerializer { MaxJsonLength = int.MaxValue }.DeserializeObject(s); }

        /// <summary>A downloadable asset of a GitHub release.</summary>
        public class Asset
        {
            public string Release;
            public string Name;
            public string ApiUrl;
            public string BrowserUrl;
            public long Size;
            /// <summary>Build number from the tag (droidagent-v1.0.17 -> 17).</summary>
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
                    Release = Convert.ToString(release["name"]),
                    Build = BuildOf(Convert.ToString(release["tag_name"])),
                    Name = Convert.ToString(a["name"]),
                    ApiUrl = Convert.ToString(a["url"]),
                    BrowserUrl = Convert.ToString(a["browser_download_url"]),
                    Size = a.ContainsKey("size") ? Convert.ToInt64(a["size"]) : 0,
                };
            }
        }

        /// <summary>Newest release of this repo whose tag starts with prefix and that has the file.</summary>
        public static Asset LatestOwn(string tagPrefix, string fileName, string token)
        {
            // GitHub's release list can lag behind by hours; the tags are always current. So: newest tags
            // first, then fetch exactly that release.
            var refs = Json(GetString("https://api.github.com/repos/" + Repo + "/git/matching-refs/tags/" + tagPrefix + "-v", token)) as object[];
            var tags = new List<KeyValuePair<int, string>>();
            if (refs != null)
            {
                foreach (Dictionary<string, object> r in refs)
                {
                    string tag = Convert.ToString(r["ref"]).Replace("refs/tags/", "");
                    if (!tag.StartsWith(tagPrefix + "-v")) continue;
                    int b = BuildOf(tag);
                    if (b > 0) tags.Add(new KeyValuePair<int, string>(b, tag));
                }
            }
            Exception last = null;
            foreach (var t in tags.OrderByDescending(x => x.Key).Take(8))
            {
                Dictionary<string, object> rel;
                try { rel = Json(GetString("https://api.github.com/repos/" + Repo + "/releases/tags/" + t.Value, token)) as Dictionary<string, object>; }
                catch (Exception e) { last = e; continue; } // tag without release (build still running or failed)
                if (rel == null || (rel.ContainsKey("draft") && true.Equals(rel["draft"]))) continue;
                var a = Assets(rel).FirstOrDefault(x => x.Name == fileName);
                if (a != null) return a;
            }
            if (tags.Count == 0) throw new Exception("Keine Version von " + fileName + " auf GitHub gefunden.");
            if (last != null && last.Message.Contains("Token")) throw last;
            throw new Exception("Kein fertiges Release von " + fileName + " auf GitHub gefunden.");
        }

        /// <summary>
        /// Newest Dolphin release (GameCube/Wii emulator) from Dolphin's own update service: one download per platform,
        /// the Android APK among them.
        /// </summary>
        public static Asset Dolphin()
        {
            var r = Json(GetString("https://dolphin-emu.org/update/latest/beta", null)) as Dictionary<string, object>;
            var list = r == null ? null : r["artifacts"] as object[];
            if (list != null)
                foreach (Dictionary<string, object> a in list)
                {
                    string url = Convert.ToString(a["url"]);
                    if (url.EndsWith(".apk"))
                        return new Asset { Release = Convert.ToString(r["shortrev"]), Name = url.Substring(url.LastIndexOf('/') + 1), BrowserUrl = url, ApiUrl = url };
                }
            throw new Exception("Keine Android-APK von Dolphin gefunden (dolphin-emu.org).");
        }

        /// <summary>Latest release asset of a public repository (Termux) that matches.</summary>
        public static Asset LatestPublic(string repo, Func<string, bool> match)
        {
            var r = Json(GetString("https://api.github.com/repos/" + repo + "/releases/latest", null)) as Dictionary<string, object>;
            var a = r == null ? null : Assets(r).FirstOrDefault(x => match(x.Name));
            if (a == null) throw new Exception("Keine passende Datei in den Releases von " + repo + " gefunden.");
            return a;
        }
    }

    /// <summary>Settings of the tool (token encrypted for the current Windows user).</summary>
    static class Store
    {
        static string Dir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DroidSetup"); }
        }

        public static string Token
        {
            get
            {
                try
                {
                    string f = Path.Combine(Dir, "token.bin");
                    if (!File.Exists(f)) return "";
                    return Encoding.UTF8.GetString(ProtectedData.Unprotect(File.ReadAllBytes(f), null, DataProtectionScope.CurrentUser));
                }
                catch { return ""; }
            }
            set
            {
                try
                {
                    Directory.CreateDirectory(Dir);
                    string f = Path.Combine(Dir, "token.bin");
                    if (string.IsNullOrEmpty(value)) { if (File.Exists(f)) File.Delete(f); return; }
                    File.WriteAllBytes(f, ProtectedData.Protect(Encoding.UTF8.GetBytes(value), null, DataProtectionScope.CurrentUser));
                }
                catch { }
            }
        }
    }

    class MainForm : Form
    {
        const string AgentPkg = "com.bollshii.droidagent";
        const string IslandPkg = "com.bollshii.droidisland";
        const string TermuxPkg = "com.termux";
        const string IslandA11y = IslandPkg + "/" + IslandPkg + ".IslandAccessibilityService";
        const string IslandListener = IslandPkg + "/" + IslandPkg + ".IslandNotificationListener";
        const string HingeMain = "com.bollshii.droidisland.hinge.HingeHelper";
        const int HingeMinBuild = 20; // first DroidIsland build with the live hinge
        const string DuoPkg = "org.duofold.live";
        const string DuoA11y = DuoPkg + "/" + DuoPkg + ".StandaloneService";
        const string ShizukuPkg = "moe.shizuku.privileged.api";
        const string LinkPkg = "com.bollshii.droidlink";
        const string LinkA11y = LinkPkg + "/" + LinkPkg + ".ControlService";
        const string PlayPkg = "com.bollshii.droidplay";
        const string BootPkg = "com.termux.boot";
        const string GameNativePkg = "app.gamenative";
        const string DolphinPkg = "org.dolphinemu.dolphinemu";

        readonly Adb adb;
        readonly RichTextBox log = Theme.LogBox();
        readonly ComboBox devices = new DarkCombo();
        readonly Label status = new Label();
        readonly TextBox pairAddr = new TextBox(), pairCode = new TextBox(), connectAddr = new TextBox();
        readonly CheckBox chkAgent = new DarkCheck(), chkIsland = new DarkCheck(), chkLink = new DarkCheck(), chkPlay = new DarkCheck(),
            chkTermux = new DarkCheck(), chkTermuxApi = new DarkCheck(), chkGameNative = new DarkCheck(), chkDolphin = new DarkCheck();
        readonly RadioButton srcFolder = new DarkRadio(), srcGithub = new DarkRadio();
        readonly TextBox folder = new TextBox(), token = new TextBox(), command = new TextBox();
        readonly List<Control> actions = new List<Control>();
        readonly List<string> history = new List<string>();
        int historyPos;
        string serial;
        bool busy;
        string apkFolder;

        public MainForm()
        {
            adb = new Adb(Log);
            Text = "DroidSetup – ADB & App-Installation" + (Program.Build != "0" ? " (1.0." + Program.Build + ")" : "");
            Font = new Font("Segoe UI", 9.5f);
            AutoScaleMode = AutoScaleMode.Dpi;
            ClientSize = new Size(Theme.Px(1000), Theme.Px(840));
            MinimumSize = new Size(Theme.Px(800), Theme.Px(620));
            StartPosition = FormStartPosition.CenterScreen;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            BuildUi();
            EnableApkDrop(this);
            Shown += (s, e) => Busy("Start", Startup);
            Theme.Apply(this);
        }

        // ---------------------------------------------------------------- UI

        DarkButton Btn(string text, Action onClick, bool isAction = true, ButtonKind kind = ButtonKind.Normal)
        {
            var b = new DarkButton(text, kind) { Margin = new Padding(Theme.Px(3), Theme.Px(4), Theme.Px(5), Theme.Px(4)) };
            b.Click += (s, e) => onClick();
            if (isAction) actions.Add(b);
            return b;
        }

        static Label Lbl(string text)
        {
            return new Label { Text = text, AutoSize = true, Margin = new Padding(Theme.Px(3), Theme.Px(12), Theme.Px(3), Theme.Px(3)) };
        }

        /// <summary>Section title on a page.</summary>
        static Label Section(string text)
        {
            return new Label { Text = text, AutoSize = true, Font = Theme.Semibold(11.5f), ForeColor = Theme.Text, Margin = new Padding(Theme.Px(3), Theme.Px(14), Theme.Px(3), Theme.Px(2)) };
        }

        static FlowLayoutPanel Row()
        {
            return new FlowLayoutPanel { AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink, WrapContents = true, Dock = DockStyle.Top, Margin = new Padding(0) };
        }

        static Label Hint(string text)
        {
            return new Label { Text = text, AutoSize = true, MaximumSize = new Size(Theme.Px(900), 0), ForeColor = Theme.Dim, Margin = new Padding(Theme.Px(3), Theme.Px(4), Theme.Px(3), Theme.Px(8)) };
        }

        void BuildUi()
        {
            // --- device bar (on the card colour, right under the header)
            var top = new TableLayoutPanel { Dock = DockStyle.Top, AutoSize = true, ColumnCount = 1, BackColor = Theme.Card, Padding = new Padding(Theme.Px(14), Theme.Px(6), Theme.Px(14), Theme.Px(6)) };
            var r1 = Row();
            devices.DropDownStyle = ComboBoxStyle.DropDownList;
            devices.Width = Theme.Px(380);
            devices.Margin = new Padding(Theme.Px(3), Theme.Px(5), Theme.Px(3), Theme.Px(3));
            devices.SelectedIndexChanged += (s, e) =>
            {
                var item = devices.SelectedItem as string;
                serial = item == null ? null : item.Split(' ')[0];
            };
            r1.Controls.Add(Lbl("Gerät"));
            r1.Controls.Add(devices);
            r1.Controls.Add(Btn("Aktualisieren", () => Busy("Geräte", RefreshDevices)));
            status.AutoSize = true;
            status.Font = Theme.Semibold(9.5f);
            status.Margin = new Padding(Theme.Px(8), Theme.Px(12), Theme.Px(3), Theme.Px(3));
            r1.Controls.Add(status);
            top.Controls.Add(r1);

            var r2 = Row();
            pairAddr.Width = Theme.Px(150); pairCode.Width = Theme.Px(80); connectAddr.Width = Theme.Px(150);
            foreach (var t in new[] { pairAddr, pairCode, connectAddr }) t.Margin = new Padding(Theme.Px(3), Theme.Px(9), Theme.Px(3), Theme.Px(3));
            SetCue(pairAddr, "IP:Port");
            SetCue(pairCode, "Code");
            SetCue(connectAddr, "IP:Port");
            r2.Controls.Add(Lbl("WLAN koppeln"));
            r2.Controls.Add(pairAddr);
            r2.Controls.Add(pairCode);
            r2.Controls.Add(Btn("Koppeln", () => Busy("Koppeln", Pair)));
            r2.Controls.Add(Lbl("   Verbinden"));
            r2.Controls.Add(connectAddr);
            r2.Controls.Add(Btn("Verbinden", () => Busy("Verbinden", Connect)));
            top.Controls.Add(r2);
            top.Controls.Add(Hint("USB: Am Handy Entwickleroptionen → USB-Debugging an, Kabel anschließen, Abfrage am Handy erlauben. " +
                "Samsung braucht unter Windows evtl. den Samsung-USB-Treiber. WLAN: Entwickleroptionen → Drahtloses Debugging → " +
                "„Gerät mit Kopplungscode koppeln“, dann IP:Port und Code oben eintragen."));

            // --- tabs
            var tabs = new DarkTabs { Dock = DockStyle.Fill };
            tabs.AddPage("Apps & Einrichtung", SetupTab());
            tabs.AddPage("ADB-Terminal", TerminalTab());

            // --- log
            log.Dock = DockStyle.Fill;
            log.BackColor = Theme.Card;
            log.Margin = new Padding(0);
            var logPanel = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 2, ColumnCount = 1 };
            logPanel.RowStyles.Add(new RowStyle(SizeType.AutoSize));
            logPanel.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            logPanel.Controls.Add(new Label { Text = "PROTOKOLL", AutoSize = true, ForeColor = Theme.Dim, Font = Theme.Semibold(8.5f), Margin = new Padding(0, 0, 0, Theme.Px(6)) });
            logPanel.Controls.Add(log);
            var logCard = new CardPanel { Dock = DockStyle.Fill, Margin = new Padding(0) };
            logCard.Controls.Add(logPanel);

            var split = new SplitContainer { Dock = DockStyle.Fill, Orientation = Orientation.Horizontal, SplitterWidth = Theme.Px(8), BackColor = Theme.Bg };
            split.Panel1.Padding = new Padding(Theme.Px(10), Theme.Px(4), Theme.Px(10), 0);
            split.Panel2.Padding = new Padding(Theme.Px(10), 0, Theme.Px(10), Theme.Px(10));
            split.Panel1.Controls.Add(tabs);
            split.Panel2.Controls.Add(logCard);
            Controls.Add(split);
            Controls.Add(top);
            Controls.Add(new AppHeader("DroidSetup", "Handy einrichten per ADB: Apps, Rechte, Termux, Duo Fold",
                Program.Build != "0" ? "Version 1.0." + Program.Build : "lokal", Icon));
            Load += (s, e) => { try { split.SplitterDistance = (int)(split.Height * 0.66); } catch { } };
        }

        Control SetupTab()
        {
            var page = new Panel { AutoScroll = true, Padding = new Padding(Theme.Px(16), Theme.Px(4), Theme.Px(16), Theme.Px(12)) };
            var col = new TableLayoutPanel { Dock = DockStyle.Top, AutoSize = true, ColumnCount = 1 };

            var apps = Row();
            chkAgent.Text = "DroidAgent"; chkAgent.Checked = true;
            chkIsland.Text = "DroidIsland"; chkIsland.Checked = true;
            chkLink.Text = "DroidLink"; chkLink.Checked = true;
            chkPlay.Text = "DroidPlay";
            chkTermux.Text = "Termux"; chkTermux.Checked = true;
            chkTermuxApi.Text = "Termux:API (optional)";
            chkGameNative.Text = "GameNative (PC-Spiele, ~550 MB)";
            chkDolphin.Text = "Dolphin (GameCube/Wii)";
            foreach (var c in new[] { chkAgent, chkIsland, chkLink, chkPlay, chkTermux, chkTermuxApi, chkGameNative, chkDolphin }) { c.AutoSize = true; c.Margin = new Padding(Theme.Px(3), Theme.Px(6), Theme.Px(14), Theme.Px(3)); apps.Controls.Add(c); }
            col.Controls.Add(Section("Apps"));
            col.Controls.Add(apps);
            var own = Row();
            own.Controls.Add(Btn("APK-Datei installieren …", PickApks));
            own.Controls.Add(new Label
            {
                Text = "eigene APK-Dateien vom PC aufs Handy – auch per Ziehen und Ablegen auf dieses Fenster",
                AutoSize = true, ForeColor = Theme.Dim, Margin = new Padding(Theme.Px(6), Theme.Px(12), Theme.Px(3), Theme.Px(3)),
            });
            col.Controls.Add(own);
            col.Controls.Add(Section("Quelle"));

            var src1 = Row();
            srcFolder.Text = "Aus Ordner:"; srcFolder.AutoSize = true; srcFolder.Margin = new Padding(Theme.Px(3), Theme.Px(7), Theme.Px(3), Theme.Px(3));
            folder.Width = Theme.Px(460);
            folder.Margin = new Padding(Theme.Px(3), Theme.Px(9), Theme.Px(3), Theme.Px(3));
            folder.Text = DefaultFolder();
            src1.Controls.Add(srcFolder);
            src1.Controls.Add(folder);
            src1.Controls.Add(Btn("…", () =>
            {
                using (var d = new FolderBrowserDialog { SelectedPath = folder.Text })
                    if (d.ShowDialog(this) == DialogResult.OK) folder.Text = d.SelectedPath;
            }, false));
            col.Controls.Add(src1);

            var src2 = Row();
            srcGithub.Text = "Neueste Version von GitHub   Token:"; srcGithub.AutoSize = true; srcGithub.Margin = new Padding(Theme.Px(3), Theme.Px(7), Theme.Px(3), Theme.Px(3));
            // Both choices sit in different rows, so they do not switch each other off by themselves.
            srcFolder.CheckedChanged += (s, e) => { if (srcFolder.Checked) srcGithub.Checked = false; };
            srcGithub.CheckedChanged += (s, e) => { if (srcGithub.Checked) srcFolder.Checked = false; };
            token.Width = Theme.Px(300);
            token.UseSystemPasswordChar = true;
            token.Margin = new Padding(Theme.Px(3), Theme.Px(9), Theme.Px(3), Theme.Px(3));
            token.Text = Store.Token;
            token.Leave += (s, e) => Store.Token = token.Text.Trim();
            if (Program.EmbeddedToken.Length > 0) SetCue(token, "eingebaut – nur für eigenen Token ausfüllen");
            var link = new LinkLabel { Text = "Token erstellen", AutoSize = true, Margin = new Padding(Theme.Px(3), Theme.Px(12), Theme.Px(3), Theme.Px(3)) };
            link.LinkClicked += (s, e) => Process.Start("https://github.com/settings/personal-access-tokens/new");
            src2.Controls.Add(srcGithub);
            src2.Controls.Add(token);
            src2.Controls.Add(link);
            col.Controls.Add(src2);
            bool haveLocal = File.Exists(Path.Combine(folder.Text, "DroidAgent.apk")) || File.Exists(Path.Combine(folder.Text, "DroidIsland.apk"));
            srcFolder.Checked = haveLocal;
            srcGithub.Checked = !haveLocal || Program.EmbeddedToken.Length > 0;
            srcFolder.Checked = !srcGithub.Checked;
            col.Controls.Add(Hint("Termux, GameNative und Dolphin kommen immer direkt von ihren Projekten (GitHub bzw. dolphin-emu.org). Für die eigenen Apps (DroidAgent, DroidIsland, DroidLink, DroidPlay) von GitHub braucht es einen Token, " +
                "solange das Repo privat ist – in den GitHub-Builds ist er eingebaut. Ein eigener Token (Fine-grained, nur dieses Repo, Contents: Read-only) hat Vorrang und wird verschlüsselt nur auf diesem PC gespeichert."));

            col.Controls.Add(Section("Einrichtung"));
            var buttons = Row();
            buttons.Controls.Add(Btn("1. Apps installieren", () => Busy("Installieren", InstallSelected)));
            buttons.Controls.Add(Btn("2. DroidAgent-Rechte erteilen", () => Busy("DroidAgent-Rechte", GrantAgent)));
            buttons.Controls.Add(Btn("3. DroidIsland + DroidLink aktivieren", () => Busy("Aktivieren", ActivateApps)));
            buttons.Controls.Add(Btn("4. Termux + ADB für DroidAgent", () => Busy("Termux", SetupTermux)));
            col.Controls.Add(buttons);
            var extra = Row();
            extra.Controls.Add(Btn("5. Live-Scharnier für DroidIsland (Galaxy Z Fold)", () => Busy("Live-Scharnier", SetupHinge)));
            extra.Controls.Add(Btn("6. Duo Fold Live + Shizuku (Original-Animation)", () => Busy("Duo Fold Live", SetupDuo)));
            extra.Controls.Add(Btn("7. Duo-Wächter in Termux", () => Busy("Duo-Wächter", SetupDuoGuard)));
            col.Controls.Add(extra);
            var all = Row();
            all.Controls.Add(Btn("Alles einrichten (1–4)", () => Busy("Alles einrichten", SetupAll), true, ButtonKind.Primary));
            all.Controls.Add(Btn("Nach Updates suchen (DroidSetup + Apps)", () => Busy("Updates", CheckUpdates)));
            all.Controls.Add(Btn("DroidLink.exe für den PC laden", () => Busy("DroidLink.exe", DownloadLinkExe)));
            col.Controls.Add(all);
            col.Controls.Add(Section("Was die Schritte tun"));
            col.Controls.Add(Hint("2: Logs aller Apps, Systemeinstellungen, dumpsys, Nutzungsdaten, Mikrofon, Benachrichtigungen, Termux-Steuerung, " +
                "„Eingeschränkte Einstellungen“ freischalten, Akku-Optimierung aus.\n3: DroidIsland: Bedienungshilfe und Benachrichtigungszugriff direkt einschalten " +
                "(umgeht die Sperre für Apps aus APK-Dateien); DroidLink: Bedienungshilfe für die Steuerung vom PC, Bildschirmübertragung ohne Nachfrage, " +
                "Drahtloses Debugging aus der App schaltbar.\n4: Termux erlaubt externe Befehle, installiert adb und verbindet sich lokal mit dem Handy – " +
                "danach kann DroidAgent das Handy ohne PC bedienen (bis zum nächsten Neustart; danach Schritt 4 erneut).\n" +
                "5: setzt Samsungs interaktiven Fold-Hintergrund (liefert den Scharnierwinkel) und startet den Helfer, damit die Island " +
                "beim Auf- und Zuklappen live mitläuft (bis zum nächsten Neustart; danach Schritt 5 erneut). Nicht Teil von „Alles einrichten“, " +
                "weil er den Hintergrund des Startbildschirms ersetzt.\n" +
                "6: installiert Duo Fold Live (github.com/joeconsorti/duo-fold-live) und Shizuku, startet Shizuku per ADB, gibt Duo die Shizuku-Freigabe " +
                "und alle Rechte und tippt Duos Einrichtung am Handy durch (der Zustimmung stimmst du hier am PC zu; Handy entsperrt lassen). Danach koppelt es " +
                "Shizuku mit „Kabelloses Debugging“ – dann startet Shizuku nach jedem Neustart von selbst, sobald das Handy im WLAN ist. " +
                "DroidIsland zeigt dann keine eigene Klapp-Animation mehr. Zum Schluss folgt Schritt 7.\n" +
                "7: legt in Termux den Duo-Wächter an (~/duo-guard.sh, startet nach jedem Hochfahren über Termux:Boot): Er prüft jede Minute Shizuku, " +
                "Duos Bedienungshilfe (auch nach einem Absturz), „Beim Zuklappen wach bleiben“ und Duos Akku-Ausnahme und repariert sie – über ADB " +
                "oder, nach einem Neustart, über Shizuku (rish). Pausieren: in Termux touch ~/.duo-guard-off · Log: ~/duo-guard.log.\n" +
                "Dolphin: GameCube- und Wii-Emulator (offizielle APK von dolphin-emu.org, etwa 20 MB). DroidPlay zeigt GameCube- und Wii-Spiele " +
                "in seiner Bibliothek und startet sie in Dolphin.\n" +
                "GameNative: Steam-, Epic-, GOG- und Amazon-Spiele für Windows auf dem Handy (Open Source, github.com/utkarshdalal/GameNative). " +
                "Die APK ist etwa 550 MB groß, DroidSetup lädt sie nur bei einer neuen Version neu. Anmelden und Spiele laden geht danach in der App.\n" +
                "APK-Datei installieren: wählt eine oder mehrere APK-Dateien im Explorer (oder du ziehst sie auf das Fenster) und installiert sie " +
                "aufs Handy, vorhandene Apps werden aktualisiert. Eine App aus mehreren Teilen (Ordner mit base.apk und split-Dateien) alle zusammen auswählen.\n" +
                "DroidLink.exe: lädt das PC-Programm von DroidLink neben DroidSetup.exe (Handy-Bildschirm am PC, Steuerung mit Maus, Tastatur und Controller)."));

            page.Controls.Add(col);
            return page;
        }

        Control TerminalTab()
        {
            var page = new Panel { AutoScroll = true, Padding = new Padding(Theme.Px(16), Theme.Px(10), Theme.Px(16), Theme.Px(12)) };
            var col = new TableLayoutPanel { Dock = DockStyle.Top, AutoSize = true, ColumnCount = 1 };
            var r = Row();
            r.Controls.Add(Lbl("adb"));
            command.Width = Theme.Px(640);
            command.Font = new Font("Consolas", 10.5f);
            command.Margin = new Padding(Theme.Px(3), Theme.Px(8), Theme.Px(3), Theme.Px(3));
            SetCue(command, "z.B. shell pm list packages -3   (Enter = ausführen, ↑/↓ = Verlauf)");
            command.KeyDown += (s, e) =>
            {
                if (e.KeyCode == Keys.Enter) { e.SuppressKeyPress = true; RunCommand(); }
                else if (e.KeyCode == Keys.Up && history.Count > 0) { historyPos = Math.Max(0, historyPos - 1); command.Text = history[historyPos]; command.SelectionStart = command.Text.Length; e.Handled = true; }
                else if (e.KeyCode == Keys.Down && history.Count > 0) { historyPos = Math.Min(history.Count, historyPos + 1); command.Text = historyPos < history.Count ? history[historyPos] : ""; command.SelectionStart = command.Text.Length; e.Handled = true; }
            };
            r.Controls.Add(command);
            r.Controls.Add(Btn("Ausführen", RunCommand, true, ButtonKind.Primary));
            col.Controls.Add(r);

            var q = Row();
            q.Controls.Add(Btn("Geräteinfo", () => Busy("Geräteinfo", DeviceInfo)));
            q.Controls.Add(Btn("Bildschirmfoto", () => Busy("Bildschirmfoto", Screenshot)));
            q.Controls.Add(Btn("Fehler-Log", () => Busy("Log", () => Shell("logcat -d -t 300 *:E", true))));
            q.Controls.Add(Btn("Eigene Apps", () => Busy("Apps", () => Shell("pm list packages -3", true))));
            q.Controls.Add(Btn("Akku", () => Busy("Akku", () => Shell("dumpsys battery", true))));
            q.Controls.Add(Btn("ADB-WLAN (tcpip 5555)", () => Busy("tcpip", () => { NeedDevice(); LogResult(adb.Run(S() + "tcpip 5555")); })));
            q.Controls.Add(Btn("Neustart", () =>
            {
                if (DarkMessage.Show(this, "Handy jetzt neu starten?", "DroidSetup", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes)
                    Busy("Neustart", () => { NeedDevice(); LogResult(adb.Run(S() + "reboot")); });
            }));
            q.Controls.Add(Btn("Log leeren", () => log.Clear(), false));
            col.Controls.Add(q);
            col.Controls.Add(Hint("Befehle ohne „adb“ davor eingeben – das gewählte Gerät wird automatisch benutzt. Beispiele: shell input keyevent 26 · " +
                "shell am start -a android.settings.SETTINGS · install C:\\Pfad\\app.apk · shell settings get secure enabled_accessibility_services"));
            page.Controls.Add(col);
            return page;
        }

        static void SetCue(TextBox box, string cue)
        {
            box.HandleCreated += (s, e) => SendMessage(box.Handle, 0x1501, (IntPtr)1, cue);
        }

        [System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
        static extern IntPtr SendMessage(IntPtr hWnd, int msg, IntPtr wParam, string lParam);

        static string DefaultFolder()
        {
            string exeDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\');
            foreach (var d in new[] { exeDir, Path.Combine(exeDir, "Build"), Path.Combine(exeDir, "..", "Build") })
            {
                try
                {
                    if (File.Exists(Path.Combine(d, "DroidAgent.apk")) || File.Exists(Path.Combine(d, "DroidIsland.apk")))
                        return Path.GetFullPath(d);
                }
                catch { }
            }
            return exeDir;
        }

        // ---------------------------------------------------------------- plumbing

        void Log(string text)
        {
            if (InvokeRequired) { BeginInvoke((Action)(() => Log(text))); return; }
            Theme.AppendLog(log, null, text);
        }

        void LogResult(AdbResult r)
        {
            if (!string.IsNullOrEmpty(r.Output)) Log(r.Output);
            if (!r.Ok) Log("(Exit-Code " + r.ExitCode + ")");
        }

        /// <summary>Runs work in the background with all action buttons disabled.</summary>
        void Busy(string title, Action work)
        {
            busy = true;
            foreach (var c in actions) c.Enabled = false;
            command.Enabled = false;
            UseWaitCursor = true;
            Task.Run(() =>
            {
                try { work(); }
                catch (Exception e) { Log("✗ " + title + ": " + e.Message); }
            }).ContinueWith(t => BeginInvoke((Action)(() =>
            {
                busy = false;
                foreach (var c in actions) c.Enabled = true;
                command.Enabled = true;
                UseWaitCursor = false;
                if (command.Visible) command.Focus();
            })));
        }

        T Ui<T>(Func<T> f) { return InvokeRequired ? (T)Invoke(f) : f(); }

        string S() { return serial == null ? "" : "-s " + serial + " "; }

        /// <summary>Own token from the field, otherwise the one built in by the workflow.</summary>
        string Tok()
        {
            string own = Ui(() => token.Text.Trim());
            return own.Length > 0 ? own : Program.EmbeddedToken;
        }

        void NeedDevice()
        {
            if (adb.Exe == null) throw new Exception("ADB fehlt.");
            if (serial == null) RefreshDevices();
            if (serial == null) throw new Exception("Kein Gerät verbunden. USB-Debugging aktivieren und am Handy erlauben, dann „Aktualisieren“.");
        }

        AdbResult Shell(string cmd, bool show = false)
        {
            var r = adb.Run(S() + "shell " + cmd);
            if (show) { Log("$ " + cmd); LogResult(r); }
            return r;
        }

        /// <summary>A shell command that is part of a setup step: logs one line with ✓/✗.</summary>
        bool Step(string label, string cmd)
        {
            var r = Shell(cmd);
            bool ok = r.Ok && !r.Output.Contains("Exception") && !r.Output.StartsWith("Error") && !r.Output.Contains("Unknown") && !r.Output.Contains("not found");
            Log((ok ? "  ✓ " : "  ✗ ") + label + (ok || string.IsNullOrEmpty(r.Output) ? "" : " – " + FirstLine(r.Output)));
            return ok;
        }

        static string FirstLine(string s)
        {
            var l = s.Split('\n').Select(x => x.Trim()).FirstOrDefault(x => x.Length > 0) ?? "";
            return l.Length > 160 ? l.Substring(0, 160) + "…" : l;
        }

        bool Installed(string pkg)
        {
            return Shell("pm path " + pkg).Output.Contains("package:");
        }

        // ---------------------------------------------------------------- actions

        void Startup()
        {
            Log("DroidSetup" + (Program.Build != "0" ? " 1.0." + Program.Build : "") + " – Apps aus dem Repo " + Net.Repo);
            if (!adb.Find()) adb.Download();
            else Log("ADB: " + adb.Exe);
            var v = adb.Run("version");
            Log(FirstLine(v.Output));
            adb.Run("start-server", 30000);
            RefreshDevices();
            CleanupOldExe();
            CheckSelfUpdate(true);
        }

        void RefreshDevices()
        {
            if (adb.Exe == null) return;
            var r = adb.Run("devices -l", 30000);
            var list = new List<string>();
            var problems = new List<string>();
            foreach (var raw in r.Output.Split('\n'))
            {
                var line = raw.Trim();
                if (line.Length == 0 || line.StartsWith("List of") || line.StartsWith("*")) continue;
                var parts = line.Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (parts.Length < 2) continue;
                if (parts[1] == "device")
                {
                    string model = parts.FirstOrDefault(p => p.StartsWith("model:"));
                    list.Add(parts[0] + (model != null ? "  (" + model.Substring(6).Replace('_', ' ') + ")" : ""));
                }
                else if (parts[1] == "unauthorized") problems.Add(parts[0] + ": am Handy die Abfrage „USB-Debugging zulassen?“ bestätigen");
                else if (parts[1] == "offline") problems.Add(parts[0] + ": offline – Kabel neu einstecken");
            }
            Ui(() =>
            {
                string keep = serial;
                devices.Items.Clear();
                foreach (var d in list) devices.Items.Add(d);
                int idx = list.FindIndex(d => keep != null && d.StartsWith(keep + " ") || d == keep);
                if (devices.Items.Count > 0) devices.SelectedIndex = idx >= 0 ? idx : 0;
                else serial = null;
                status.Text = list.Count == 0 ? "kein Gerät" : list.Count + " Gerät(e) verbunden";
                status.ForeColor = list.Count == 0 ? Theme.DangerText : Theme.Success;
                return 0;
            });
            foreach (var p in problems) Log("! " + p);
            if (list.Count == 0 && problems.Count == 0) Log("Kein Gerät gefunden. USB-Debugging aktivieren und Kabel anschließen oder per WLAN verbinden.");
            else foreach (var d in list) Log("Gerät: " + d);
        }

        void Pair()
        {
            string addr = Ui(() => pairAddr.Text.Trim()), code = Ui(() => pairCode.Text.Trim());
            if (addr.Length == 0 || code.Length == 0) throw new Exception("IP:Port und Code aus „Gerät mit Kopplungscode koppeln“ eintragen.");
            var r = adb.Run("pair " + addr + " " + code, 30000);
            LogResult(r);
            if (r.Output.Contains("Successfully")) Log("Gekoppelt. Jetzt die IP:Port von „Drahtloses Debugging“ (nicht die Kopplungs-Port) bei „Verbinden“ eintragen.");
        }

        void Connect()
        {
            string addr = Ui(() => connectAddr.Text.Trim());
            if (addr.Length == 0) throw new Exception("IP:Port eintragen (steht unter Drahtloses Debugging).");
            LogResult(adb.Run("connect " + addr, 30000));
            RefreshDevices();
        }

        // ---------------------------------------------------------------- updates

        /// <summary>Checks GitHub for a newer DroidSetup; on startup it only asks when there is one.</summary>
        void CheckSelfUpdate(bool quiet)
        {
            int current;
            int.TryParse(Program.Build, out current);
            Net.Asset a;
            try
            {
                a = Net.LatestOwn("droidsetup", "DroidSetup.exe", Tok());
            }
            catch (Exception e)
            {
                if (!quiet) Log("✗ Update-Prüfung DroidSetup: " + e.Message);
                else Log("  (Update-Prüfung übersprungen: " + e.Message + ")");
                return;
            }
            if (current == 0)
            {
                Log("DroidSetup: lokaler Build ohne Versionsnummer, neueste auf GitHub ist 1.0." + a.Build + ".");
                return;
            }
            if (a.Build <= current)
            {
                Log("DroidSetup ist aktuell (1.0." + current + ").");
                return;
            }
            Log("DroidSetup 1.0." + a.Build + " ist verfügbar (installiert: 1.0." + current + ").");
            bool yes = Ui(() => DarkMessage.Show(this, "DroidSetup 1.0." + a.Build + " ist verfügbar (du hast 1.0." + current + ").\n\nJetzt aktualisieren? Das Programm startet danach neu.",
                "DroidSetup-Update", MessageBoxButtons.YesNo, MessageBoxIcon.Information) == DialogResult.Yes);
            if (yes) SelfUpdate(a);
        }

        /// <summary>Downloads the new exe, swaps it with the running one (renaming a running exe is allowed) and restarts.</summary>
        void SelfUpdate(Net.Asset a)
        {
            string exe = Application.ExecutablePath;
            string fresh = exe + ".new", old = exe + ".old";
            Log("Lade DroidSetup 1.0." + a.Build + " …");
            Net.Download(a.ApiUrl, fresh, Tok(), "application/octet-stream", p => Log("  " + p + " %"));
            if (new FileInfo(fresh).Length < 10000) throw new Exception("Download unvollständig.");
            if (File.Exists(old)) File.Delete(old);
            File.Move(exe, old);
            File.Move(fresh, exe);
            Log("✓ Aktualisiert – starte neu …");
            Process.Start(exe);
            Ui(() => { Close(); return 0; });
        }

        static void CleanupOldExe()
        {
            try
            {
                string old = Application.ExecutablePath + ".old";
                if (File.Exists(old)) File.Delete(old);
            }
            catch { }
        }

        /// <summary>Installed version code of an app on the phone, 0 if missing.</summary>
        int InstalledBuild(string pkg)
        {
            var o = Shell("dumpsys package " + pkg + " | grep versionCode").Output;
            int i = o.IndexOf("versionCode=");
            if (i < 0) return 0;
            var digits = new string(o.Substring(i + 12).TakeWhile(char.IsDigit).ToArray());
            int n;
            return int.TryParse(digits, out n) ? n : 0;
        }

        /// <summary>Compares DroidSetup and the apps on the phone with GitHub and offers to update what is old.</summary>
        void CheckUpdates()
        {
            Log("» Nach Updates suchen");
            CheckSelfUpdate(false);
            if (adb.Exe == null || serial == null) { Log("  Kein Gerät verbunden – App-Versionen auf dem Handy nicht geprüft."); return; }
            string tok = Tok();
            Store.Token = Ui(() => token.Text.Trim());
            var outdated = new List<string>();
            foreach (var app in new[] { new[] { "DroidAgent", AgentPkg }, new[] { "DroidIsland", IslandPkg }, new[] { "DroidLink", LinkPkg }, new[] { "DroidPlay", PlayPkg } })
            {
                int have = InstalledBuild(app[1]);
                Net.Asset a;
                try { a = Net.LatestOwn(app[0].ToLowerInvariant(), app[0] + ".apk", tok); }
                catch (Exception e) { Log("  ✗ " + app[0] + ": " + e.Message); continue; }
                if (have == 0) Log("  " + app[0] + ": nicht installiert (neueste 1.0." + a.Build + ")");
                else if (a.Build > have) { Log("  ⬆ " + app[0] + ": 1.0." + have + " → 1.0." + a.Build); outdated.Add(app[0]); }
                else Log("  ✓ " + app[0] + ": 1.0." + have + " ist aktuell");
            }
            foreach (var app in new[] { new[] { "GameNative", GameNativePkg }, new[] { "Dolphin", DolphinPkg } })
            {
                string have = InstalledVersion(app[1]);
                if (have.Length == 0) continue;
                try
                {
                    string latest = LatestVersion(app[0]);
                    if (latest.Length > 0 && !have.StartsWith(latest)) { Log("  ⬆ " + app[0] + ": " + have + " → " + latest); outdated.Add(app[0]); }
                    else Log("  ✓ " + app[0] + ": " + have + " ist aktuell");
                }
                catch (Exception e) { Log("  ✗ " + app[0] + ": " + e.Message); }
            }
            if (outdated.Count == 0) return;
            bool yes = Ui(() => DarkMessage.Show(this, "Neue Versionen: " + string.Join(", ", outdated) + "\n\nJetzt auf dem Handy aktualisieren?",
                "App-Updates", MessageBoxButtons.YesNo, MessageBoxIcon.Information) == DialogResult.Yes);
            if (!yes) return;
            bool was = Ui(() => srcGithub.Checked);
            Ui(() => { srcGithub.Checked = true; return 0; });
            try { foreach (var app in outdated) Install(app); }
            finally { Ui(() => { srcGithub.Checked = was; srcFolder.Checked = !was; return 0; }); }
        }

        void SetupAll()
        {
            InstallSelected();
            if (Installed(AgentPkg)) GrantAgent();
            if (Installed(IslandPkg)) ActivateIsland();
            if (Installed(LinkPkg)) ActivateLink();
            if (Ui(() => chkTermux.Checked)) SetupTermux();
            Log("✓ Fertig. DroidAgent öffnen, API-Key eintragen und unter Einstellungen → Termux & ADB „Verbindung testen“.");
        }

        string Abi()
        {
            string abi = Shell("getprop ro.product.cpu.abi").Output.Trim();
            return abi.Length == 0 ? "arm64-v8a" : abi;
        }

        string Cache
        {
            get
            {
                string d = Path.Combine(Path.GetTempPath(), "DroidSetup");
                Directory.CreateDirectory(d);
                return d;
            }
        }

        /// <summary>Gets the APK file of one app: local folder or GitHub.</summary>
        string GetApk(string label)
        {
            bool fromGithub = Ui(() => srcGithub.Checked);
            string dir = Ui(() => folder.Text.Trim());
            string tok = Tok();
            Store.Token = Ui(() => token.Text.Trim());
            if (label == "Termux" || label == "Termux:API" || label == "Termux:Boot")
            {
                string localName = label == "Termux" ? "termux-app" : label == "Termux:API" ? "termux-api" : "termux-boot";
                if (!fromGithub && Directory.Exists(dir))
                {
                    var local = Directory.GetFiles(dir, localName + "*.apk").FirstOrDefault();
                    if (local != null) return local;
                }
                string abi = Abi();
                Net.Asset a;
                if (label == "Termux")
                {
                    try { a = Net.LatestPublic("termux/termux-app", n => n.Contains("github") && n.EndsWith("_" + abi + ".apk")); }
                    catch { a = Net.LatestPublic("termux/termux-app", n => n.Contains("github") && n.EndsWith("_universal.apk")); }
                }
                // The GitHub builds of the plugins are signed like Termux from GitHub (otherwise Android refuses them).
                else a = Net.LatestPublic(label == "Termux:API" ? "termux/termux-api" : "termux/termux-boot", n => n.EndsWith(".apk") && n.Contains("github"));
                string file = Path.Combine(Cache, a.Name);
                Log("  Lade " + a.Name + " (" + a.Release + ") …");
                Net.Download(a.BrowserUrl, file, null, null, p => Log("    " + p + " %"));
                return file;
            }
            if (label == "Dolphin" && !fromGithub && Directory.Exists(dir))
            {
                var local = Directory.GetFiles(dir, "dolphin*.apk").OrderByDescending(File.GetLastWriteTimeUtc).FirstOrDefault();
                if (local != null) return local;
            }
            if (label == "GameNative" && !fromGithub && Directory.Exists(dir))
            {
                var local = Directory.GetFiles(dir, "gamenative*.apk").Where(IsMainGameNativeApk).OrderByDescending(File.GetLastWriteTimeUtc).FirstOrDefault();
                if (local != null) return local;
            }
            if (label == "Duo Fold Live" || label == "Shizuku" || label == "GameNative" || label == "Dolphin")
            {
                var pub = PublicAsset(label);
                string pubFile = Path.Combine(Cache, pub.Name);
                // GameNative is about 550 MB: a finished download of the same release is used again.
                if (pub.Size > 0 && File.Exists(pubFile) && new FileInfo(pubFile).Length == pub.Size)
                {
                    Log("  " + pub.Name + " (" + pub.Release + ") ist schon geladen.");
                    return pubFile;
                }
                Log("  Lade " + pub.Name + " (" + pub.Release + (pub.Size > 0 ? ", " + (pub.Size >> 20) + " MB" : "") + ") …");
                Net.Download(pub.BrowserUrl, pubFile, null, null, p => Log("    " + p + " %"));
                return pubFile;
            }
            string apk = label + ".apk";
            if (!fromGithub)
            {
                string f = Path.Combine(dir, apk);
                if (!File.Exists(f)) throw new Exception(apk + " nicht im Ordner " + dir + " gefunden (oder „Neueste Version von GitHub“ wählen).");
                return f;
            }
            var own = Net.LatestOwn(label.ToLowerInvariant(), apk, tok);
            string target = Path.Combine(Cache, apk);
            Log("  Lade " + own.Release + " von GitHub …");
            Net.Download(own.ApiUrl, target, tok, "application/octet-stream", p => Log("    " + p + " %"));
            return target;
        }

        /// <summary>Latest release APK of Duo Fold Live, Shizuku or GameNative (public repos, no token).</summary>
        static Net.Asset PublicAsset(string label)
        {
            if (label == "GameNative") return Net.LatestPublic("utkarshdalal/GameNative", IsMainGameNativeApk);
            if (label == "Dolphin") return Net.Dolphin();
            return label == "Duo Fold Live"
                ? Net.LatestPublic("joeconsorti/duo-fold-live", n => n.StartsWith("Duo-Fold-Live") && n.EndsWith(".apk"))
                : Net.LatestPublic("RikkaApps/Shizuku", n => n.ToLowerInvariant().StartsWith("shizuku") && n.EndsWith(".apk"));
        }

        /// <summary>Newest version number of a public app: "1.4.2" from "v1.4.2"; Dolphin's are like "2609b".</summary>
        static string LatestVersion(string label)
        {
            string release = PublicAsset(label).Release;
            return label == "Dolphin" ? release.Trim() : VersionIn(release);
        }

        /// <summary>gamenative-v1.4.2.apk, not the build for XR headsets (-legacy-xr) or a test build (-prerelease).</summary>
        static bool IsMainGameNativeApk(string name)
        {
            string n = Path.GetFileName(name).ToLowerInvariant();
            return n.StartsWith("gamenative") && n.EndsWith(".apk") && !n.Contains("xr") && !n.Contains("prerelease");
        }

        /// <summary>Installs Duo Fold Live / Shizuku only when missing or older than the latest release.</summary>
        void InstallIfOutdated(string label, string pkg)
        {
            string have = InstalledVersion(pkg);
            if (have.Length > 0)
            {
                string latest = "";
                try { latest = LatestVersion(label); }
                catch (Exception e) { Log("  (" + label + ": neueste Version nicht abrufbar – " + e.Message + ")"); }
                if (latest.Length == 0 || have.StartsWith(latest)) { Log("  ✓ " + label + " " + have + " ist installiert"); return; }
                Log("  " + label + ": " + have + " → " + latest);
            }
            Install(label);
        }

        string InstalledVersion(string pkg)
        {
            var o = Shell("dumpsys package " + pkg + " | grep versionName").Output;
            int i = o.IndexOf("versionName=");
            return i < 0 ? "" : o.Substring(i + 12).Split('\n')[0].Trim();
        }

        static string VersionIn(string s)
        {
            var m = Regex.Match(s ?? "", "\\d+(\\.\\d+)+");
            return m.Success ? m.Value : "";
        }

        void Install(string label)
        {
            Log("» " + label);
            InstallFile(label, GetApk(label));
        }

        // ---------------------------------------------------------------- own APK files

        /// <summary>Chooses APK files in the Explorer dialog and installs them.</summary>
        void PickApks()
        {
            string start = apkFolder ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
            using (var d = new OpenFileDialog
            {
                Title = "APK-Dateien zum Installieren wählen",
                Filter = "Android-Apps (*.apk)|*.apk|Alle Dateien (*.*)|*.*",
                Multiselect = true,
                InitialDirectory = Directory.Exists(start) ? start : "",
            })
            {
                if (d.ShowDialog(this) != DialogResult.OK || d.FileNames.Length == 0) return;
                apkFolder = Path.GetDirectoryName(d.FileNames[0]);
                var files = d.FileNames;
                Busy("APK installieren", () => InstallApkFiles(files));
            }
        }

        /// <summary>Lets APK files be dropped anywhere on the window (every control, since the children cover the form).</summary>
        void EnableApkDrop(Control c)
        {
            c.AllowDrop = true;
            c.DragEnter += (s, e) => e.Effect = !busy && DroppedApks(e).Length > 0 ? DragDropEffects.Copy : DragDropEffects.None;
            c.DragDrop += (s, e) =>
            {
                var files = DroppedApks(e);
                if (files.Length == 0) return;
                if (busy) { Log("Bitte warten, bis der laufende Schritt fertig ist, dann die APK erneut ablegen."); return; }
                Busy("APK installieren", () => InstallApkFiles(files));
            };
            foreach (Control child in c.Controls) EnableApkDrop(child);
        }

        static string[] DroppedApks(DragEventArgs e)
        {
            if (!e.Data.GetDataPresent(DataFormats.FileDrop)) return new string[0];
            var all = e.Data.GetData(DataFormats.FileDrop) as string[];
            return all == null ? new string[0] : all.Where(f => f.EndsWith(".apk", StringComparison.OrdinalIgnoreCase) && File.Exists(f)).ToArray();
        }

        /// <summary>
        /// Installs APK files from the PC. Several files from one folder with a base.apk are the parts of one app
        /// (split APKs) and go in together; otherwise each file is its own app.
        /// </summary>
        void InstallApkFiles(string[] files)
        {
            NeedDevice();
            if (files.Length > 1 && files.Any(f => Path.GetFileName(f).Equals("base.apk", StringComparison.OrdinalIgnoreCase))
                && files.Select(f => Path.GetDirectoryName(f)).Distinct(StringComparer.OrdinalIgnoreCase).Count() == 1)
            {
                long total = files.Sum(f => new FileInfo(f).Length);
                Log("» App aus " + files.Length + " Teilen (" + Path.GetFileName(Path.GetDirectoryName(files[0])) + ", " + Math.Max(1, total >> 20) + " MB)");
                var r = adb.Run(S() + "install-multiple -r -g " + string.Join(" ", files.Select(f => "\"" + f + "\"")), total > 100L << 20 ? 2400000 : 600000);
                ReportInstall("App", r);
                return;
            }
            int ok = 0;
            foreach (var f in files)
            {
                string name = Path.GetFileName(f);
                Log("» " + name + " (" + Math.Max(1, new FileInfo(f).Length >> 20) + " MB)");
                if (InstallFile(Path.GetFileNameWithoutExtension(f), f)) ok++;
            }
            if (files.Length > 1) Log((ok == files.Length ? "✓ " : "! ") + ok + " von " + files.Length + " APK-Dateien installiert.");
        }

        /// <summary>adb install of one APK file; logs the result with hints. True when Android reported success.</summary>
        bool InstallFile(string label, string file)
        {
            long size = new FileInfo(file).Length;
            if (size > 100L << 20)
            {
                long free = FreeDataBytes();
                if (free > 0 && free < size * 2)
                    Log("  ! Auf dem Handy sind nur " + (free >> 20) + " MB frei – für " + label + " braucht es etwa " + (size * 2 >> 20) + " MB. Ich versuche es trotzdem.");
                Log("  Übertrage " + (size >> 20) + " MB aufs Handy, das dauert eine Weile (über WLAN mehrere Minuten) …");
            }
            // -r replace, -g grant all runtime permissions of the manifest (e.g. Termux RUN_COMMAND for DroidAgent).
            var r = adb.Run(S() + "install -r -g \"" + file + "\"", size > 100L << 20 ? 2400000 : 600000);
            return ReportInstall(label, r);
        }

        bool ReportInstall(string label, AdbResult r)
        {
            if (r.Ok && r.Output.Contains("Success")) { Log("  ✓ " + label + " installiert"); return true; }
            Log("  ✗ " + label + ": " + FirstLine(r.Output));
            if (r.Output.Contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
                Log("    Die installierte Version ist anders signiert. Erst deinstallieren: im Terminal „uninstall <paket>“ (Daten gehen verloren).");
            else if (r.Output.Contains("INSTALL_FAILED_VERIFICATION_FAILURE") || r.Output.Contains("rejected"))
                Log("    Play Protect hat blockiert. Am Handy Play Store → Profil → Play Protect → Zahnrad → „Apps mit Play Protect scannen“ kurz ausschalten und erneut installieren.");
            else if (r.Output.Contains("INSTALL_FAILED_USER_RESTRICTED"))
                Log("    Am Handy die Installationsabfrage bestätigen (Xiaomi/Samsung: Entwickleroptionen → „Über USB installieren“ erlauben).");
            else if (r.Output.Contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") || r.Output.Contains("not enough space"))
                Log("    Auf dem Handy ist zu wenig Speicher frei.");
            else if (r.Output.Contains("INSTALL_FAILED_NO_MATCHING_ABIS"))
                Log("    Die App läuft auf diesem Gerät nicht (falscher Prozessor-Typ, z. B. im x86-Emulator).");
            else if (r.Output.Contains("INSTALL_FAILED_OLDER_SDK"))
                Log("    Die App braucht eine neuere Android-Version als die auf dem Handy.");
            else if (r.Output.Contains("INSTALL_FAILED_VERSION_DOWNGRADE"))
                Log("    Auf dem Handy ist schon eine neuere Version installiert.");
            else if (r.Output.Contains("INSTALL_PARSE_FAILED") || r.Output.Contains("INSTALL_FAILED_INVALID_APK"))
                Log("    Die Datei ist keine gültige APK oder unvollständig (Download wiederholen).");
            else if (r.Output.Contains("INSTALL_FAILED_MISSING_SPLIT"))
                Log("    Die App besteht aus mehreren Teilen: alle APK-Dateien des Ordners zusammen auswählen (mit base.apk).");
            return false;
        }

        /// <summary>Free bytes on the phone's /data (0 if unknown).</summary>
        long FreeDataBytes()
        {
            // df -k /data: "Filesystem 1K-blocks Used Available Use% Mounted on" + one line.
            var lines = Shell("df -k /data").Output.Split('\n').Where(l => l.Trim().Length > 0).ToArray();
            if (lines.Length < 2) return 0;
            var cols = Regex.Split(lines[lines.Length - 1].Trim(), "\\s+");
            long kb;
            return cols.Length >= 4 && long.TryParse(cols[3], out kb) ? kb * 1024 : 0;
        }

        void InstallSelected()
        {
            NeedDevice();
            bool agent = Ui(() => chkAgent.Checked), island = Ui(() => chkIsland.Checked), termux = Ui(() => chkTermux.Checked), api = Ui(() => chkTermuxApi.Checked);
            bool link = Ui(() => chkLink.Checked), play = Ui(() => chkPlay.Checked), gameNative = Ui(() => chkGameNative.Checked);
            bool dolphin = Ui(() => chkDolphin.Checked);
            if (!agent && !island && !link && !play && !termux && !api && !gameNative && !dolphin) throw new Exception("Keine App ausgewählt.");
            // Termux first, so DroidAgent's install can already grant the Termux permission.
            if (termux) Install("Termux");
            if (api) Install("Termux:API");
            if (agent) Install("DroidAgent");
            if (island) Install("DroidIsland");
            if (link) Install("DroidLink");
            if (play) Install("DroidPlay");
            // About 550 MB: only when missing or older than the latest release.
            if (gameNative) InstallIfOutdated("GameNative", GameNativePkg);
            if (dolphin) InstallIfOutdated("Dolphin", DolphinPkg);
        }

        void GrantAgent()
        {
            NeedDevice();
            if (!Installed(AgentPkg)) throw new Exception("DroidAgent ist nicht installiert.");
            Log("» DroidAgent-Rechte");
            string p = AgentPkg;
            Step("Eingeschränkte Einstellungen freigeben", "appops set " + p + " ACCESS_RESTRICTED_SETTINGS allow");
            Step("Logs aller Apps (READ_LOGS)", "pm grant " + p + " android.permission.READ_LOGS");
            Step("Systemeinstellungen (WRITE_SECURE_SETTINGS)", "pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS");
            Step("dumpsys (DUMP)", "pm grant " + p + " android.permission.DUMP");
            Step("Mikrofon", "pm grant " + p + " android.permission.RECORD_AUDIO");
            Step("Benachrichtigungen", "pm grant " + p + " android.permission.POST_NOTIFICATIONS");
            Step("Nutzungsdaten", "appops set " + p + " GET_USAGE_STATS allow");
            Step("Alle Dateien", "appops set " + p + " MANAGE_EXTERNAL_STORAGE allow");
            Step("Über anderen Apps anzeigen", "appops set " + p + " SYSTEM_ALERT_WINDOW allow");
            Step("Einstellungen ändern", "appops set " + p + " WRITE_SETTINGS allow");
            Step("Akku-Optimierung aus", "dumpsys deviceidle whitelist +" + p);
            if (Installed(TermuxPkg)) GrantTermuxPermission();
            else Log("  – Termux nicht installiert, Termux-Recht übersprungen");
            Shell("am force-stop " + p);
            Log("  DroidAgent wurde beendet, damit die Rechte greifen – einfach neu öffnen.");
        }

        void ActivateIsland()
        {
            NeedDevice();
            if (!Installed(IslandPkg)) throw new Exception("DroidIsland ist nicht installiert.");
            Log("» DroidIsland aktivieren");
            Step("Eingeschränkte Einstellungen freigeben", "appops set " + IslandPkg + " ACCESS_RESTRICTED_SETTINGS allow");
            string current = Shell("settings get secure enabled_accessibility_services").Output.Trim();
            var list = current == "null" || current.Length == 0 ? new List<string>() : current.Split(':').Where(x => x.Length > 0).ToList();
            if (!list.Contains(IslandA11y)) list.Add(IslandA11y);
            Step("Bedienungshilfe einschalten", "settings put secure enabled_accessibility_services " + string.Join(":", list));
            Step("Bedienungshilfen aktiv", "settings put secure accessibility_enabled 1");
            Step("Benachrichtigungszugriff", "cmd notification allow_listener " + IslandListener);
            Step("Akku-Optimierung aus", "dumpsys deviceidle whitelist +" + IslandPkg);
            Log("  Die Island sollte jetzt oben am Bildschirm erscheinen.");
        }

        /// <summary>Step 3: DroidIsland and DroidLink, whichever is installed.</summary>
        void ActivateApps()
        {
            NeedDevice();
            bool island = Installed(IslandPkg), link = Installed(LinkPkg);
            if (!island && !link) throw new Exception("Weder DroidIsland noch DroidLink ist installiert – erst Schritt 1.");
            if (island) ActivateIsland(); else Log("  – DroidIsland nicht installiert");
            if (link) ActivateLink(); else Log("  – DroidLink nicht installiert");
        }

        /// <summary>What DroidLink.exe's "App einrichten" does: control from the PC without prompts on the phone.</summary>
        void ActivateLink()
        {
            NeedDevice();
            if (!Installed(LinkPkg)) throw new Exception("DroidLink ist nicht installiert.");
            Log("» DroidLink einrichten");
            string p = LinkPkg;
            Step("Eingeschränkte Einstellungen freigeben", "appops set " + p + " ACCESS_RESTRICTED_SETTINGS allow");
            Step("Bildschirmübertragung ohne Nachfrage", "appops set " + p + " PROJECT_MEDIA allow");
            Step("Drahtloses Debugging aus der App schalten", "pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS");
            Step("Benachrichtigungen", "pm grant " + p + " android.permission.POST_NOTIFICATIONS");
            EnableA11y(LinkA11y, "DroidLink");
            Step("Akku-Optimierung aus", "dumpsys deviceidle whitelist +" + p);
            Log("  Am PC: DroidLink.exe starten (Knopf „DroidLink.exe für den PC laden“) → „Suchen“ → verbinden.");
        }

        /// <summary>Puts the newest DroidLink.exe next to DroidSetup.exe (or on the desktop) and offers to start it.</summary>
        void DownloadLinkExe()
        {
            Log("» DroidLink.exe für den PC");
            string tok = Tok();
            var a = Net.LatestOwn("droidlink", "DroidLink.exe", tok);
            string tmp = Path.Combine(Cache, "DroidLink.exe");
            Log("  Lade " + a.Release + " von GitHub …");
            Net.Download(a.ApiUrl, tmp, tok, "application/octet-stream", p => Log("    " + p + " %"));
            if (new FileInfo(tmp).Length < 10000) throw new Exception("Download unvollständig.");
            string target = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "DroidLink.exe");
            try
            {
                File.Copy(tmp, target, true);
            }
            catch (UnauthorizedAccessException)
            {
                target = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "DroidLink.exe");
                File.Copy(tmp, target, true);
            }
            catch (IOException)
            {
                Log("  ✗ DroidLink.exe läuft gerade – erst schließen, dann noch einmal laden. (Sie aktualisiert sich auch selbst.)");
                return;
            }
            Log("  ✓ " + target);
            if (adb.Exe != null && serial != null && !Installed(LinkPkg))
                Log("  Tipp: Die DroidLink-App fehlt noch auf dem Handy – oben „DroidLink“ anhaken und Schritt 1 + 3.");
            if (Ui(() => DarkMessage.Show(this, "DroidLink.exe liegt jetzt hier:\n" + target + "\n\nJetzt starten?", "DroidLink",
                    MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes))
                Process.Start(target);
        }

        /// <summary>
        /// Live hinge for DroidIsland: Samsung's interactive fold wallpaper on both home screens (it logs the hinge
        /// angle), then the helper from the DroidIsland APK as shell user, which passes the angle on to the app.
        /// </summary>
        void SetupHinge()
        {
            NeedDevice();
            if (!Installed(IslandPkg)) throw new Exception("DroidIsland ist nicht installiert.");
            Log("» Live-Scharnier für DroidIsland");
            int build = InstalledBuild(IslandPkg);
            if (build > 0 && build < HingeMinBuild)
            {
                Log("  ✗ DroidIsland 1.0." + build + " ist zu alt (Live-Scharnier ab 1.0." + HingeMinBuild + "). Erst „Nach Updates suchen“, dann Schritt 5 wiederholen.");
                return;
            }
            string model = Shell("getprop ro.product.model").Output.Trim();
            Log("  Gerät: " + model);
            string cp = "CLASSPATH=$(pm path " + IslandPkg + " | head -n1 | cut -d: -f2) ";

            Log("  Setze Samsungs interaktiven Fold-Hintergrund (Innen + Außen) …");
            var wp = adb.Run(S() + "shell \"" + cp + "app_process /system/bin " + HingeMain + " wallpaper\"", 90000);
            foreach (var line in wp.Output.Split('\n').Select(x => x.TrimEnd()).Where(x => x.Length > 0))
                Log("    " + line);
            if (!wp.Ok || wp.Output.Contains("FEHLER"))
                Log("    Hintergrund nicht gesetzt – von Hand: Einstellungen → Hintergrund und Stil → den interaktiven Fold-Hintergrund von Samsung wählen.");

            Log("  Starte den Scharnier-Helfer …");
            adb.Run(S() + "shell \"" + cp + "app_process /system/bin " + HingeMain + " stop\"", 20000);
            adb.Run(S() + "shell \"" + cp + "setsid app_process /system/bin " + HingeMain + " serve </dev/null >/dev/null 2>&1 &\"", 20000);
            bool running = false;
            for (int i = 0; i < 10 && !running; i++)
            {
                Thread.Sleep(700);
                // 47291 = 0xB8BB, state 0A = listening
                running = Shell("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | grep -i ':B8BB .* 0A '").Output.Trim().Length > 0;
            }
            Log(running ? "  ✓ Helfer läuft" : "  ? Helfer-Start nicht bestätigt – in DroidIsland unter „Live-Scharnier“ nachsehen.");
            Step("Zweiter Fenstertyp für den Scharnier-Befehl", "appops set " + IslandPkg + " SYSTEM_ALERT_WINDOW allow");
            Step("DroidIsland auf „ADB“ stellen", "am broadcast -a com.bollshii.droidisland.SET_HINGE -p " + IslandPkg + " --ei mode 1");
            Log("  Fertig. Klapp das Handy auf und zu – in DroidIsland → Live-Scharnier sollte der Winkel mitlaufen.");
            Log("  Nach einem Neustart des Handys ist der Helfer weg – dann hier Schritt 5 erneut (der Hintergrund bleibt).");
        }

        const string ShizukuApi = "moe.shizuku.manager.permission.API_V23";

        /// <summary>
        /// The original fold animation: Duo Fold Live (MIT, github.com/joeconsorti/duo-fold-live) plus Shizuku,
        /// which it needs for the hinge angle and screen capture. All over ADB: Shizuku's authorization for Duo,
        /// Duo's own setup (taps on the phone; the consent is asked here on the PC) and Shizuku's autostart via
        /// Wireless debugging, so the connection survives reboots.
        /// </summary>
        void SetupDuo()
        {
            NeedDevice();
            Log("» Duo Fold Live + Shizuku");
            string model = Shell("getprop ro.product.model").Output.Trim();
            int sdk;
            int.TryParse(Shell("getprop ro.build.version.sdk").Output.Trim(), out sdk);
            Log("  Gerät: " + model + ", Android-SDK " + sdk);
            if (sdk > 0 && sdk < 34) throw new Exception("Duo Fold Live braucht mindestens Android 14.");
            if (sdk > 0 && sdk != 37) Log("  Hinweis: Duo Fold Live ist für Android 17 (SDK 37) gebaut und richtet sich sonst eventuell nicht ein.");
            if (!model.StartsWith("SM-F97") && !model.StartsWith("SM-F966")) Log("  Hinweis: Duo Fold Live ist nur auf dem Galaxy Z Fold 8 getestet.");

            InstallIfOutdated("Shizuku", ShizukuPkg);
            InstallIfOutdated("Duo Fold Live", DuoPkg);
            if (!Installed(ShizukuPkg) || !Installed(DuoPkg)) throw new Exception("Duo Fold Live oder Shizuku ist nicht installiert.");

            Log("  Rechte:");
            // Shizuku takes the authorizations from this runtime permission whenever its server starts, so granting
            // it and (re)starting Shizuku authorizes Duo without the dialog on the phone.
            Shell("pm grant " + DuoPkg + " " + ShizukuApi);
            bool granted = Shell("dumpsys package " + DuoPkg + " | grep " + ShizukuApi).Output.Contains("granted=true");
            Log((granted ? "  ✓ " : "  ✗ ") + "Duo: Shizuku-Freigabe" + (granted ? "" : " – dann fragt Shizuku am Handy, DroidSetup tippt „Immer zulassen“"));
            Step("Duo: „Eingeschränkte Einstellungen“ freigeben", "appops set " + DuoPkg + " ACCESS_RESTRICTED_SETTINGS allow");
            Step("Duo: Über anderen Apps anzeigen", "appops set " + DuoPkg + " SYSTEM_ALERT_WINDOW allow");
            Step("Duo: Benachrichtigungen", "pm grant " + DuoPkg + " android.permission.POST_NOTIFICATIONS");
            KeepAlive(DuoPkg, "Duo");
            EnableA11y(DuoA11y, "Duo");
            Step("Shizuku: Benachrichtigungen (für die Kopplung)", "pm grant " + ShizukuPkg + " android.permission.POST_NOTIFICATIONS");
            Step("Shizuku: darf sich nach einem Neustart selbst starten", "pm grant " + ShizukuPkg + " android.permission.WRITE_SECURE_SETTINGS");
            // The boot receiver is on unless "Start on boot" was switched off in Shizuku (ADB may not switch it back on).
            if (Shell("dumpsys package " + ShizukuPkg + " | grep -A30 disabledComponents").Output.Contains("BootCompleteReceiver"))
                Log("  ✗ Shizuku: Start beim Hochfahren ist aus – in Shizuku → Einstellungen „Beim Hochfahren starten“ einschalten.");
            else Log("  ✓ Shizuku: Start beim Hochfahren an");
            KeepAlive(ShizukuPkg, "Shizuku");
            Step("ADB-Freigaben verfallen nicht mehr nach 7 Tagen", "settings put global adb_allowed_connection_time 0");

            StartShizuku(true);
            if (!ShizukuRunning()) throw new Exception("Shizuku läuft nicht – Einrichtung abgebrochen (siehe oben).");

            Shell("input keyevent 224");
            Shell("wm dismiss-keyguard");
            bool duo = AutomateDuo();
            bool paired = PairShizuku();
            Shell("input keyevent 3");

            Log("  Ergebnis:");
            Log(duo ? "  ✓ Duo Fold Live ist eingerichtet, die Animation ist an."
                    : "  ✗ Duo Fold Live ist noch nicht fertig – Duo am Handy öffnen und den Rest von Hand antippen (siehe oben), oder Schritt 6 wiederholen.");
            Log(paired ? "  ✓ Shizuku startet nach jedem Neustart von selbst (sobald das Handy im erlaubten WLAN ist)."
                       : "  ✗ Shizuku-Autostart noch nicht eingerichtet – bis dahin nach einem Neustart Schritt 6 wiederholen.");
            Log("  DroidIsland erkennt Duo Fold Live und lässt dann nur noch die Island gleiten.");
            Log("  Tipp: Samsung legt selten genutzte Apps schlafen. Einstellungen → Akku → Hintergrundnutzungslimits → „Nie schlafende Apps“ → Shizuku und Duo Fold Live hinzufügen.");
            if (duo)
            {
                try { SetupDuoGuard(); }
                catch (Exception e) { Log("✗ Duo-Wächter: " + e.Message + " – Schritt 7 später wiederholen."); }
            }
            if (paired && Ui(() => DarkMessage.Show(this, "Shizuku ist gekoppelt und soll nach jedem Neustart von selbst starten.\n\n" +
                    "Jetzt einmal neu starten und prüfen, ob das klappt? Dauert etwa 2 Minuten – das Handy danach entsperren und das Kabel stecken lassen.",
                    "Neustart-Test", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes))
                TestAutostart();
        }

        void KeepAlive(string pkg, string name)
        {
            Step(name + ": Akku-Optimierung aus", "dumpsys deviceidle whitelist +" + pkg);
            Shell("cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow");
            Shell("am set-standby-bucket " + pkg + " active");
        }

        List<string> A11yServices()
        {
            string current = Shell("settings get secure enabled_accessibility_services").Output.Trim();
            return current == "null" || current.Length == 0 ? new List<string>() : current.Split(':').Where(x => x.Length > 0).ToList();
        }

        void EnableA11y(string component, string name)
        {
            var list = A11yServices();
            if (!list.Contains(component)) list.Add(component);
            Step(name + ": Bedienungshilfe einschalten", "settings put secure enabled_accessibility_services " + string.Join(":", list));
            Step("Bedienungshilfen aktiv", "settings put secure accessibility_enabled 1");
        }

        /// <summary>Turns an accessibility service off and on again, so Android binds it anew.</summary>
        void RebindA11y(string component)
        {
            var list = A11yServices().Where(x => x != component).ToList();
            if (list.Count > 0) Shell("settings put secure enabled_accessibility_services " + string.Join(":", list));
            else Shell("settings delete secure enabled_accessibility_services");
            Thread.Sleep(1200);
            list.Add(component);
            Shell("settings put secure enabled_accessibility_services " + string.Join(":", list));
            Shell("settings put secure accessibility_enabled 1");
        }

        static readonly string[] DuoPrivacyMarkers =
        {
            "Review accessibility use", "Accessibility use accepted", "Review screen processing", "Screen processing accepted",
            "Withdraw both consents & stop", "Back without enabling"
        };
        static readonly string[] DuoErrors = { "Setup failed", "Wallpaper setup timed out", "Could not start setup", "Wallpaper setup requires", "Setup helper disconnected" };
        static readonly Regex AcceptRx = new Regex("(?i)^accept$");
        static readonly Regex DeclineRx = new Regex("(?i)^decline$");
        // NEW_TASK | CLEAR_TASK: Duo decides afresh whether its setup is needed
        const string DuoLaunch = "am start -f 0x10008000 -n " + DuoPkg + "/.MainActivity";

        /// <summary>
        /// Goes through Duo Fold Live's own setup on the phone by tapping its (English) buttons: wizard, Samsung
        /// wallpapers, consent (the user decides here on the PC), animation on. True when the animation is on.
        /// </summary>
        bool AutomateDuo()
        {
            Log("  Duo Fold Live einrichten – DroidSetup tippt am Handy, bitte dort nichts bedienen …");
            Shell(DuoLaunch);
            var start = DateTime.Now;
            var relaunch = DateTime.Now.AddSeconds(8);
            var nextAuth = DateTime.MinValue;
            int applies = 0, toggles = 0, blocked = 0;
            bool unlockAsked = false, consentDone = false, a11yRebound = false, overlayFixed = false, shizukuRestarted = false, mainRechecked = false;
            var said = new HashSet<string>();
            ResetScroll();
            while ((DateTime.Now - start).TotalSeconds < 240)
            {
                Thread.Sleep(800);
                var ui = Screen();
                if (ui == null || ui.Count == 0) continue; // e.g. the spinner while the wallpapers are being applied
                if (!ui.Any(n => n.Pkg == DuoPkg))
                {
                    var allow = ui.Any(n => n.Pkg == ShizukuPkg) ? Node(ui, AllowAlwaysRx) : null;
                    if (allow != null) { Log("    Shizuku-Abfrage: „" + allow.Text + "“"); Tap(allow); continue; }
                    if (DateTime.Now < relaunch) continue;
                    if (!unlockAsked && (DateTime.Now - start).TotalSeconds > 12)
                    {
                        unlockAsked = true;
                        Ui(() => DarkMessage.Show(this, "Bitte das Handy entsperren und den Bildschirm anlassen.\nDroidSetup tippt sich danach selbst durch Duo Fold Live.",
                            "DroidSetup", MessageBoxButtons.OK, MessageBoxIcon.Information));
                    }
                    Shell("input keyevent 224");
                    Shell(DuoLaunch);
                    relaunch = DateTime.Now.AddSeconds(8);
                    continue;
                }
                relaunch = DateTime.Now.AddSeconds(8);
                foreach (var err in ui.Where(n => DuoErrors.Any(e => n.Text.StartsWith(e))))
                    if (said.Add(err.Text)) Log("    Duo meldet: " + err.Text);

                // Duo's consent dialogs ("… disclosure", buttons possibly in capitals): the user decides here on the PC.
                var title = ui.FirstOrDefault(n => n.Id.EndsWith("id/alertTitle"));
                UiNode accept = Node(ui, AcceptRx), decline = Node(ui, DeclineRx);
                if (title != null && title.Text.IndexOf("disclosure", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    accept = accept ?? ui.FirstOrDefault(n => n.Id == "android:id/button1");
                    decline = decline ?? ui.FirstOrDefault(n => n.Id == "android:id/button2");
                }
                else if (title != null && accept == null)
                {
                    // another Duo dialog (e.g. the Shizuku connection report): close it
                    Shell("input keyevent 4");
                    continue;
                }
                if (accept != null && decline != null)
                {
                    var msg = ui.FirstOrDefault(n => n.Id.EndsWith("id/message"));
                    string head = title != null ? title.Text : "Zustimmung";
                    bool yes = Ui(() => DarkMessage.Show(this, "Duo Fold Live bittet um deine Zustimmung („" + head + "“). Originaltext:\n\n" +
                        (msg != null ? msg.Text : "(siehe Handy)") + "\n\nZustimmen? Ohne Zustimmung bleibt die Animation aus.",
                        "Duo Fold Live – Zustimmung", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes);
                    Tap(yes ? accept : decline);
                    Log("    " + head + ": " + (yes ? "zugestimmt" : "abgelehnt"));
                    if (!yes) { Log("  ✗ Ohne Zustimmung schaltet Duo die Animation nicht ein."); return false; }
                    continue;
                }

                var finish = Node(ui, "Finish & enable animation");
                if (finish != null && finish.Enabled)
                {
                    Log("    Duo: „Finish & enable animation“");
                    Tap(finish); // Duo then opens its main screen, checked below
                    Thread.Sleep(1500);
                    continue;
                }

                // "Privacy & controls": both consents, then Done
                if (DuoPrivacyMarkers.Any(t => Node(ui, t) != null))
                {
                    var review = new[] { "Review accessibility use", "Review screen processing" }.Select(t => Node(ui, t)).FirstOrDefault(n => n != null && n.Enabled);
                    if (review != null) { Tap(review); continue; }
                    var done = Node(ui, "Done");
                    if (done != null) { consentDone = true; Tap(done); continue; }
                    ScrollStep(ui);
                    continue;
                }

                // Main screen: the setup was finished before
                if (Node(ui, "Make every fold feel fluid.") != null)
                {
                    if (!mainRechecked)
                    {
                        // After a fresh install Duo opens here first; started again it shows its setup if the
                        // required wallpapers were never applied (otherwise the main screen again).
                        mainRechecked = true;
                        Shell(DuoLaunch);
                        Thread.Sleep(2500);
                        continue;
                    }
                    var label = Node(ui, "Enable animation");
                    var sw = label != null ? RowSwitch(ui, label) : null;
                    bool on = sw != null ? sw.Checked : !ui.Any(n => n.Text.StartsWith("Off · "));
                    if (on) { Log("  ✓ Duo ist eingerichtet, die Animation ist an."); return true; }
                    if (sw == null || ++toggles > 4) { Log("  ✗ Duo: „Enable animation“ ließ sich nicht einschalten."); return false; }
                    Log("    Duo: „Enable animation“ einschalten");
                    Tap(sw);
                    Thread.Sleep(1200);
                    continue;
                }

                // Wizard, last page: Finish is still locked
                if (finish != null)
                {
                    if (Node(ui, "Enable Duo accessibility") != null && !a11yRebound)
                    {
                        a11yRebound = true;
                        Log("    Duo-Bedienungshilfe neu verbinden …");
                        RebindA11y(DuoA11y);
                        Thread.Sleep(2500);
                        continue;
                    }
                    if (Node(ui, "Allow display over other apps") != null && !overlayFixed)
                    {
                        overlayFixed = true;
                        Shell("appops set " + DuoPkg + " SYSTEM_ALERT_WINDOW allow");
                        continue;
                    }
                    if (!consentDone)
                    {
                        var privacy = Node(ui, "Review privacy & consent");
                        if (privacy != null) Tap(privacy);
                        else Swipe(ui, false);
                        continue;
                    }
                    if (++blocked > 15)
                    {
                        var missing = new List<string>();
                        if (Node(ui, "Enable Duo accessibility") != null) missing.Add("Bedienungshilfe (Einstellungen → Bedienungshilfen → Installierte Apps → Duo Fold Live)");
                        if (Node(ui, "Allow display over other apps") != null) missing.Add("Über anderen Apps anzeigen");
                        Log("  ✗ Duo: „Finish & enable animation“ bleibt gesperrt" + (missing.Count > 0 ? " – fehlt: " + string.Join(", ", missing) : "") + ".");
                        return false;
                    }
                    continue;
                }

                var next = Node(ui, "Continue");
                if (next != null && next.Enabled) { Tap(next); continue; }
                var apply = Node(ui, "Apply required wallpapers") ?? Node(ui, "Retry wallpaper setup");
                if (apply != null && apply.Enabled)
                {
                    if (++applies > 3) { Log("  ✗ Duo: Die Hintergründe ließen sich nicht setzen (3 Versuche)."); return false; }
                    Log("    Duo setzt Samsungs Fold-Hintergrund innen und außen …");
                    Tap(apply);
                    Thread.Sleep(4000);
                    continue;
                }
                var toConnection = Node(ui, "Continue to connection");
                if (toConnection != null && toConnection.Enabled) { Tap(toConnection); continue; }
                if (Node(ui, "Shizuku connected · authorization needed") != null && DateTime.Now > nextAuth)
                {
                    var auth = Node(ui, "Authorize / check connection");
                    if (auth != null) { nextAuth = DateTime.Now.AddSeconds(15); Tap(auth); continue; }
                }
                if (Node(ui, "Duo has not received a Shizuku connection") != null && !shizukuRestarted)
                {
                    shizukuRestarted = true;
                    Log("    Duo hat keine Verbindung zu Shizuku – starte Shizuku neu …");
                    StartShizuku(true);
                    continue;
                }
                ScrollStep(ui);
            }
            Log("  ✗ Duo: Einrichtung nicht in 4 Minuten fertig geworden.");
            return false;
        }

        static readonly Regex WirelessRx = new Regex("(?i)^(wireless[ -]?debugging|kabelloses debugging|drahtloses debugging|debugging über (wlan|wi-?fi)|(wlan|wi-?fi)-debugging)$");
        static readonly Regex PairCodeRx = new Regex("(?i)(kopplungscode|pairing[ -]?code)");
        static readonly Regex PairButtonRx = new Regex("(?i)^(kopplung|pairing)$");
        static readonly Regex EnterCodeRx = new Regex("(?i)^(enter pairing code|pairing-code eingeben|kopplungscode eingeben)$");
        static readonly Regex AllowRx = new Regex("(?i)^(allow|zulassen|erlauben)$");
        static readonly Regex AllowAlwaysRx = new Regex("(?i)^(allow all the time|immer zulassen|immer erlauben)$");
        static readonly Regex SixDigits = new Regex("^\\d{6}$");

        /// <summary>
        /// Shizuku's own autostart (Shizuku 13.6+, Android 13+): after a reboot it switches Wireless debugging on and
        /// connects to it with its key – for that the key has to be paired once and the Wi-Fi has to be trusted.
        /// Pairs by tapping through Settings and Shizuku's notification. True when Shizuku is paired.
        /// </summary>
        bool PairShizuku()
        {
            Log("  Shizuku-Autostart (über „Kabelloses Debugging“):");
            string wifi = Shell("cmd wifi status").Output;
            if (wifi.Contains("Wifi is disabled") || (wifi.Contains("Wifi is enabled") && !wifi.Contains("connected to")))
            {
                Log("    ✗ Das Handy ist mit keinem WLAN verbunden – der Autostart braucht WLAN. Im WLAN Schritt 6 wiederholen.");
                return false;
            }
            if (!TrustWifiForDebugging()) return PairManually("Kabelloses Debugging ließ sich nicht einschalten.");

            // Opening Shizuku while its server runs as shell also stores "ADB" as start method, which the autostart needs.
            OpenShizuku();
            Thread.Sleep(2500);
            if (!OpenWirelessDebugging()) return PairManually("Seite „Kabelloses Debugging“ nicht gefunden.");
            var page = Screen();
            if (page != null && page.Any(n => n.Text.Equals("shizuku", StringComparison.OrdinalIgnoreCase)))
            {
                Log("    ✓ Shizuku ist schon gekoppelt");
                Shell("input keyevent 3");
                return true;
            }

            // Shizuku → "Kopplung" starts its pairing service: a notification that takes the code.
            OpenShizuku();
            var pairButton = WaitNode(PairButtonRx, ShizukuPkg, 15, true);
            if (pairButton == null) return PairManually("Knopf „Kopplung“ in Shizuku nicht gefunden.");
            Tap(pairButton);
            Thread.Sleep(2000);
            if (!OpenWirelessDebugging()) return PairManually("Seite „Kabelloses Debugging“ nicht gefunden.");
            var withCode = WaitNode(PairCodeRx, null, 8, true);
            if (withCode == null) return PairManually("„Gerät mit Kopplungscode koppeln“ nicht gefunden.");
            Tap(withCode);
            string code = null;
            for (int i = 0; i < 10 && code == null; i++)
            {
                Thread.Sleep(800);
                var dialog = Screen();
                if (dialog == null) continue;
                var c = dialog.FirstOrDefault(n => n.Id.EndsWith("pairing_code") && SixDigits.IsMatch(n.Text)) ?? dialog.FirstOrDefault(n => SixDigits.IsMatch(n.Text));
                if (c != null) code = c.Text;
            }
            if (code == null) return PairManually("Kein Kopplungscode zu sehen.");
            Log("    Kopplungscode " + code + " → Shizuku-Benachrichtigung");

            // The pairing dialog has to stay open: enter the code in the notification shade above it.
            Shell("cmd statusbar expand-notifications");
            UiNode enter = null;
            var until = DateTime.Now.AddSeconds(25);
            while (enter == null && DateTime.Now < until)
            {
                Thread.Sleep(1000);
                var shade = Screen();
                if (shade == null) continue;
                enter = Node(shade, EnterCodeRx);
                if (enter != null) break;
                var found = shade.FirstOrDefault(n => n.Text == "Pairing service found" || n.Text == "Kopplungsdienst gefunden");
                if (found != null) Shell("input swipe " + found.CX + " " + found.CY + " " + found.CX + " " + (found.CY + 400) + " 300"); // expand it
            }
            if (enter == null) return PairManually("Die Shizuku-Benachrichtigung „Enter pairing code“ erschien nicht.");
            Tap(enter);
            Thread.Sleep(1000);
            Shell("input text " + code);
            Thread.Sleep(600);
            var input = Screen();
            var send = input == null ? null : input.FirstOrDefault(n => Regex.IsMatch(n.Desc, "(?i)^(send|senden)$"));
            if (send != null) Tap(send);
            else Shell("input keyevent 66");

            int result = 0; // 1 paired, -1 failed
            for (int i = 0; i < 20 && result == 0; i++)
            {
                Thread.Sleep(1000);
                string titles = Shell("dumpsys notification --noredact | grep android.title").Output;
                if (titles.Contains("Erfolgreich gekoppelt") || titles.Contains("Pairing successful")) result = 1;
                else if (titles.Contains("Koppeln fehlgeschlagen") || titles.Contains("Pairing failed")) result = -1;
            }
            Shell("cmd statusbar collapse");
            Shell("input keyevent 4");
            Shell("input keyevent 3");
            if (result == 1) { Log("    ✓ Shizuku ist gekoppelt"); return true; }
            return PairManually(result < 0 ? "Shizuku meldet „Koppeln fehlgeschlagen“." : "Keine Rückmeldung von Shizuku.");
        }

        void OpenShizuku()
        {
            string activity = Shell("cmd package resolve-activity --brief -c android.intent.category.LAUNCHER " + ShizukuPkg).Output
                .Split('\n').Select(x => x.Trim()).LastOrDefault(x => x.StartsWith(ShizukuPkg + "/"));
            if (activity != null) Shell("am start -n " + activity);
            else Shell("monkey -p " + ShizukuPkg + " -c android.intent.category.LAUNCHER 1");
        }

        bool PairManually(string reason)
        {
            Shell("cmd statusbar collapse");
            Log("    ✗ Automatische Kopplung nicht geschafft: " + reason);
            Log("    Einmalig von Hand (1 Minute): Shizuku öffnen → „Kopplung“ → Einstellungen → Entwickleroptionen → „Kabelloses Debugging“ (auf den Text tippen) →");
            Log("    „Gerät mit Kopplungscode koppeln“ → den 6-stelligen Code in der Shizuku-Benachrichtigung („Enter pairing code“) eingeben.");
            Log("    Danach Schritt 6 noch einmal – DroidSetup erkennt die Kopplung und richtet den Rest ein.");
            return false;
        }

        /// <summary>
        /// Turns on Wireless debugging so that Android asks to trust this Wi-Fi, and ticks "Always allow on this
        /// network": only on trusted networks may Shizuku switch Wireless debugging on by itself after a reboot.
        /// </summary>
        bool TrustWifiForDebugging()
        {
            bool viaWifi = serial != null && serial.Contains(":"); // connected over Wi-Fi: do not cut our own connection
            if (!viaWifi) { Shell("settings put global adb_wifi_enabled 0"); Thread.Sleep(1500); }
            Shell("settings put global adb_wifi_enabled 1");
            bool confirmed = false;
            for (int i = 0; i < 8; i++)
            {
                Thread.Sleep(1200);
                var ui = Screen();
                if (ui != null)
                {
                    var box = ui.FirstOrDefault(n => n.Cls.EndsWith("CheckBox"));
                    var ok = ui.FirstOrDefault(n => n.Id == "android:id/button1") ?? Node(ui, AllowRx);
                    if (ok != null && (box != null || Node(ui, AllowRx) != null))
                    {
                        if (box != null && !box.Checked) Tap(box);
                        Tap(ok);
                        confirmed = true;
                        Log("    ✓ Dieses WLAN ist jetzt dauerhaft für kabelloses Debugging erlaubt");
                        continue;
                    }
                }
                if (i >= 2 && Shell("settings get global adb_wifi_enabled").Output.Trim() == "1")
                {
                    Log("    ✓ Kabelloses Debugging ist an" + (confirmed ? "" : " (ohne Nachfrage – dieses WLAN war schon erlaubt)"));
                    return true;
                }
            }
            Log("    ✗ Kabelloses Debugging ist aus.");
            return false;
        }

        /// <summary>Developer options → Wireless debugging (the page with "Pair device with pairing code").</summary>
        bool OpenWirelessDebugging()
        {
            Shell("settings put global development_settings_enabled 1"); // on anyway with USB debugging
            Shell("am start -f 0x10008000 -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS --es :settings:fragment_args_key toggle_adb_wireless");
            var item = WaitNode(WirelessRx, null, 15, true);
            if (item == null)
            {
                // fallback: the "Developer options" button in Shizuku's pairing guide opens the same page
                OpenShizuku();
                var dev = WaitNode(new Regex("(?i)^(developer options|entwickleroptionen)$"), ShizukuPkg, 6, true);
                if (dev != null) { Tap(dev); item = WaitNode(WirelessRx, null, 12, true); }
            }
            if (item == null) return false;
            Tap(item); // the title opens the page; only the switch on the right would just toggle it
            return WaitNode(PairCodeRx, null, 8, false) != null;
        }

        /// <summary>Reboots the phone and checks that Shizuku comes back by itself.</summary>
        void TestAutostart()
        {
            Log("» Neustart-Test");
            adb.Run(S() + "reboot", 30000);
            Thread.Sleep(10000);
            adb.Run(S() + "wait-for-device", 240000);
            for (int i = 0; i < 60 && Shell("getprop sys.boot_completed").Output.Trim() != "1"; i++) Thread.Sleep(2000);
            Log("  Handy ist hochgefahren – bitte entsperren, WLAN muss an sein. Warte auf Shizuku (bis 3 Minuten) …");
            bool up = false;
            for (int i = 0; i < 60 && !up; i++) { Thread.Sleep(3000); up = ShizukuRunning(); }
            if (up)
            {
                Log("  ✓ Shizuku ist nach dem Neustart von selbst gestartet – die Verbindung steht ab jetzt auch nach Neustarts.");
                if (GuardInstalled())
                {
                    bool guard = false;
                    for (int i = 0; i < 30 && !guard; i++) { Thread.Sleep(2000); guard = GuardRunning(); }
                    Log(guard ? "  ✓ Der Duo-Wächter ist nach dem Neustart von selbst gestartet (Termux:Boot)."
                              : "  ✗ Der Duo-Wächter läuft nach dem Neustart nicht – Termux:Boot einmal öffnen und Schritt 7 wiederholen.");
                }
                return;
            }
            Log("  ✗ Shizuku ist nach dem Neustart nicht von selbst gestartet. Mögliche Gründe: Handy beim Hochfahren nicht im (erlaubten) WLAN,");
            Log("    Samsung hat Shizuku schlafen gelegt (Akku → Hintergrundnutzungslimits → „Nie schlafende Apps“), oder die Kopplung fehlt.");
            StartShizuku(false);
        }

        // ---------------------------------------------------------------- taps on the phone (uiautomator)

        class UiNode
        {
            public string Text = "", Id = "", Cls = "", Pkg = "", Desc = "";
            public bool Checkable, Checked, Clickable, Enabled = true;
            public int X1, Y1, X2, Y2;
            public int CX { get { return (X1 + X2) / 2; } }
            public int CY { get { return (Y1 + Y2) / 2; } }
        }

        static readonly Regex NodeRx = new Regex("<node\\b([^>]*?)(/?)>|</node>");
        static readonly Regex AttrRx = new Regex("([\\w:-]+)=\"([^\"]*)\"");
        static readonly Regex BoundsRx = new Regex("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

        /// <summary>What is on the phone's screen now; null while it does not settle (running animations).</summary>
        List<UiNode> Screen()
        {
            string xml = adb.Run(S() + "exec-out uiautomator dump /dev/tty", 30000).Output ?? "";
            if (!xml.Contains("<hierarchy") && !xml.Contains("idle state"))
                xml = adb.Run(S() + "shell \"uiautomator dump /sdcard/droidsetup-ui.xml >/dev/null && cat /sdcard/droidsetup-ui.xml\"", 30000).Output ?? "";
            if (!xml.Contains("<hierarchy")) return null;
            var list = new List<UiNode>();
            var open = new Stack<UiNode>(); // ancestors of the current node, nearest first
            foreach (Match m in NodeRx.Matches(xml))
            {
                if (m.Value == "</node>") { if (open.Count > 0) open.Pop(); continue; }
                var n = new UiNode();
                foreach (Match a in AttrRx.Matches(m.Groups[1].Value))
                {
                    string v = WebUtility.HtmlDecode(a.Groups[2].Value);
                    switch (a.Groups[1].Value)
                    {
                        case "text": n.Text = v.Trim(); break;
                        case "resource-id": n.Id = v; break;
                        case "class": n.Cls = v; break;
                        case "package": n.Pkg = v; break;
                        case "content-desc": n.Desc = v.Trim(); break;
                        case "checkable": n.Checkable = v == "true"; break;
                        case "checked": n.Checked = v == "true"; break;
                        case "clickable": n.Clickable = v == "true"; break;
                        case "enabled": n.Enabled = v == "true"; break;
                        case "bounds":
                            var b = BoundsRx.Match(v);
                            if (b.Success)
                            {
                                n.X1 = int.Parse(b.Groups[1].Value); n.Y1 = int.Parse(b.Groups[2].Value);
                                n.X2 = int.Parse(b.Groups[3].Value); n.Y2 = int.Parse(b.Groups[4].Value);
                            }
                            break;
                    }
                }
                // Compose shows a button as a clickable box with the text inside: the box says whether it can be used.
                var owner = n.Clickable ? null : open.FirstOrDefault(p => p.Clickable);
                if (owner != null) n.Enabled = n.Enabled && owner.Enabled;
                list.Add(n);
                if (m.Groups[2].Value != "/") open.Push(n);
            }
            // "… isn't responding": wait for the app instead of tapping into the dialog
            var anr = list.FirstOrDefault(n => n.Id == "android:id/aerr_wait");
            if (anr != null)
            {
                Log("    (Android meldet „reagiert nicht“ – tippe „Warten“)");
                Tap(anr);
                return null;
            }
            return list;
        }

        /// <summary>The switch in the same row as a label (Compose puts it next to the text, not around it).</summary>
        static UiNode RowSwitch(List<UiNode> ui, UiNode label)
        {
            return ui.FirstOrDefault(n => n.Checkable && n.Clickable && n.Y1 <= label.CY && n.Y2 >= label.CY && n.X1 >= label.X1);
        }

        static UiNode Node(List<UiNode> ui, string text)
        {
            return ui.FirstOrDefault(n => n.Text == text) ?? ui.FirstOrDefault(n => n.Desc == text);
        }

        static UiNode Node(List<UiNode> ui, Regex rx)
        {
            return ui.FirstOrDefault(n => n.Text.Length > 0 && n.Text.Length < 60 && rx.IsMatch(n.Text))
                ?? ui.FirstOrDefault(n => n.Desc.Length > 0 && n.Desc.Length < 60 && rx.IsMatch(n.Desc));
        }

        void Tap(UiNode n)
        {
            Shell("input tap " + n.CX + " " + n.CY);
            Thread.Sleep(900);
        }

        /// <summary>Waits for a text on the screen (optionally only from one app), scrolling if asked.</summary>
        UiNode WaitNode(Regex rx, string pkg, int seconds, bool scroll)
        {
            var end = DateTime.Now.AddSeconds(seconds);
            ResetScroll();
            while (DateTime.Now < end)
            {
                var ui = Screen();
                if (ui != null && ui.Count > 0)
                {
                    var n = Node(pkg == null ? ui : ui.Where(x => x.Pkg == pkg).ToList(), rx);
                    if (n != null) return n;
                    if (scroll) ScrollStep(ui);
                }
                Thread.Sleep(700);
            }
            return null;
        }

        string scrollSig;
        bool scrollDown = true;

        void ResetScroll() { scrollSig = null; scrollDown = true; }

        /// <summary>Scrolls one step; when the screen no longer changes (end of the page) the direction turns.</summary>
        void ScrollStep(List<UiNode> ui)
        {
            string sig = string.Join("|", ui.Select(n => n.Text + n.Desc));
            if (sig == scrollSig) scrollDown = !scrollDown;
            scrollSig = sig;
            Swipe(ui, scrollDown);
        }

        void Swipe(List<UiNode> ui, bool down)
        {
            int w = Math.Max(2, ui.Max(n => n.X2)), h = Math.Max(4, ui.Max(n => n.Y2));
            int x = w / 2, low = h * 3 / 4, high = h / 4;
            Shell("input swipe " + x + " " + (down ? low : high) + " " + x + " " + (down ? high : low) + " 400");
            Thread.Sleep(700);
        }

        bool ShizukuRunning()
        {
            return Shell("ps -A -o NAME").Output.Contains("shizuku_server");
        }

        void StartShizuku(bool restart)
        {
            if (restart && ShizukuRunning())
            {
                Log("  Starte Shizuku neu (damit es die Freigabe für Duo übernimmt) …");
                Shell("for p in $(pidof shizuku_server); do kill $p; done");
                for (int i = 0; i < 10 && ShizukuRunning(); i++) Thread.Sleep(500);
            }
            else Log("  Starte Shizuku …");
            // Shizuku 13+: start the bundled starter library; older versions: start.sh on the storage.
            var r = adb.Run(S() + "shell sh -c 'd=$(dirname $(pm path " + ShizukuPkg + " | head -n1 | cut -d: -f2)); " +
                "for f in $d/lib/*/libshizuku.so; do if [ -x $f ]; then $f; exit $?; fi; done; " +
                "sh /storage/emulated/0/Android/data/" + ShizukuPkg + "/start.sh'", 60000);
            Thread.Sleep(1500);
            bool running = Shell("ps -A -o NAME").Output.Contains("shizuku_server");
            if (running) Log("  ✓ Shizuku läuft");
            else
            {
                Log("  ✗ Shizuku läuft nicht. Ausgabe:");
                foreach (var line in r.Output.Split('\n').Select(x => x.TrimEnd()).Where(x => x.Length > 0).Reverse().Take(6).Reverse())
                    Log("    " + line);
                Log("    Von Hand: Shizuku-App öffnen → „Über Drahtlos-Debugging starten“ oder den dort gezeigten adb-Befehl im Terminal-Tab ausführen.");
            }
        }

        /// <summary>Types text into the app in the foreground (Termux) and presses Enter.</summary>
        void TypeLine(string text)
        {
            if (text.Contains("'") || text.Contains("\"")) throw new ArgumentException("Keine Anführungszeichen im getippten Text");
            foreach (var chunk in Chunks(text.Replace(" ", "%s"), 60))
                Shell("input text '" + chunk + "'");
            Shell("input keyevent 66");
        }

        static IEnumerable<string> Chunks(string s, int size)
        {
            for (int i = 0; i < s.Length; i += size)
            {
                // Never split a %s escape.
                int len = Math.Min(size, s.Length - i);
                if (i + len < s.Length && s[i + len - 1] == '%') len--;
                yield return s.Substring(i, len);
                i -= size - len;
            }
        }

        const string TermuxHome = "/data/data/com.termux/files/home";
        const string TermuxPrefix = "/data/data/com.termux/files/usr";

        /// <summary>Runs a bash command as the Termux app (run-as works with the debug builds from GitHub).</summary>
        AdbResult TermuxRun(string bash, int timeoutMs = 120000)
        {
            if (bash.Contains("'") || bash.Contains("\"")) throw new ArgumentException("Keine Anführungszeichen im Termux-Befehl");
            string env = "env -i HOME=" + TermuxHome + " PREFIX=" + TermuxPrefix + " PATH=" + TermuxPrefix + "/bin TMPDIR=" + TermuxPrefix +
                         "/tmp LANG=en_US.UTF-8 TERM=dumb DEBIAN_FRONTEND=noninteractive";
            return adb.Run(S() + "shell run-as " + TermuxPkg + " " + env + " " + TermuxPrefix + "/bin/bash -c '" + bash + "'", timeoutMs);
        }

        /// <summary>Grants DroidAgent the Termux permission and checks that it really is granted.</summary>
        bool GrantTermuxPermission()
        {
            Shell("pm grant " + AgentPkg + " com.termux.permission.RUN_COMMAND");
            bool ok = Shell("dumpsys package " + AgentPkg + " | grep com.termux.permission.RUN_COMMAND").Output.Contains("granted=true");
            if (ok) { Log("  ✓ DroidAgent darf Termux steuern"); return true; }
            int build = InstalledBuild(AgentPkg);
            Log("  ✗ DroidAgent darf Termux noch nicht steuern" + (build > 0 && build < 22
                ? " – DroidAgent 1.0." + build + " ist zu alt (Termux-Unterstützung ab 1.0.22). Erst aktualisieren („Nach Updates suchen“), dann Schritt 4 wiederholen."
                : " – Termux muss vor DroidAgent installiert sein. DroidAgent neu installieren oder in DroidAgent → Einstellungen → Termux & ADB „Termux-Zugriff erlauben“."));
            return false;
        }

        void SetupTermux()
        {
            NeedDevice();
            Log("» Termux + ADB für DroidAgent");
            EnsureTermuxInstalled();
            if (Installed(AgentPkg)) GrantTermuxPermission();
            else Log("  – DroidAgent nicht installiert");
            if (!TermuxRunAs())
            {
                SetupTermuxByTyping();
                return;
            }

            var props = TermuxRun("mkdir -p ~/.termux && (grep -q ^allow-external-apps ~/.termux/termux.properties 2>/dev/null || echo allow-external-apps=true >> ~/.termux/termux.properties) && grep allow-external-apps ~/.termux/termux.properties");
            Log((props.Output.Contains("allow-external-apps=true") ? "  ✓ " : "  ✗ ") + "Termux erlaubt Befehle von DroidAgent" + (props.Ok ? "" : " – " + FirstLine(props.Output)));

            if (!TermuxPackage("adb version", "android-tools", "adb")) return;
            if (TermuxAdb()) Log("  Fertig. In DroidAgent → Einstellungen → Termux & ADB „Verbindung testen“.");
            Log("  Hinweis: Nach einem Neustart des Handys ist Port 5555 wieder zu – dann hier Schritt 4 erneut ausführen.");
            // Switching to port 5555 restarts adbd, which also ends a guard that was started through it.
            if (GuardInstalled() && !GuardRunning()) StartGuard();
        }

        void EnsureTermuxInstalled()
        {
            if (Installed(TermuxPkg)) return;
            Install("Termux");
            if (!Installed(TermuxPkg)) throw new Exception("Termux konnte nicht installiert werden.");
        }

        /// <summary>Opens Termux and waits for its first-run setup. False for builds without run-as (F-Droid / Play).</summary>
        bool TermuxRunAs()
        {
            Step("Termux: Akku-Optimierung aus", "dumpsys deviceidle whitelist +" + TermuxPkg);
            Log("  Starte Termux …");
            Shell("input keyevent 224"); // wake up
            Shell("am start -n com.termux/.app.TermuxActivity");
            if (!Shell("run-as " + TermuxPkg + " id").Output.Contains("uid=")) return false;
            Log("  Warte, bis Termux die Ersteinrichtung abgeschlossen hat …");
            bool ready = false;
            for (int i = 0; i < 120 && !ready; i++)
            {
                ready = Shell("run-as " + TermuxPkg + " ls " + TermuxPrefix + "/bin/apt").Ok;
                if (!ready) Thread.Sleep(1000);
            }
            if (!ready) throw new Exception("Termux hat die Ersteinrichtung nicht abgeschlossen. Termux am Handy öffnen, warten bis die Eingabezeile erscheint, dann den Schritt wiederholen.");
            return true;
        }

        /// <summary>
        /// Installs a Termux package unless its program already runs ([check], e.g. "adb version"). Termux is brought up to
        /// date first: new packages need the current libraries (a fresh Termux with old ones gets "CANNOT LINK EXECUTABLE").
        /// </summary>
        bool TermuxPackage(string check, string package, string what)
        {
            if (!TermuxRun(check + " >/dev/null 2>&1").Ok)
            {
                Log("  Installiere " + what + " in Termux (" + package + ", vorher Termux aktualisieren – dauert 1–5 Minuten) …");
                const string opt = " -y -q -o Dpkg::Options::=--force-confnew ";
                var inst = TermuxRun("apt-get update -q && apt-get" + opt + "upgrade && apt-get" + opt + "install " + package, 1200000);
                if (!TermuxRun(check + " >/dev/null 2>&1").Ok)
                {
                    Log("  ✗ Installation fehlgeschlagen:");
                    Log(string.Join("\n", inst.Output.Split('\n').Reverse().Take(12).Reverse()));
                    Log("    Von Hand in Termux: pkg install -y " + package);
                    return false;
                }
            }
            Log("  ✓ " + what + " ist in Termux installiert");
            return true;
        }

        static readonly Regex AdbDeviceRx = new Regex("(?m)^127\\.0\\.0\\.1:5555\\s+device");

        bool TermuxAdbConnected()
        {
            return AdbDeviceRx.IsMatch(TermuxRun("adb connect 127.0.0.1:5555 >/dev/null 2>&1; adb devices", 20000).Output);
        }

        bool Port5555Open()
        {
            // 5555 = 0x15B3, state 0A = listening
            return Shell("cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | grep -i ':15B3 .* 0A '").Output.Trim().Length > 0;
        }

        /// <summary>Termux's adb connects to the phone itself (port 5555, open until the next reboot).</summary>
        bool TermuxAdb()
        {
            if (TermuxAdbConnected())
            {
                Log("  ✓ Termux ist schon mit ADB verbunden (Port 5555)");
                return true;
            }
            if (!Port5555Open())
            {
                Log("  Schalte ADB über TCP (Port 5555) ein …");
                LogResult(adb.Run(S() + "tcpip 5555", 30000));
                Thread.Sleep(3000);
                adb.Run(S() + "wait-for-device", 30000);
            }

            Log("  Termux verbindet sich mit dem Handy – jetzt am Handy bei „USB-Debugging zulassen?“");
            Log("  „Immer zulassen“ ankreuzen und „Zulassen“ tippen.");
            // From inside the Termux app, like the guard later: its adb server then has the app's rights.
            TermuxAppStart("adb-verbinden", "adb kill-server\nadb start-server\nfor i in $(seq 1 45); do\n" +
                "  adb connect 127.0.0.1:5555\n  adb devices | grep -q '^127.0.0.1:5555[[:space:]]*device' && break\n  sleep 2\ndone\n" +
                "adb devices\nadb -s 127.0.0.1:5555 shell id -un");
            string o = TermuxAppWait("adb-verbinden", 120, null);
            bool connected = o != null && AdbDeviceRx.IsMatch(o);
            if (o == null && !TermuxAppStarted("adb-verbinden"))
            {
                Log("  (Eintippen in Termux hat nicht geklappt – verbinde direkt)");
                for (int i = 0; i < 45 && !connected; i++)
                {
                    connected = TermuxAdbConnected();
                    if (!connected) Thread.Sleep(2000);
                }
            }
            if (connected) Log("  ✓ Termux hat ADB-Rechte (Port 5555)");
            else
            {
                Log("  ✗ Termux ist nicht mit ADB verbunden. Wurde die Abfrage am Handy bestätigt? Den Schritt einfach wiederholen.");
                if (o != null) Log("    " + string.Join("\n    ", o.Split('\n').Select(x => x.TrimEnd()).Where(x => x.Length > 0).Reverse().Take(4).Reverse()));
            }
            Shell("input keyevent 3");
            return connected;
        }

        // ---------------------------------------------------------------- commands inside the Termux app

        const string Helpers = TermuxHome + "/.droidsetup";

        /// <summary>
        /// Starts a script inside the Termux app by typing its path into Termux's terminal. Processes there have all
        /// rights of the app (network, Shizuku's permission dialog, signals to the guard), which run-as does not always
        /// give. Output goes to ~/.droidsetup/name.out; see <see cref="TermuxAppWait"/>.
        /// </summary>
        void TermuxAppStart(string name, string body)
        {
            string path = Helpers + "/" + name;
            PushToTermux("#!/data/data/com.termux/files/usr/bin/sh\n# von DroidSetup – läuft in der Termux-App\n(\n" + body + "\n) > " +
                path + ".out 2>&1\ntouch " + path + ".done\n", ".droidsetup/" + name, "700", true);
            TermuxRun("rm -f " + path + ".out " + path + ".done");
            Shell("input keyevent 224");
            Shell("wm dismiss-keyguard");
            Shell("am start -n com.termux/.app.TermuxActivity");
            Thread.Sleep(2000);
            TypeLine(path); // only letters, / . - : the virtual keyboard map types them reliably (unlike ~)
        }

        /// <summary>Output of a script from <see cref="TermuxAppStart"/>; null if it did not finish in time.</summary>
        string TermuxAppWait(string name, int seconds, Action tick)
        {
            string path = Helpers + "/" + name;
            var end = DateTime.Now.AddSeconds(seconds);
            while (DateTime.Now < end)
            {
                if (TermuxRun("test -f " + path + ".done").Ok) return TermuxRun("cat " + path + ".out").Output;
                if (tick != null) tick();
                Thread.Sleep(1000);
                // Typing did not reach Termux (e.g. locked phone): no need to wait the whole time.
                if (DateTime.Now > end.AddSeconds(-seconds + 15) && !TermuxAppStarted(name)) return null;
            }
            return null;
        }

        bool TermuxAppStarted(string name)
        {
            return TermuxRun("test -f " + Helpers + "/" + name + ".out").Ok;
        }

        // ---------------------------------------------------------------- Duo-Wächter (step 7)

        /// <summary>
        /// The guard for Duo Fold Live in Termux: ~/duo-guard.sh (embedded from termux/duo-guard.sh), started by Termux:Boot
        /// after every boot. Every minute it repairs Shizuku, Duo's accessibility service (also after a crash), "stay
        /// awake on fold" and Duo's battery exemption – with ADB (port 5555) or, after a reboot, with Shizuku (rish).
        /// </summary>
        void SetupDuoGuard()
        {
            NeedDevice();
            Log("» Duo-Wächter in Termux");
            if (!Installed(DuoPkg)) throw new Exception("Duo Fold Live ist nicht installiert – erst Schritt 6.");
            EnsureTermuxInstalled();
            if (!TermuxRunAs())
                throw new Exception("Der Wächter braucht Termux von GitHub (die Version, die DroidSetup installiert). Termux deinstallieren und über Schritt 1 neu installieren.");
            if (!TermuxPackage("adb version", "android-tools", "adb") || !TermuxPackage("tmux -V", "tmux", "tmux")) return;

            if (!Installed(BootPkg)) Install("Termux:Boot");
            if (Installed(BootPkg))
            {
                // Termux:Boot runs ~/.termux/boot/* after every boot, once it was opened a single time.
                Shell("monkey -p " + BootPkg + " -c android.intent.category.LAUNCHER 1");
                Thread.Sleep(2500);
                KeepAlive(BootPkg, "Termux:Boot");
            }
            else Log("  ✗ Termux:Boot fehlt – der Wächter startet dann nach einem Neustart nicht von selbst.");

            Log("  Einstellungen:");
            KeepAlive(TermuxPkg, "Termux");
            KeepAlive(DuoPkg, "Duo");
            Step("Beim Zuklappen bleiben Apps wach", "settings put system fold_lock_behavior_setting stay_awake_on_fold_key");
            Step("Duo: „Eingeschränkte Einstellungen“ freigeben", "appops set " + DuoPkg + " ACCESS_RESTRICTED_SETTINGS allow");
            EnableA11y(DuoA11y, "Duo");

            Log("  Rechte für den Wächter:");
            TermuxAdb();
            bool viaShizuku = false;
            if (ShizukuRunning()) viaShizuku = SetupRish();
            else Log("  – Shizuku läuft nicht (Schritt 6 richtet es ein) – nach einem Neustart hat der Wächter dann keine Rechte.");

            Log("  Skripte:");
            PushToTermux(Resource("duo-guard.sh"), "duo-guard.sh", "700");
            PushToTermux(Resource("start-duo-guard"), ".termux/boot/start-duo-guard", "700");
            bool running = StartGuard();
            Thread.Sleep(4000);
            foreach (var line in TermuxRun("tail -n 5 ~/duo-guard.log 2>/dev/null").Output.Split('\n').Select(x => x.TrimEnd()).Where(x => x.Length > 0))
                Log("    " + line);

            Log("  Ergebnis:");
            Log(running ? "  ✓ Der Duo-Wächter läuft und startet nach jedem Hochfahren von selbst (Termux:Boot)."
                        : "  ✗ Der Duo-Wächter läuft nicht – in Termux ~/.termux/boot/start-duo-guard eingeben oder Schritt 7 wiederholen.");
            Log(viaShizuku ? "  ✓ Nach einem Neustart arbeitet er über Shizuku weiter – ohne PC."
                           : "  ✗ Ohne Shizuku-Freigabe für Termux braucht er nach jedem Neustart ADB (Schritt 4 oder 7 am PC).");
            Log("  In Termux: pausieren touch ~/.duo-guard-off · fortsetzen rm ~/.duo-guard-off · Log ~/duo-guard.log · live tmux attach -t duo-guard");
        }

        bool GuardInstalled()
        {
            return Shell("run-as " + TermuxPkg + " ls " + TermuxHome + "/duo-guard.sh").Ok;
        }

        long TermuxNumber(string cmd)
        {
            long n;
            return long.TryParse(TermuxRun(cmd, 20000).Output.Trim(), out n) ? n : 0;
        }

        /// <summary>
        /// The guard writes the time into ~/.duo-guard.alive every round (a minute). A signal check (kill -0) would not
        /// work: run-as may not signal processes the Termux app started.
        /// </summary>
        bool GuardRunning()
        {
            long beat = TermuxNumber("cat ~/.duo-guard.alive 2>/dev/null");
            return beat > 0 && TermuxNumber("date +%s") - beat < 150;
        }

        bool GuardStartedSince(long since, int seconds)
        {
            for (int i = 0; i < seconds; i++)
            {
                Thread.Sleep(1000);
                if (TermuxNumber("cat ~/.duo-guard.alive 2>/dev/null") >= since) return true;
            }
            return false;
        }

        /// <summary>
        /// Starts the guard inside the Termux app (its start script typed into the terminal), so it has the app's rights
        /// and keeps running when adbd restarts; if typing does not work (locked phone) it starts through run-as instead.
        /// A guard that already runs hands over to the new one by itself.
        /// </summary>
        bool StartGuard()
        {
            long since = TermuxNumber("date +%s");
            Shell("input keyevent 224");
            Shell("wm dismiss-keyguard");
            Shell("am start -n com.termux/.app.TermuxActivity");
            Thread.Sleep(2000);
            TypeLine(TermuxHome + "/.termux/boot/start-duo-guard");
            bool running = GuardStartedSince(since, 10);
            if (!running)
            {
                Log("  (Eintippen in Termux hat nicht geklappt – starte den Wächter direkt; er hat dann bis zum nächsten Neustart weniger Rechte)");
                TermuxRun(TermuxHome + "/.termux/boot/start-duo-guard", 30000);
                running = GuardStartedSince(since, 8);
            }
            Shell("input keyevent 3");
            return running;
        }

        /// <summary>
        /// rish (Shizuku's shell for terminal apps, from the Shizuku APK) in Termux, authorized in Shizuku: the guard then has
        /// Shizuku's shell rights, which come back by themselves after a reboot (port 5555 does not).
        /// </summary>
        bool SetupRish()
        {
            string path = Shell("pm path " + ShizukuPkg).Output.Split('\n').Select(x => x.Trim())
                .Where(x => x.StartsWith("package:")).Select(x => x.Substring(8))
                .OrderBy(x => x.EndsWith("base.apk") ? 0 : 1).FirstOrDefault();
            if (path == null) { Log("  ✗ Shizuku-APK nicht gefunden"); return false; }
            string apk = Path.Combine(Cache, "shizuku-base.apk");
            if (File.Exists(apk)) File.Delete(apk);
            var pull = adb.Run(S() + "pull \"" + path + "\" \"" + apk + "\"", 120000);
            if (!File.Exists(apk)) { Log("  ✗ Shizuku-APK nicht lesbar: " + FirstLine(pull.Output)); return false; }
            string rish, dex = Path.Combine(Cache, "rish_shizuku.dex");
            using (var zip = ZipFile.OpenRead(apk))
            {
                var r = zip.GetEntry("assets/rish");
                var d = zip.GetEntry("assets/rish_shizuku.dex");
                if (r == null || d == null) { Log("  ✗ Diese Shizuku-Version enthält kein rish – Shizuku über Schritt 6 aktualisieren."); return false; }
                using (var s = new StreamReader(r.Open(), Encoding.UTF8)) rish = s.ReadToEnd();
                d.ExtractToFile(dex, true);
            }
            PushToTermux(rish.Replace("RISH_APPLICATION_ID=\"PKG\"", "RISH_APPLICATION_ID=\"" + TermuxPkg + "\""), "rish", "700");
            PushFileToTermux(dex, "rish_shizuku.dex", "400"); // Android 14+ loads no writable dex

            // rish in the Termux app (like the guard): the first time Shizuku asks whether Termux may use it.
            Log("  Termux fragt Shizuku um Erlaubnis – DroidSetup tippt „Immer zulassen“ (sonst am Handy selbst tippen) …");
            TermuxAppStart("rish-test", "timeout 45 " + TermuxHome + "/rish -c id < /dev/null");
            bool tapped = false;
            string o = TermuxAppWait("rish-test", 60, () =>
            {
                if (tapped) return;
                var ui = Screen();
                if (ui == null) return;
                var shizuku = ui.Where(n => n.Pkg == ShizukuPkg).ToList();
                var allow = Node(shizuku, AllowAlwaysRx) ?? Node(shizuku, AllowRx);
                if (allow != null) { Tap(allow); tapped = true; }
            });
            bool ok = o != null && (o.Contains("uid=2000") || o.Contains("uid=0("));
            if (!ok && tapped)
            {
                // The call that asked waits on after the permission; a new one goes through.
                TermuxAppStart("rish-test", "timeout 30 " + TermuxHome + "/rish -c id < /dev/null");
                o = TermuxAppWait("rish-test", 45, null);
                ok = o != null && (o.Contains("uid=2000") || o.Contains("uid=0("));
            }
            Shell("input keyevent 3");
            if (ok) Log("  ✓ Termux darf Shizuku nutzen (rish)");
            else
            {
                Log("  ✗ Shizuku hat Termux nicht freigegeben. Von Hand: in Termux ~/rish eingeben, in Shizuku „Immer zulassen“ tippen, mit exit beenden.");
                if (!string.IsNullOrEmpty(o)) Log("    rish: " + FirstLine(o));
            }
            return ok;
        }

        static string Resource(string name)
        {
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(name))
            {
                if (s == null) throw new Exception("Eingebettete Datei fehlt: " + name);
                using (var r = new StreamReader(s, Encoding.UTF8)) return r.ReadToEnd();
            }
        }

        void PushToTermux(string content, string rel, string mode, bool quiet = false)
        {
            string local = Path.Combine(Cache, Path.GetFileName(rel));
            File.WriteAllText(local, content.Replace("\r\n", "\n"), new UTF8Encoding(false));
            PushFileToTermux(local, rel, mode, quiet);
        }

        /// <summary>
        /// Copies a file into Termux's home: adb push to /data/local/tmp, then Termux (run-as) copies it to its own folder –
        /// with cp, or from the pipe where an Android version does not let apps read /data/local/tmp.
        /// </summary>
        void PushFileToTermux(string local, string rel, string mode, bool quiet = false)
        {
            string tmp = "/data/local/tmp/droidsetup-" + Path.GetFileName(rel);
            string target = TermuxHome + "/" + rel;
            string dir = target.Substring(0, target.LastIndexOf('/'));
            var r = adb.Run(S() + "push \"" + local + "\" " + tmp, 60000);
            if (r.Ok)
            {
                Shell("chmod 644 " + tmp);
                r = adb.Run(S() + "shell \"cat " + tmp + " | run-as " + TermuxPkg + " sh -c 'mkdir -p " + dir + " && rm -f " + target +
                            " && (cp " + tmp + " " + target + " 2>/dev/null || cat > " + target + ") && chmod " + mode + " " + target + "'\"", 60000);
            }
            Shell("rm -f " + tmp);
            bool ok = r.Ok && Shell("run-as " + TermuxPkg + " ls " + target).Ok;
            if (!ok || !quiet) Log((ok ? "  ✓ " : "  ✗ ") + "~/" + rel + (ok ? "" : " – " + FirstLine(r.Output)));
            if (!ok) throw new Exception("Datei ließ sich nicht nach Termux kopieren: ~/" + rel);
        }

        /// <summary>Fallback for Termux builds without run-as (F-Droid / Play): type the setup into Termux.</summary>
        void SetupTermuxByTyping()
        {
            Log("  Termux erlaubt kein run-as (keine GitHub-Version) – tippe die Einrichtung ein …");
            Thread.Sleep(25000);
            LogResult(adb.Run(S() + "tcpip 5555", 30000));
            Thread.Sleep(3000);
            adb.Run(S() + "wait-for-device", 30000);
            Shell("am start -n com.termux/.app.TermuxActivity");
            Thread.Sleep(1500);
            TypeLine("mkdir -p ~/.termux && echo allow-external-apps=true >> ~/.termux/termux.properties; termux-reload-settings; " +
                     "pkg install -y android-tools && adb connect 127.0.0.1:5555 && adb devices");
            Log("  Befehl an Termux gesendet. Am Handy warten, bis android-tools installiert ist, dann die Abfrage");
            Log("  „USB-Debugging zulassen?“ mit „Immer zulassen“ bestätigen. Hat das Tippen nicht geklappt: den Befehl oben von Hand in Termux eingeben.");
        }

        void DeviceInfo()
        {
            NeedDevice();
            Shell("getprop ro.product.manufacturer; getprop ro.product.model; getprop ro.build.version.release; getprop ro.product.cpu.abi; " +
                  "dumpsys battery | grep level; wm size; wm density", true);
            foreach (var p in new[] { AgentPkg, IslandPkg, LinkPkg, PlayPkg, TermuxPkg, BootPkg, ShizukuPkg, DuoPkg })
            {
                var v = Shell("dumpsys package " + p + " | grep versionName").Output.Trim();
                Log(p + ": " + (v.Length == 0 ? "nicht installiert" : v.Split('\n')[0].Trim()));
            }
        }

        void Screenshot()
        {
            NeedDevice();
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "DroidSetup");
            Directory.CreateDirectory(dir);
            string file = Path.Combine(dir, "screenshot_" + DateTime.Now.ToString("yyyyMMdd_HHmmss") + ".png");
            // exec-out mixes the phone's error output into the picture data: foldables with two displays print
            // "Multiple displays were found …" before the PNG, which made the file unreadable. So the error output
            // is dropped on the phone, and anything around the PNG is cut off here as well.
            bool ok = adb.RunToFile(S() + "exec-out \"screencap -p 2>/dev/null\"", file);
            string problem = ok ? CleanPng(file) : "adb meldet einen Fehler";
            if (problem == null)
            {
                Log("✓ Bildschirmfoto: " + file);
                Process.Start(file);
            }
            else
            {
                Log("✗ Bildschirmfoto fehlgeschlagen: " + problem);
                try { File.Delete(file); } catch { }
            }
        }

        /// <summary>
        /// Keeps only the PNG in the file: from its signature through the IEND chunk (walking the chunks, so bytes
        /// inside the picture data are never mistaken for the end). Null when a PNG is left, otherwise the reason.
        /// </summary>
        static string CleanPng(string file)
        {
            byte[] data = File.ReadAllBytes(file);
            byte[] sig = { 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };
            int start = -1;
            for (int i = 0; i + sig.Length <= data.Length && start < 0; i++)
            {
                int k = 0;
                while (k < sig.Length && data[i + k] == sig[k]) k++;
                if (k == sig.Length) start = i;
            }
            if (start < 0)
            {
                string text = Encoding.UTF8.GetString(data, 0, Math.Min(data.Length, 160)).Trim();
                return data.Length == 0 ? "keine Daten vom Handy" : "kein PNG vom Handy (" + text.Replace('\r', ' ').Replace('\n', ' ') + ")";
            }
            int end = data.Length;
            int pos = start + sig.Length;
            while (pos + 12 <= data.Length)
            {
                long len = ((long)data[pos] << 24) | ((long)data[pos + 1] << 16) | ((long)data[pos + 2] << 8) | data[pos + 3];
                string type = Encoding.ASCII.GetString(data, pos + 4, 4);
                long next = pos + 12 + len;
                if (next > data.Length) break; // cut off: keep what is there
                pos = (int)next;
                if (type == "IEND") { end = pos; break; }
            }
            if (start > 0 || end < data.Length)
            {
                var png = new byte[end - start];
                Array.Copy(data, start, png, 0, png.Length);
                File.WriteAllBytes(file, png);
            }
            return null;
        }

        void RunCommand()
        {
            string cmd = command.Text.Trim();
            if (cmd.Length == 0) return;
            if (cmd.StartsWith("adb ")) cmd = cmd.Substring(4).Trim();
            if (history.Count == 0 || history[history.Count - 1] != cmd) history.Add(cmd);
            historyPos = history.Count;
            command.Clear();
            Busy("adb", () =>
            {
                if (adb.Exe == null) throw new Exception("ADB fehlt.");
                Log("> adb " + cmd);
                // Commands for the adb server itself work without a selected device.
                string first = cmd.Split(' ')[0];
                bool global = new[] { "devices", "connect", "disconnect", "pair", "version", "kill-server", "start-server", "mdns" }.Contains(first);
                LogResult(adb.Run((global ? "" : S()) + cmd, 600000));
                if (global && first != "version") RefreshDevices();
            });
        }
    }
}
