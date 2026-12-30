// DroidLink.exe – the "Fernzugriff" and "Installieren" pages of the main window, and the self-test of the remote access.
// Written for the C# 5 compiler of the .NET Framework (no newer syntax).

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Bollshii.Ui;

namespace DroidLink
{
    partial class MainForm
    {
        readonly Label hubStatus = new Label { AutoSize = true, ForeColor = Theme.Dim, Text = "Server: wird geprüft …" };
        readonly CheckBox hubAutostart = new DarkCheck { Text = "Server beim Anmelden an Windows starten" };
        readonly TextBox remoteAddr = new TextBox { Width = Theme.Px(200) };
        readonly Label remoteStatus = new Label { AutoSize = true, ForeColor = Theme.Dim };
        readonly CheckBox launchAfter = new DarkCheck { Text = "App nach dem Installieren starten" };
        RemoteClient remote;
        string lastPackage;
        int statusRunning;

        static Label SubHeading(string t)
        {
            return new Label { Text = t, AutoSize = true, Font = Theme.Semibold(10.5f), ForeColor = Theme.Text, Margin = new Padding(0, Theme.Px(10), 0, Theme.Px(2)) };
        }

        Control RemotePage()
        {
            var page = Page();
            hubStatus.MaximumSize = remoteStatus.MaximumSize = new Size(Theme.Px(400), 0);
            page.Controls.Add(Hint("Unterwegs, ohne gleiches WLAN: Das Handy verbindet sich über das Internet mit einem PC, der immer läuft (Server). " +
                "Dort ist es ein normales ADB-Gerät – für APK und OBB, Logcat, scrcpy und die Install-Skripte von Unreal."));
            page.Controls.Add(SubHeading("Server auf diesem PC"));
            page.Controls.Add(hubStatus);
            page.Controls.Add(Row(Btn("Server starten", StartHub, ButtonKind.Primary), Btn("Code freigeben …", ApproveCode), Btn("Prüfen", () => RunBusy(UpdateHubStatus))));
            hubAutostart.Checked = SafeAutostart();
            hubAutostart.CheckedChanged += (s, e) =>
            {
                try { Hub.Autostart = hubAutostart.Checked; Log(hubAutostart.Checked ? "Der Server startet jetzt beim Anmelden an Windows." : "Autostart des Servers aus."); }
                catch (Exception ex) { Log("✗ Autostart: " + ex.Message); }
            };
            page.Controls.Add(hubAutostart);
            page.Controls.Add(Hint("In der DroidLink-App als Server die Adresse dieses PCs aus dem Internet eintragen (Port " + Remote.HubPort +
                ", am Router bzw. in der Firewall freigeben). Neue Handys zeigen einen Code, den du hier freigibst."));
            page.Controls.Add(SubHeading("Von einem anderen PC aus"));
            page.Controls.Add(Row(FieldLabel("Server"), remoteAddr, Btn("Verbinden", ConnectRemote, ButtonKind.Primary)));
            page.Controls.Add(remoteStatus);
            remoteAddr.Text = Store.Get("remoteAddr", "");

            // Status of the server on this PC, also when it was started elsewhere (Autostart, command line).
            var timer = new System.Windows.Forms.Timer { Interval = 15000 };
            timer.Tick += (s, e) => ThreadPool.QueueUserWorkItem(_ => UpdateHubStatus());
            timer.Start();
            Shown += (s, e) => ThreadPool.QueueUserWorkItem(_ => UpdateHubStatus());
            FormClosing += (s, e) =>
            {
                timer.Stop();
                var r = remote;
                remote = null;
                if (r != null) try { r.Dispose(); } catch { }
            };
            return page;
        }

        static bool SafeAutostart()
        {
            try { return Hub.Autostart; } catch { return false; }
        }

        Control InstallPage()
        {
            var page = Page();
            page.Controls.Add(Hint("APK (auch mehrere Teile) und OBB aufs ausgewählte Handy – über USB, WLAN-ADB oder den Fernzugriff. " +
                "OBB-Dateien kommen nach /sdcard/Android/obb/<Paket>/, wie bei den Install-Skripten von Unreal und Unity."));
            page.Controls.Add(Row(Btn("Dateien wählen …", PickInstallFiles, ButtonKind.Primary), Btn("Ordner wählen …", PickInstallFolder)));
            launchAfter.Checked = Store.Get("launchAfter", "1") == "1";
            launchAfter.CheckedChanged += (s, e) => Store.Set("launchAfter", launchAfter.Checked ? "1" : "0");
            page.Controls.Add(launchAfter);
            page.Controls.Add(Hint("Oder Dateien bzw. einen Ordner (z. B. den Unreal-Ausgabeordner) auf dieses Fenster ziehen."));
            page.Controls.Add(Row(Btn("App starten", LaunchLast), Btn("Logcat der App", LogcatLast)));
            lastPackage = Store.Get("lastPackage", "");
            // Once the window is complete: files dropped anywhere on it are installed.
            Shown += (s, e) => EnableDrop(this);
            return page;
        }

        // ---------------------------------------------------------------- server on this PC

        void UpdateHubStatus()
        {
            if (Interlocked.Exchange(ref statusRunning, 1) == 1) return;
            try
            {
                string text;
                Color color = Theme.Dim;
                try
                {
                    var lines = Hub.AdminCommand(Tools.DataDir, "STATUS");
                    var sb = new StringBuilder();
                    foreach (var l in lines)
                    {
                        var p = l.Split(' ');
                        if (p[0] == "HUB") sb.AppendLine("● Läuft auf Port " + p[1] + " · Schlüssel " + Remote.ShortFingerprint(p[2]));
                        else if (p[0] == "DEVICE") sb.AppendLine("   " + Remote.Rest(l, 4) + ": " + (p[2] == "1" ? "online – adb 127.0.0.1:" + p[3] : "offline"));
                        else if (p[0] == "PENDING") sb.AppendLine("   wartet: " + (p[2] == "phone" ? "Handy" : "PC") + " „" + Remote.Rest(l, 4) + "“, Code " + p[1]);
                        else if (p[0] == "HOST") sb.AppendLine("   PC steuern: " + Remote.Rest(l, 3) + (p[2] == "1" ? " (dieser PC)" : ""));
                    }
                    text = sb.ToString().TrimEnd();
                    color = lines.Any(l => l.StartsWith("PENDING")) ? Theme.Warning : Theme.Success;
                }
                catch (Exception e) { text = "○ " + e.Message; }
                Ui(() => { hubStatus.Text = text; hubStatus.ForeColor = color; return 0; });
            }
            catch { }
            finally { Interlocked.Exchange(ref statusRunning, 0); }
        }

        void StartHub()
        {
            RunBusy(() =>
            {
                if (Hub.Running(Tools.DataDir)) { Log("Der Fernzugriff-Server läuft schon."); UpdateHubStatus(); return; }
                Log("Starte den Fernzugriff-Server (läuft im Hintergrund weiter, auch wenn dieses Fenster zu ist) …");
                Hub.StartProcess();
                var until = DateTime.Now.AddSeconds(90); // the first start downloads ADB
                while (!Hub.Running(Tools.DataDir) && DateTime.Now < until) Thread.Sleep(1000);
                UpdateHubStatus();
                if (!Hub.Running(Tools.DataDir)) { Log("✗ Der Server startet nicht – siehe " + Path.Combine(Tools.DataDir, "hub.log")); return; }
                int port = Hub.SavedPort(Tools.DataDir);
                Log("✓ Server läuft auf Port " + port + ".");
                var fw = Tools.Run("netsh", "advfirewall firewall show rule name=\"DroidLink Fernzugriff\"", 15000);
                if (fw.Ok) return;
                bool open = Ui(() => DarkMessage.Show(this, "Port " + port + " in der Windows-Firewall öffnen, damit Handys aus dem Internet den Server erreichen?\n\n" +
                    "Am Router muss der Port ebenfalls zu diesem PC weitergeleitet sein.", "DroidLink", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes);
                if (open) Log(Hub.OpenFirewall(port) ? "✓ Firewall-Regel „DroidLink Fernzugriff“ angelegt." : "✗ Firewall-Regel nicht angelegt (abgebrochen?).");
            });
        }

        void ApproveCode()
        {
            string code = Ask.Text(this, "Fernzugriff", "Code, den das Handy (oder der PC) anzeigt:", "");
            if (string.IsNullOrEmpty(code)) return;
            RunBusy(() =>
            {
                var r = Hub.AdminCommand(Tools.DataDir, "APPROVE " + Remote.NormalizeCode(code));
                Log(r.Count > 0 && r[0].StartsWith("OK") ? "✓ Freigegeben: " + r[0].Substring(2).Trim() : "✗ " + (r.Count > 0 ? r[0].Substring(3).Trim() : "keine Antwort"));
                UpdateHubStatus();
            });
        }

        // ---------------------------------------------------------------- this PC as client of another server

        /// <summary>This PC's id and secret for servers (secret protected for the Windows user).</summary>
        internal static void RemoteIdentity(out string id, out string secret)
        {
            id = Store.Get("remoteId", "");
            secret = "";
            try
            {
                string enc = Store.Get("remoteSecret", "");
                if (enc.Length > 0) secret = Encoding.ASCII.GetString(ProtectedData.Unprotect(Convert.FromBase64String(enc), null, DataProtectionScope.CurrentUser));
            }
            catch { secret = ""; }
            if (id.Length == 0 || secret.Length == 0)
            {
                id = Remote.RandomHex(8);
                secret = Remote.RandomHex(16);
                Store.Set("remoteId", id);
                Store.Set("remoteSecret", Convert.ToBase64String(ProtectedData.Protect(Encoding.ASCII.GetBytes(secret), null, DataProtectionScope.CurrentUser)));
            }
        }

        void ConnectRemote()
        {
            string addr = remoteAddr.Text.Trim();
            if (addr.Length == 0) { Log("Adresse des Servers eintragen (z. B. 203.0.113.5 oder meinserver.de:" + Remote.HubPort + ")."); return; }
            // A new address starts with a new pinned key.
            if (Store.Get("remoteAddr", "") != addr) Store.Set("remoteFp", "");
            Store.Set("remoteAddr", addr);
            RunBusy(() =>
            {
                EnsureTools();
                var old = remote;
                remote = null;
                if (old != null) old.Dispose();
                string id, secret;
                RemoteIdentity(out id, out secret);
                var rc = new RemoteClient(addr, Store.Get("remoteFp", ""), id, secret, Log);
                Ui(() => { remoteStatus.Text = "Verbinde …"; remoteStatus.ForeColor = Theme.Dim; return 0; });
                try
                {
                    rc.Refresh(code =>
                    {
                        Log("Das Handy fragt jetzt, ob dieser PC zugreifen darf – Code " + code + " vergleichen und „Erlauben“ tippen.");
                        Ui(() => { remoteStatus.Text = "Warte auf „Erlauben“ am Handy – Code " + code; remoteStatus.ForeColor = Theme.Warning; return 0; });
                    });
                }
                catch (Exception e)
                {
                    Log("✗ Fernzugriff: " + e.Message);
                    Ui(() => { remoteStatus.Text = "✗ " + e.Message; remoteStatus.ForeColor = Theme.DangerText; return 0; });
                    return;
                }
                Store.Set("remoteFp", rc.Fingerprint);
                if (rc.Devices.Count == 0)
                {
                    Ui(() => { remoteStatus.Text = "Verbunden, aber noch kein Handy freigegeben."; return 0; });
                    rc.Dispose();
                    return;
                }
                rc.Listen(a => tools.RunAdb(a, 30000));
                remote = rc;
                string text = string.Join("\n", rc.Devices.Select(d => (d.Online ? "● " : "○ ") + d.Name + (d.Online ? " – adb " + d.Serial : " – offline")));
                Ui(() => { remoteStatus.Text = text + "\nSchlüssel des Servers: " + Remote.ShortFingerprint(rc.Fingerprint); remoteStatus.ForeColor = Theme.Success; return 0; });
                Log("✓ Mit dem Server verbunden. Beim ersten Mal fragt das Handy noch „USB-Debugging zulassen?“ – „Immer zulassen“ tippen.");
                FindDevices();
            });
        }

        // ---------------------------------------------------------------- APK and OBB

        void EnableDrop(Control c)
        {
            c.AllowDrop = true;
            c.DragEnter += (s, e) => { if (e.Data.GetDataPresent(DataFormats.FileDrop)) e.Effect = DragDropEffects.Copy; };
            c.DragDrop += (s, e) =>
            {
                var files = e.Data.GetData(DataFormats.FileDrop) as string[];
                if (files != null && files.Length > 0) BeginInvoke(new Action(() => InstallFiles(files)));
            };
            foreach (Control k in c.Controls) EnableDrop(k);
        }

        void PickInstallFiles()
        {
            using (var d = new OpenFileDialog { Multiselect = true, Title = "APK- und OBB-Dateien", Filter = "APK und OBB|*.apk;*.obb|Alle Dateien|*.*", InitialDirectory = Store.Get("installDir", "") })
            {
                if (d.ShowDialog(this) != DialogResult.OK) return;
                Store.Set("installDir", Path.GetDirectoryName(d.FileNames[0]));
                InstallFiles(d.FileNames);
            }
        }

        void PickInstallFolder()
        {
            using (var d = new FolderBrowserDialog { Description = "Ordner mit APK und OBB (z. B. die Ausgabe von Unreal)", SelectedPath = Store.Get("installDir", "") })
            {
                if (d.ShowDialog(this) != DialogResult.OK) return;
                Store.Set("installDir", d.SelectedPath);
                InstallFiles(new[] { d.SelectedPath });
            }
        }

        Device AdbDevice()
        {
            var d = Selected;
            if (d == null || d.Kind == DeviceKind.App) { Log("Erst links ein Handy mit ADB auswählen (USB, WLAN-ADB oder Fernzugriff)."); return null; }
            return d;
        }

        void InstallFiles(IList<string> paths)
        {
            var d = AdbDevice();
            if (d == null) return;
            bool launch = launchAfter.Checked;
            RunBusy(() =>
            {
                EnsureTools();
                if (d.Kind == DeviceKind.AdbPaired) Log(tools.RunAdb("connect " + d.Serial, 20000).Output);
                Log("Ziel: " + d);
                var pkg = ApkInstaller.Install((a, t) => tools.RunAdb(a, t), d.Serial, paths, launch, Log);
                if (pkg != null) { lastPackage = pkg; Store.Set("lastPackage", pkg); }
            });
        }

        void LaunchLast()
        {
            var d = AdbDevice();
            if (d == null) return;
            string pkg = AskPackage();
            if (pkg == null) return;
            RunBusy(() =>
            {
                EnsureTools();
                var r = tools.RunAdb("-s \"" + d.Serial + "\" shell monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 30000);
                Log(r.Output.Contains("Events injected") ? "▶ " + pkg + " gestartet." : "✗ " + r.Output.Trim());
            });
        }

        void LogcatLast()
        {
            var d = AdbDevice();
            if (d == null) return;
            string pkg = AskPackage();
            if (pkg == null) return;
            RunBusy(() =>
            {
                EnsureTools();
                string pid = tools.RunAdb("-s \"" + d.Serial + "\" shell pidof " + pkg, 20000).Output.Trim().Split(' ')[0];
                int n;
                if (!int.TryParse(pid, out n)) { Log(pkg + " läuft gerade nicht – erst „App starten“."); return; }
                Process.Start(new ProcessStartInfo("cmd.exe", "/k \"title Logcat " + pkg + " & \"" + tools.Adb + "\" -s \"" + d.Serial + "\" logcat -v time --pid=" + n + "\"") { UseShellExecute = true });
                Log("Logcat von " + pkg + " (PID " + n + ") läuft im neuen Fenster.");
            });
        }

        string AskPackage()
        {
            string pkg = Ask.Text(this, "App", "Paketname der App (z. B. com.firma.spiel):", lastPackage ?? "");
            if (string.IsNullOrEmpty(pkg)) return null;
            lastPackage = pkg;
            Store.Set("lastPackage", pkg);
            return pkg;
        }
    }

    /// <summary>Self-test of the remote access: hub, a simulated phone and adbd, approvals and the PC client.</summary>
    static class RemoteSelfTest
    {
        public static void Run(Action<bool, string> check, string apk)
        {
            // Same values as RemoteTest.kt in the app: both must compute the same approval code.
            check(Remote.Code("0123456789abcdef", "00112233445566778899aabbccddeeff") == ExpectedCode, "Freigabe-Code wie in der App (" + ExpectedCode + ")");
            check(Remote.NormalizeCode("ab c-d e f") == "ABC-DEF", "Code-Eingabe wird vereinheitlicht");
            string h; int pt;
            Remote.ParseAddress("203.0.113.5", out h, out pt);
            check(h == "203.0.113.5" && pt == Remote.HubPort, "Adresse ohne Port");
            Remote.ParseAddress("example.org:1234", out h, out pt);
            check(h == "example.org" && pt == 1234, "Adresse mit Port");

            if (apk != null && File.Exists(apk))
            {
                var m = ApkInstaller.ReadManifest(apk);
                check(m != null && m.Package == "com.bollshii.droidlink" && m.VersionCode > 0,
                    "Paketname aus der APK gelesen (" + (m == null ? "-" : m.Package + " " + m.VersionName + " / " + m.VersionCode) + ")");
            }

            string dir = Path.Combine(Path.GetTempPath(), "droidlink-hubtest-" + Remote.RandomHex(4));
            var hubLog = new List<string>();
            var hub = new Hub(dir, 0, l => { lock (hubLog) hubLog.Add(l); }) { FirstPort = Remote.FirstLocalPort + 1000 };
            hub.Start();
            int port = hub.Port;
            check(port > 0, "Server läuft (Port " + port + ", Schlüssel " + Remote.ShortFingerprint(hub.Fingerprint) + ")");

            // Simulated adbd of the phone: sends back everything.
            var adbd = new TcpListener(IPAddress.Loopback, 0);
            adbd.Start();
            int adbdPort = ((IPEndPoint)adbd.LocalEndpoint).Port;
            new Thread(() =>
            {
                while (true)
                {
                    TcpClient c;
                    try { c = adbd.AcceptTcpClient(); } catch { return; }
                    new Thread(() =>
                    {
                        using (c)
                        using (var s = c.GetStream())
                        {
                            var buf = new byte[65536];
                            int n;
                            try { while ((n = s.Read(buf, 0, buf.Length)) > 0) s.Write(buf, 0, n); } catch { }
                        }
                    }) { IsBackground = true }.Start();
                }
            }) { IsBackground = true }.Start();

            // Simulated phone (what RemoteService.kt does).
            string phoneId = Remote.RandomHex(8), phoneSecret = Remote.RandomHex(16);
            string code = null, askLine = null;
            int localPort = 0;
            var pendingSeen = new ManualResetEvent(false);
            var online = new ManualResetEvent(false);
            var asked = new ManualResetEvent(false);
            SslStream ctl = null;
            var ctlLock = new object();
            Func<SslStream> connect = () =>
            {
                var t = Remote.Connect("127.0.0.1", port, 5000);
                var s = new SslStream(t.GetStream(), false, (a, b, c, d) => true);
                s.AuthenticateAsClient("hub", null, SslProtocols.Tls12, false);
                return s;
            };
            new Thread(() =>
            {
                try
                {
                    ctl = connect();
                    Remote.WriteLine(ctl, "PHONE 1 " + phoneId + " " + phoneSecret + " Test Phone");
                    string l;
                    while ((l = Remote.ReadLine(ctl)) != null)
                    {
                        if (l.StartsWith("PENDING ")) { code = l.Substring(8); pendingSeen.Set(); }
                        else if (l.StartsWith("OK ")) { localPort = int.Parse(l.Substring(3)); online.Set(); }
                        else if (l == "PING") lock (ctlLock) Remote.WriteLine(ctl, "PONG");
                        else if (l.StartsWith("ASK "))
                        {
                            askLine = l;
                            lock (ctlLock) Remote.WriteLine(ctl, "ALLOW " + l.Split(' ')[1]);
                            asked.Set();
                        }
                        else if (l.StartsWith("OPEN "))
                        {
                            string sid = l.Substring(5);
                            new Thread(() =>
                            {
                                var local = new TcpClient("127.0.0.1", adbdPort);
                                var data = connect();
                                Remote.WriteLine(data, "DATA 1 " + phoneId + " " + phoneSecret + " " + sid);
                                if (Remote.ReadLine(data) == "OK") Remote.Relay(local.GetStream(), data, local);
                            }) { IsBackground = true }.Start();
                        }
                    }
                }
                catch { }
            }) { IsBackground = true }.Start();

            check(pendingSeen.WaitOne(10000) && code == Remote.Code(phoneId, phoneSecret), "Neues Handy wartet auf Freigabe mit seinem Code (" + code + ")");
            var status = Hub.AdminCommand(dir, "STATUS");
            check(status.Any(x => x.StartsWith("PENDING " + code + " phone " + phoneId)), "Status zeigt die wartende Freigabe");
            var wrong = Hub.AdminCommand(dir, "APPROVE ZZZ-ZZZ");
            check(wrong.Count == 1 && wrong[0].StartsWith("ERR"), "Falscher Code wird abgelehnt");
            var appr = Hub.AdminCommand(dir, "APPROVE " + (code ?? "").Replace("-", "").ToLowerInvariant());
            check(appr.Count == 1 && appr[0] == "OK Test Phone", "Freigabe mit dem Code (auch ohne Bindestrich)");
            check(online.WaitOne(10000) && localPort == hub.FirstPort, "Handy ist online, lokaler adb-Port " + localPort);
            check(Echo(localPort, 300000), "adb-Daten über den lokalen Port zum Handy und zurück (300 KB)");
            check(Echo(localPort, 1000), "zweite Verbindung gleichzeitig möglich");

            // Another PC: the phone allows it.
            var rc = new RemoteClient("127.0.0.1:" + port, "", Remote.RandomHex(8), Remote.RandomHex(16), l => { });
            string pcCode = null;
            try { rc.Refresh(c => pcCode = c); } catch (Exception e) { check(false, "PC-Anfrage: " + e.Message); }
            check(pcCode != null && asked.WaitOne(5000) && askLine != null && askLine.Contains(" " + pcCode + " "), "PC fragt an, das Handy bekommt die Anfrage mit Code " + pcCode);
            check(rc.Devices.Count == 1 && rc.Devices[0].Online && rc.Devices[0].Name == "Test Phone", "PC sieht das Handy nach „Erlauben“");
            check(rc.Fingerprint == hub.Fingerprint, "PC hat sich den Schlüssel des Servers gemerkt");
            rc.Listen(null);
            check(rc.Devices.Count == 1 && rc.Devices[0].LocalPort >= Remote.FirstClientPort && Echo(rc.Devices[0].LocalPort, 200000),
                "PC: adb-Daten über den Server zum Handy und zurück (200 KB)");
            string again = null;
            rc.Refresh(c => again = c);
            check(again == null && rc.Devices.Count == 1, "PC: beim zweiten Mal ohne Nachfrage");
            rc.Dispose();

            var other = new RemoteClient("127.0.0.1:" + port, "00FF00FF", Remote.RandomHex(8), Remote.RandomHex(16), l => { });
            string err = "";
            try { other.Refresh(null); } catch (Exception e) { err = e.Message; }
            check(err.Contains("anderen Schlüssel"), "Anderer Server-Schlüssel wird erkannt");

            // Phone goes offline: the local port gives up at once instead of hanging.
            try { ctl.Dispose(); } catch { }
            var offlineUntil = DateTime.Now.AddSeconds(10);
            while (DateTime.Now < offlineUntil && Hub.AdminCommand(dir, "STATUS").Any(x => x.StartsWith("DEVICE " + phoneId + " 1"))) Thread.Sleep(200);
            check(Hub.AdminCommand(dir, "STATUS").Any(x => x.StartsWith("DEVICE " + phoneId + " 0")), "Handy getrennt → offline");
            var sw = Stopwatch.StartNew();
            bool closed = false;
            try
            {
                using (var c = new TcpClient("127.0.0.1", localPort))
                {
                    c.ReceiveTimeout = 5000;
                    closed = c.GetStream().Read(new byte[1], 0, 1) == 0;
                }
            }
            catch { closed = true; }
            check(closed && sw.ElapsedMilliseconds < 3000, "Lokaler Port schließt sofort, wenn das Handy offline ist");

            hub.Dispose();
            adbd.Stop();

            // State survives a restart.
            var hub2 = new Hub(dir, 0, null);
            hub2.Start();
            var st2 = hub2.StatusLines();
            check(st2.Any(x => x.StartsWith("DEVICE " + phoneId + " 0 " + localPort + " Test Phone")) && st2.Count(x => x.StartsWith("PC ")) == 1,
                "Freigaben bleiben nach Neustart des Servers erhalten");
            hub2.Dispose();
            try { Directory.Delete(dir, true); } catch { }
        }

        public const string ExpectedCode = "UEZ-ZSZ";

        /// <summary>Sends random bytes through the port and checks that the same come back.</summary>
        static bool Echo(int port, int bytes)
        {
            try
            {
                using (var c = new TcpClient("127.0.0.1", port))
                {
                    c.ReceiveTimeout = 15000;
                    var s = c.GetStream();
                    var data = new byte[bytes];
                    new Random(bytes).NextBytes(data);
                    var writer = new Thread(() => { try { s.Write(data, 0, data.Length); } catch { } }) { IsBackground = true };
                    writer.Start();
                    var back = new byte[bytes];
                    int got = 0;
                    while (got < bytes)
                    {
                        int n = s.Read(back, got, bytes - got);
                        if (n <= 0) break;
                        got += n;
                    }
                    return got == bytes && back.SequenceEqual(data);
                }
            }
            catch { return false; }
        }
    }
}
