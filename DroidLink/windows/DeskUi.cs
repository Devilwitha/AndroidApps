// DroidLink.exe – "PC freigeben": the page of the main window, the command line (--share …) and the self-test of
// "PC steuern" (Desk.cs). Written for the C# 5 compiler of the .NET Framework (no newer syntax).

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Bollshii.Ui;

namespace DroidLink
{
    partial class MainForm
    {
        readonly Label shareStatus = new Label { AutoSize = true, ForeColor = Theme.Dim, Text = "wird geprüft …" };
        readonly Label sharePin = new Label { AutoSize = true, Font = new Font("Consolas", 20f, FontStyle.Bold), ForeColor = Theme.Accent, Text = "" };
        readonly CheckBox shareAutostart = new DarkCheck { Text = "Beim Anmelden an Windows starten" };
        readonly CheckBox shareHub = new DarkCheck { Text = "Auch unterwegs über den Fernzugriff-Server" };
        int shareStatusRunning;
        List<string> sharePhones = new List<string>();

        Control SharePage()
        {
            var page = Page();
            shareStatus.MaximumSize = new Size(Theme.Px(400), 0);
            page.Controls.Add(Hint("Das Handy zeigt diesen PC, steuert ihn mit Touch und Tastatur und spielt seinen Ton ab: in der DroidLink-App „PC steuern“. " +
                "Im WLAN findet die App den PC selbst, unterwegs geht es über den Fernzugriff-Server. Beim ersten Mal fragt die App nach der PIN."));
            page.Controls.Add(sharePin);
            page.Controls.Add(shareStatus);
            page.Controls.Add(Row(Btn("Freigabe starten", StartShare, ButtonKind.Primary), Btn("Beenden", StopShare), Btn("Neue PIN", NewSharePin)));
            shareAutostart.Checked = SafeShareAutostart();
            shareAutostart.CheckedChanged += (s, e) =>
            {
                try { DeskHost.Autostart = shareAutostart.Checked; Log(shareAutostart.Checked ? "„PC freigeben“ startet jetzt beim Anmelden an Windows." : "Autostart von „PC freigeben“ aus."); }
                catch (Exception ex) { Log("✗ Autostart: " + ex.Message); }
            };
            page.Controls.Add(shareAutostart);
            shareHub.Checked = Store.Get("shareHub", "1") == "1";
            shareHub.CheckedChanged += (s, e) =>
            {
                Store.Set("shareHub", shareHub.Checked ? "1" : "0");
                if (DeskHost.Running(Tools.DataDir)) RunBusy(() => { Log("Starte „PC freigeben“ neu …"); RestartShare(); });
            };
            page.Controls.Add(shareHub);
            page.Controls.Add(Hint("Server: der auf diesem PC (Reiter „Fernzugriff“), sonst der unter „Von einem anderen PC aus“. Beim ersten Mal fragt das Handy, ob dieser PC sich anmelden darf."));
            page.Controls.Add(Row(Btn("Firewall freigeben", () => RunBusy(() => Log(DeskHost.OpenFirewall() ? "✓ Firewall-Regel „DroidLink PC freigeben“ angelegt." : "✗ Firewall-Regel nicht angelegt (abgebrochen?)."))),
                Btn("Handy entfernen …", RemoveSharePhone)));
            page.Controls.Add(Hint("Fenster mit Administratorrechten lassen sich nur steuern, wenn auch DroidLink.exe als Administrator läuft. " +
                "Den Sperrbildschirm und die Windows-Sicherheitsabfrage kann niemand fernbedienen."));

            var timer = new System.Windows.Forms.Timer { Interval = 5000 };
            timer.Tick += (s, e) => ThreadPool.QueueUserWorkItem(_ => UpdateShareStatus());
            timer.Start();
            Shown += (s, e) => ThreadPool.QueueUserWorkItem(_ => UpdateShareStatus());
            FormClosing += (s, e) => timer.Stop();
            return page;
        }

        static bool SafeShareAutostart()
        {
            try { return DeskHost.Autostart; } catch { return false; }
        }

        void UpdateShareStatus()
        {
            if (Interlocked.Exchange(ref shareStatusRunning, 1) == 1) return;
            try
            {
                string text, pin = "";
                Color color = Theme.Dim;
                var phones = new List<string>();
                try
                {
                    var lines = DeskHost.AdminCommand(Tools.DataDir, "STATUS");
                    var sb = new StringBuilder();
                    int sessions = 0;
                    foreach (var l in lines)
                    {
                        var p = l.Split(' ');
                        if (p[0] == "SHARE") { pin = "PIN " + p[2]; sb.AppendLine("● Läuft · im WLAN auf Port " + p[1] + " · Schlüssel " + Remote.ShortFingerprint(p[4])); }
                        else if (p[0] == "HUB") sb.AppendLine("   Fernzugriff-Server " + p[1] + ": " + Remote.Rest(l, 2));
                        else if (p[0] == "SESSION") { sessions++; sb.AppendLine("   ▶ " + Remote.Rest(l, 3) + " steuert gerade (" + p[2] + ")"); }
                        else if (p[0] == "PHONE") phones.Add(p[1] + " " + Remote.Rest(l, 2));
                    }
                    if (phones.Count > 0) sb.AppendLine("   Gekoppelt: " + string.Join(", ", phones.Select(x => Remote.Rest(x, 1))));
                    else sb.AppendLine("   Noch kein Handy gekoppelt – in der App „PC steuern“ und die PIN eingeben.");
                    text = sb.ToString().TrimEnd();
                    color = sessions > 0 ? Theme.Warning : Theme.Success;
                }
                catch (Exception e) { text = "○ " + e.Message; }
                Ui(() => { shareStatus.Text = text; shareStatus.ForeColor = color; sharePin.Text = pin; sharePhones = phones; return 0; });
            }
            catch { }
            finally { Interlocked.Exchange(ref shareStatusRunning, 0); }
        }

        void StartShare()
        {
            RunBusy(() =>
            {
                if (DeskHost.Running(Tools.DataDir)) { Log("„PC freigeben“ läuft schon."); UpdateShareStatus(); return; }
                Log("Starte „PC freigeben“ (läuft im Hintergrund weiter, auch wenn dieses Fenster zu ist) …");
                DeskHost.StartProcess();
                var until = DateTime.Now.AddSeconds(20);
                while (!DeskHost.Running(Tools.DataDir) && DateTime.Now < until) Thread.Sleep(500);
                UpdateShareStatus();
                if (!DeskHost.Running(Tools.DataDir)) { Log("✗ „PC freigeben“ startet nicht – siehe " + Path.Combine(Tools.DataDir, "share.log")); return; }
                Log("✓ „PC freigeben“ läuft. In der DroidLink-App „PC steuern“ antippen; beim ersten Mal die PIN von hier eingeben.");
                var fw = Tools.Run("netsh", "advfirewall firewall show rule name=\"DroidLink PC freigeben\"", 15000);
                if (fw.Ok) return;
                bool open = Ui(() => DarkMessage.Show(this, "DroidLink in der Windows-Firewall freigeben, damit das Handy diesen PC im WLAN findet und erreicht?",
                    "DroidLink", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes);
                if (open) Log(DeskHost.OpenFirewall() ? "✓ Firewall-Regel „DroidLink PC freigeben“ angelegt." : "✗ Firewall-Regel nicht angelegt (abgebrochen?).");
            });
        }

        void StopShare()
        {
            RunBusy(() =>
            {
                try { DeskHost.AdminCommand(Tools.DataDir, "STOP"); Log("„PC freigeben“ beendet."); }
                catch (Exception e) { Log(e.Message); }
                Thread.Sleep(500);
                UpdateShareStatus();
            });
        }

        void RestartShare()
        {
            try { DeskHost.AdminCommand(Tools.DataDir, "STOP"); } catch { }
            var until = DateTime.Now.AddSeconds(10);
            while (DeskHost.Running(Tools.DataDir) && DateTime.Now < until) Thread.Sleep(300);
            DeskHost.StartProcess();
            until = DateTime.Now.AddSeconds(20);
            while (!DeskHost.Running(Tools.DataDir) && DateTime.Now < until) Thread.Sleep(500);
            UpdateShareStatus();
        }

        void NewSharePin()
        {
            RunBusy(() =>
            {
                try
                {
                    var r = DeskHost.AdminCommand(Tools.DataDir, "NEWPIN");
                    Log(r.Count > 0 && r[0].StartsWith("OK") ? "Neue PIN: " + r[0].Substring(3) + " (gekoppelte Handys brauchen sie nicht)." : "✗ " + string.Join(" ", r));
                }
                catch (Exception e) { Log(e.Message); }
                UpdateShareStatus();
            });
        }

        void RemoveSharePhone()
        {
            var phones = sharePhones;
            if (phones.Count == 0) { Log("Es ist kein Handy gekoppelt."); return; }
            string list = string.Join("\n", phones.Select((p, i) => (i + 1) + " = " + Remote.Rest(p, 1)));
            string n = Ask.Text(this, "PC freigeben", "Welches Handy entfernen? Nummer eingeben:\n" + list, "1");
            int i2;
            if (string.IsNullOrEmpty(n) || !int.TryParse(n.Trim(), out i2) || i2 < 1 || i2 > phones.Count) return;
            string id = phones[i2 - 1].Split(' ')[0];
            RunBusy(() =>
            {
                try
                {
                    var r = DeskHost.AdminCommand(Tools.DataDir, "REMOVE " + id);
                    Log(r.Count > 0 && r[0] == "OK" ? "Handy entfernt – es braucht beim nächsten Mal wieder die PIN." : "✗ " + string.Join(" ", r));
                }
                catch (Exception e) { Log(e.Message); }
                UpdateShareStatus();
            });
        }
    }

    /// <summary>Command line of "PC steuern" (for scripts and Claude on the PC).</summary>
    static class DeskCli
    {
        static readonly object logLock = new object();

        public static int Run(string[] args)
        {
            try
            {
                switch (args[0])
                {
                    case "--share": return RunShare(args);
                    case "--share-status": return Status();
                    case "--share-pin": return Admin("NEWPIN");
                    case "--share-remove": return Admin("REMOVE " + (args.Length > 1 ? args[1] : ""));
                    case "--share-kick": return Admin("KICK");
                    case "--share-stop": return Admin("STOP");
                    case "--share-autostart":
                        DeskHost.Autostart = args.Length > 1 && args[1] == "on";
                        Console.WriteLine("„PC freigeben“ beim Anmelden: " + (DeskHost.Autostart ? "an" : "aus"));
                        return 0;
                    default: Help(); return 0;
                }
            }
            catch (Exception e)
            {
                Console.WriteLine("FEHLER: " + e.Message);
                return 1;
            }
        }

        public static void Help()
        {
            Console.WriteLine("PC steuern (das Handy zeigt und steuert diesen PC):");
            Console.WriteLine("  --share                 im Hintergrund anbieten (Protokoll: %LOCALAPPDATA%\\DroidLink\\share.log)");
            Console.WriteLine("  --share-status          PIN, Fernzugriff-Server, gekoppelte Handys, laufende Verbindungen");
            Console.WriteLine("  --share-pin | --share-remove ID | --share-kick | --share-stop | --share-autostart on|off");
        }

        static int Admin(string command)
        {
            var r = DeskHost.AdminCommand(Tools.DataDir, command);
            foreach (var l in r) Console.WriteLine(l);
            return r.Count > 0 && r[0].StartsWith("OK") ? 0 : 1;
        }

        static int Status()
        {
            foreach (var l in DeskHost.AdminCommand(Tools.DataDir, "STATUS"))
            {
                var p = l.Split(' ');
                switch (p[0])
                {
                    case "SHARE": Console.WriteLine("PC steuern läuft · Port " + p[1] + " · PIN " + p[2] + " · Schlüssel " + Remote.ShortFingerprint(p[4]) + "  [" + p[3] + "]"); break;
                    case "HUB": Console.WriteLine("  Fernzugriff-Server " + p[1] + ": " + Remote.Rest(l, 2)); break;
                    case "PHONE": Console.WriteLine("  gekoppelt: " + Remote.Rest(l, 2) + "  [" + p[1] + "]"); break;
                    case "SESSION": Console.WriteLine("  ▶ " + Remote.Rest(l, 3) + " steuert gerade (" + p[2] + ")"); break;
                    default: Console.WriteLine(l); break;
                }
            }
            return 0;
        }

        static int RunShare(string[] args)
        {
            string dir = Tools.DataDir;
            Directory.CreateDirectory(dir);
            string logFile = Path.Combine(dir, "share.log");
            Action<string> log = t =>
            {
                string line = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + t;
                lock (logLock)
                {
                    try
                    {
                        if (File.Exists(logFile) && new FileInfo(logFile).Length > 2000000) { File.Copy(logFile, logFile + ".1", true); File.Delete(logFile); }
                        File.AppendAllText(logFile, line + Environment.NewLine, Encoding.UTF8);
                    }
                    catch { }
                    try { Console.WriteLine(line); } catch { }
                }
            };
            bool created;
            using (var single = new Mutex(true, "Local\\DroidLinkShare", out created))
            {
                if (!created) { log("„PC freigeben“ läuft schon."); return 0; }
                int port = DeskProto.Port;
                for (int i = 1; i < args.Length; i++) int.TryParse(args[i], out port);
                var host = new DeskHost(dir, port, log);
                if (Store.Get("shareHub", "1") == "1")
                {
                    string id, secret;
                    MainForm.RemoteIdentity(out id, out secret);
                    host.HubId = id;
                    host.HubSecret = secret;
                    if (File.Exists(Hub.StateFile(dir)))
                    {
                        int hp = Hub.SavedPort(dir);
                        host.HubAddress = "127.0.0.1:" + (hp > 0 ? hp : Remote.HubPort);
                        host.HubLocal = true;
                    }
                    else if (Store.Get("remoteAddr", "").Length > 0)
                    {
                        host.HubAddress = Store.Get("remoteAddr", "");
                        host.HubFingerprint = Store.Get("remoteFp", "");
                    }
                }
                try { host.Start(); }
                catch (Exception e) { log("✗ " + e.Message); return 2; }
                log("„PC freigeben“ " + (Program.Build == "0" ? "(lokal)" : "1.0." + Program.Build) + " läuft · Port " + host.Port + " · PIN " + host.Pin +
                    (host.HubAddress != null ? " · Fernzugriff-Server " + host.HubAddress : ""));
                host.Stopped.WaitOne();
            }
            return 0;
        }
    }

    /// <summary>Self-test of "PC steuern": a simulated phone against a real host, also through a hub.</summary>
    static class DeskSelfTest
    {
        // Reference block for the app's decoder (DeskTest.kt): Adpcm of TestSignal(), see --desk-vector.
        public const string AdpcmBlockHex = "0000000000007077777777777777279080919091a0a0a1a1b0b1b0b1b0c0a1a0909880080829";
        public const string AdpcmDecodedHex = "00000b000b002900290068006800f000f000150215028c048c04d909d90937153715551dd616e71850189017561ce8138e1d9410e2208e0de421f908ce22cf044d250501932794fd432833f9232a38f5b42a99f1412c50eeb92c52eb262dd3e7502e7ae5aa2e57e3fc2e2de2b22e1ee1f62ecce0b92e16e1812e5ae1e82d8ee2";

        public static short[] TestSignal(int frames)
        {
            var pcm = new short[frames * 2];
            for (int i = 0; i < frames; i++)
            {
                pcm[2 * i] = (short)Math.Round(12000 * Math.Sin(2 * Math.PI * 440 * i / 48000.0));
                pcm[2 * i + 1] = (short)Math.Round(8000 * Math.Sin(2 * Math.PI * 1000 * i / 48000.0 + 1));
            }
            return pcm;
        }

        static string Hex(byte[] b) { return BitConverter.ToString(b).Replace("-", "").ToLowerInvariant(); }

        static byte[] ShortsLe(short[] s)
        {
            var b = new byte[s.Length * 2];
            Buffer.BlockCopy(s, 0, b, 0, b.Length);
            return b;
        }

        /// <summary>Developer output: the reference vectors for the app's unit test.</summary>
        public static void PrintVector(string file)
        {
            var block = Adpcm.EncodeStereo(TestSignal(32), 32, new Adpcm.State(), new Adpcm.State());
            File.WriteAllText(file, Hex(block) + "\n" + Hex(ShortsLe(Adpcm.DecodeStereo(block))) + "\n");
        }

        class Conn : IDisposable
        {
            public TcpClient Tcp;
            public SslStream Ssl;
            public void Dispose() { try { Ssl.Dispose(); } catch { } try { Tcp.Close(); } catch { } }
        }

        static Conn Connect(int port)
        {
            var t = Remote.Connect("127.0.0.1", port, 5000);
            t.ReceiveTimeout = 15000;
            var s = new SslStream(t.GetStream(), false, (a, b, c, d) => true);
            s.AuthenticateAsClient("pc", null, SslProtocols.Tls12, false);
            return new Conn { Tcp = t, Ssl = s };
        }

        static void Write(Stream s, byte[] b) { s.Write(b, 0, b.Length); s.Flush(); }

        public static void Run(Action<bool, string> check, Action<string> note)
        {
            bool ci = Environment.GetEnvironmentVariable("CI") == "true";
            Action<bool, string> must = (cond, what) => { if (ci || cond) check(cond, what); else note("(nur in der CI Pflicht) " + what); };

            // ---- codec and messages (the app checks the same bytes in DeskTest.kt)
            var signal = TestSignal(960);
            var back = Adpcm.DecodeStereo(Adpcm.EncodeStereo(signal, 960, new Adpcm.State(), new Adpcm.State()));
            double err = 0, pow = 0;
            for (int i = 200; i < signal.Length; i++) { err += Math.Pow(signal[i] - back[i], 2); pow += Math.Pow(signal[i], 2); }
            double snr = 10 * Math.Log10(pow / Math.Max(1, err));
            check(snr > 20, "ADPCM: Ton kommt nach Kodieren/Dekodieren ähnlich zurück (Rauschabstand " + snr.ToString("0.0") + " dB)");
            var block = Adpcm.EncodeStereo(TestSignal(32), 32, new Adpcm.State(), new Adpcm.State());
            if (AdpcmBlockHex.Length > 0)
            {
                check(Hex(block) == AdpcmBlockHex, "ADPCM-Block wie die Referenz der App");
                check(Hex(ShortsLe(Adpcm.DecodeStereo(block))) == AdpcmDecodedHex, "ADPCM dekodiert wie die Referenz der App");
            }
            check(DeskProto.Move(0.5, 0.25).SequenceEqual(new byte[] { 1, 0, 0, 0, 4, 0x80, 0x00, 0x40, 0x00 }), "MOVE kodiert wie in der App");
            check(DeskProto.Config(1280, 70, 30, 2, 1).SequenceEqual(new byte[] { 6, 0, 0, 0, 6, 0x05, 0x00, 70, 30, 2, 1 }), "CONFIG kodiert wie in der App");
            check(DeskProto.Wheel(-120, 0).SequenceEqual(new byte[] { 3, 0, 0, 0, 4, 0xFF, 0x88, 0, 0 }), "WHEEL kodiert wie in der App");

            // ---- a host and a simulated phone
            string dir = Path.Combine(Path.GetTempPath(), "droidlink-desktest-" + Remote.RandomHex(4));
            var hostLog = new List<string>();
            var host = new DeskHost(dir, 0, l => { lock (hostLog) hostLog.Add(l); }) { Discovery = false };
            host.Start();
            check(host.Port > 0 && host.Pin.Length == 6, "PC freigeben läuft (Port " + host.Port + ", Schlüssel " + Remote.ShortFingerprint(host.Fingerprint) + ")");
            string phoneId = Remote.RandomHex(8), token = null;
            try { HostPart(host, dir, phoneId, ref token, check, must, note); }
            catch (Exception e)
            {
                check(false, "PC freigeben: " + e.Message);
                lock (hostLog) foreach (var l in hostLog) note("Protokoll: " + l);
            }
            host.Dispose();

            HubPath(check);
            try { Directory.Delete(dir, true); } catch { }
        }

        static void HostPart(DeskHost host, string dir, string phoneId, ref string token, Action<bool, string> check, Action<bool, string> must, Action<string> note)
        {
            using (var c = Connect(host.Port))
            {
                Remote.WriteLine(c.Ssl, "DESK 1 " + phoneId + " - Test Phone");
                check(Remote.ReadLine(c.Ssl) == "PIN 5", "Ungekoppeltes Handy: der PC fragt nach der PIN");
                Remote.WriteLine(c.Ssl, "PIN 000000");
                check(Remote.ReadLine(c.Ssl) == "PIN 4", "Falsche PIN wird abgelehnt");
                Remote.WriteLine(c.Ssl, "PIN " + host.Pin);
                string ok = Remote.ReadLine(c.Ssl) ?? "";
                var op = ok.Split(' ');
                check(op.Length >= 4 && op[0] == "OK" && op[1] == host.PcId && op[2].Length == 48, "Richtige PIN: gekoppelt, mit Schlüssel für später (" + (op.Length > 1 ? op[0] + " " + op[1] : ok) + ")");
                if (op.Length >= 3) token = op[2];
                Session(c, check, must, note, true);
            }
            using (var c = Connect(host.Port))
            {
                Remote.WriteLine(c.Ssl, "DESK 1 " + phoneId + " " + token + " Test Phone");
                string ok = Remote.ReadLine(c.Ssl) ?? "";
                check(ok.StartsWith("OK " + host.PcId + " " + token + " "), "Gekoppeltes Handy kommt ohne PIN herein");
            }
            using (var c = Connect(host.Port))
            {
                Remote.WriteLine(c.Ssl, "DESK 1 " + phoneId + " " + Remote.RandomHex(24) + " Test Phone");
                check(Remote.ReadLine(c.Ssl) == "PIN 5", "Falscher Schlüssel: wieder die PIN");
            }
            var st = DeskHost.AdminCommand(dir, "STATUS");
            check(st.Any(x => x.StartsWith("SHARE " + host.Port + " " + host.Pin)) && st.Any(x => x.StartsWith("PHONE " + phoneId + " Test Phone")), "Status zeigt PIN und das gekoppelte Handy");
            check(DeskHost.AdminCommand(dir, "REMOVE " + phoneId).FirstOrDefault() == "OK", "Handy entfernen");
            using (var c = Connect(host.Port))
            {
                Remote.WriteLine(c.Ssl, "DESK 1 " + phoneId + " " + token + " Test Phone");
                check(Remote.ReadLine(c.Ssl) == "PIN 5", "Entferntes Handy braucht wieder die PIN");
            }
        }

        /// <summary>Pictures, cursor, input and sound of one session (the phone side, as Desk.kt does it).</summary>
        static void Session(Conn c, Action<bool, string> check, Action<bool, string> must, Action<string> note, bool input)
        {
            var s = c.Ssl;
            Write(s, DeskProto.Config(640, 60, 10, DeskProto.CodecOff, 0));
            Write(s, DeskProto.Ping(4711));
            int screenW = 0, screenH = 0, frames = 0, frameW = 0, frameH = 0, pong = 0;
            string info = null;
            byte[] assembling = null;
            var until = DateTime.UtcNow.AddSeconds(10);
            // No picture (locked, disconnected session): the PC says why, then nothing more comes until that changes.
            while (DateTime.UtcNow < until && (frames < 2 && info == null || pong == 0 || screenW == 0))
            {
                byte type;
                var p = DeskProto.Read(s, out type);
                if (p == null) break;
                if (type == DeskProto.SScreen) { screenW = DeskProto.U16(p, 0); screenH = DeskProto.U16(p, 2); }
                else if (type == DeskProto.SPong) pong = DeskProto.U32(p, 0);
                else if (type == DeskProto.SInfo && p[0] != DeskProto.InfoOk) info = Encoding.UTF8.GetString(p, 1, p.Length - 1);
                else if (type == DeskProto.SFrame)
                {
                    int seq = DeskProto.U32(p, 0), total = DeskProto.U32(p, 4), off = DeskProto.U32(p, 8);
                    if (off == 0) assembling = new byte[total];
                    if (assembling == null) continue;
                    Buffer.BlockCopy(p, 12, assembling, off, p.Length - 12);
                    if (off + p.Length - 12 == total)
                    {
                        using (var ms = new MemoryStream(assembling))
                        using (var bmp = new Bitmap(ms)) { frameW = bmp.Width; frameH = bmp.Height; }
                        frames++;
                        Write(s, DeskProto.Ack(seq));
                    }
                }
            }
            check(screenW > 0 && screenH > 0, "Bildschirmgröße gemeldet (" + screenW + "×" + screenH + ")");
            check(pong == 4711, "PING beantwortet");
            if (info != null) note("Der PC meldet: " + info);
            must(frames >= 1 && Math.Max(frameW, frameH) <= 640, "Bilder empfangen und dekodiert (" + frames + ", " + frameW + "×" + frameH + ", längste Seite ≤ 640)");
            if (!input || frames == 0) return;

            // Mouse: absolute and relative (the monitor shown is the main one).
            var m = DeskScreen.Monitors()[0];
            Write(s, DeskProto.Move(0.25, 0.75));
            Thread.Sleep(400);
            DeskScreen.POINT pt;
            DeskInput.GetCursorPos(out pt);
            int ex = m.X + (m.Width - 1) / 4, ey = m.Y + (m.Height - 1) * 3 / 4;
            must(Math.Abs(pt.X - ex) <= 2 && Math.Abs(pt.Y - ey) <= 2, "Maus an die gezeigte Stelle (" + pt.X + "," + pt.Y + ", erwartet " + ex + "," + ey + ")");
            Write(s, DeskProto.Rel(15, -10));
            Thread.Sleep(400);
            DeskScreen.POINT pt2;
            DeskInput.GetCursorPos(out pt2);
            must(pt2.X - pt.X == 15 && pt2.Y - pt.Y == -10, "Maus relativ bewegt (Touchpad: " + (pt2.X - pt.X) + "," + (pt2.Y - pt.Y) + ")");

            // Click into a text field and type (soft: a window may not come to the front on every machine).
            string typed = TypeIntoTestWindow(s, m);
            if (typed == "DroidLink äöß€ 123") check(true, "Klick und Text kommen im Fenster an: " + typed);
            else note("Text im Testfenster: „" + (typed ?? "(kein Fenster)") + "“ statt „DroidLink äöß€ 123“");

            // Sound: the PC plays a tone, the session should send it.
            Write(s, DeskProto.Config(640, 60, 10, DeskProto.CodecPcm, 0));
            PlayTone();
            int rate = 0, audioBytes = 0;
            string noSound = null;
            until = DateTime.UtcNow.AddSeconds(6);
            while (DateTime.UtcNow < until && (rate == 0 || audioBytes < 9600) && noSound == null)
            {
                byte type;
                var p = DeskProto.Read(s, out type);
                if (p == null) break;
                if (type == DeskProto.SAudioFmt) rate = DeskProto.U32(p, 0);
                else if (type == DeskProto.SAudio) audioBytes += p.Length;
                else if (type == DeskProto.SInfo && p[0] == DeskProto.InfoNoSound) noSound = Encoding.UTF8.GetString(p, 1, p.Length - 1);
                else if (type == DeskProto.SFrame && DeskProto.U32(p, 4) == DeskProto.U32(p, 8) + p.Length - 12) Write(s, DeskProto.Ack(DeskProto.U32(p, 0)));
            }
            if (noSound != null) note("Ton: " + noSound + " (auf dem CI-Rechner gibt es kein Ausgabegerät)");
            else check(rate > 0 && audioBytes > 0, "Ton vom PC kommt an (" + rate + " Hz, " + audioBytes + " Bytes)");
            Write(s, DeskProto.Config(640, 60, 10, DeskProto.CodecOff, 0));
        }

        static string TypeIntoTestWindow(SslStream s, Rectangle m)
        {
            Form form = null;
            TextBox box = null;
            var shown = new ManualResetEvent(false);
            var t = new Thread(() =>
            {
                form = new Form { Text = "DroidLink Test", StartPosition = FormStartPosition.Manual, TopMost = true, Width = 420, Height = 160, Location = new Point(m.X + 40, m.Y + 40) };
                box = new TextBox { Dock = DockStyle.Fill, Multiline = true };
                form.Controls.Add(box);
                form.Shown += (a, b) => shown.Set();
                Application.Run(form);
            });
            t.SetApartmentState(ApartmentState.STA);
            t.IsBackground = true;
            t.Start();
            if (!shown.WaitOne(5000)) return null;
            Thread.Sleep(300);
            Rectangle r = Rectangle.Empty;
            form.Invoke(new Action(() => r = box.RectangleToScreen(box.ClientRectangle)));
            double x = (r.X + r.Width / 2.0 - m.X) / (m.Width - 1), y = (r.Y + r.Height / 2.0 - m.Y) / (m.Height - 1);
            Write(s, DeskProto.Move(x, y));
            Write(s, DeskProto.Button(0, true));
            Write(s, DeskProto.Button(0, false));
            Thread.Sleep(500);
            Write(s, DeskProto.Text("DroidLink äöß€ 123"));
            Thread.Sleep(800);
            string text = null;
            form.Invoke(new Action(() => text = box.Text));
            form.BeginInvoke(new Action(form.Close));
            return text;
        }

        static void PlayTone()
        {
            try
            {
                int rate = 48000, n = rate * 2;
                var ms = new MemoryStream();
                var w = new BinaryWriter(ms);
                w.Write(Encoding.ASCII.GetBytes("RIFF")); w.Write(36 + n * 4); w.Write(Encoding.ASCII.GetBytes("WAVEfmt "));
                w.Write(16); w.Write((short)1); w.Write((short)2); w.Write(rate); w.Write(rate * 4); w.Write((short)4); w.Write((short)16);
                w.Write(Encoding.ASCII.GetBytes("data")); w.Write(n * 4);
                for (int i = 0; i < n; i++) { short v = (short)(8000 * Math.Sin(2 * Math.PI * 440 * i / rate)); w.Write(v); w.Write(v); }
                ms.Position = 0;
                new System.Media.SoundPlayer(ms).Play();
            }
            catch { }
        }

        /// <summary>"PC steuern" through a hub: HOST from this PC, DESKS and DESK from an approved phone, TLS inside.</summary>
        static void HubPath(Action<bool, string> check)
        {
            string hubDir = Path.Combine(Path.GetTempPath(), "droidlink-deskhub-" + Remote.RandomHex(4));
            string deskDir = Path.Combine(Path.GetTempPath(), "droidlink-deskhost-" + Remote.RandomHex(4));
            var hub = new Hub(hubDir, 0, null) { FirstPort = Remote.FirstLocalPort + 2000 };
            hub.Start();
            string phoneId = Remote.RandomHex(8), phoneSecret = Remote.RandomHex(16), code = null;
            var online = new ManualResetEvent(false);
            var pendingSeen = new ManualResetEvent(false);
            Func<Conn> hubConn = () => Connect(hub.Port);
            Conn ctl = null;
            new Thread(() =>
            {
                try
                {
                    ctl = hubConn();
                    Remote.WriteLine(ctl.Ssl, "PHONE 1 " + phoneId + " " + phoneSecret + " Test Phone");
                    string l;
                    while ((l = Remote.ReadLine(ctl.Ssl)) != null)
                    {
                        if (l.StartsWith("PENDING ")) { code = l.Substring(8); pendingSeen.Set(); }
                        else if (l.StartsWith("OK ")) online.Set();
                        else if (l == "PING") Remote.WriteLine(ctl.Ssl, "PONG");
                    }
                }
                catch { }
            }) { IsBackground = true }.Start();
            pendingSeen.WaitOne(10000);
            Hub.AdminCommand(hubDir, "APPROVE " + code);
            check(online.WaitOne(10000), "Fernzugriff: Test-Handy am Server freigegeben");

            var desk = new DeskHost(deskDir, 0, null)
            {
                Discovery = false, HubAddress = "127.0.0.1:" + hub.Port, HubLocal = true, HubId = Remote.RandomHex(8), HubSecret = Remote.RandomHex(16),
            };
            desk.Start();
            var until = DateTime.UtcNow.AddSeconds(15);
            while (DateTime.UtcNow < until && desk.HubState != "verbunden") Thread.Sleep(200);
            check(desk.HubState == "verbunden" && hub.StatusLines().Any(x => x.StartsWith("HOST " + desk.HubId + " 1 ")), "PC meldet sich beim Server für „PC steuern“ an (" + desk.HubState + ")");

            var list = new List<string>();
            using (var c = hubConn())
            {
                Remote.WriteLine(c.Ssl, "DESKS 1 " + phoneId + " " + phoneSecret);
                string l;
                while ((l = Remote.ReadLine(c.Ssl)) != null && l != "END") list.Add(l);
            }
            check(list.Count == 1 && list[0].StartsWith("HOST " + desk.HubId + " " + desk.PcId + " "), "Handy sieht den PC in der Liste des Servers (" + string.Join(" | ", list) + ")");
            using (var c = hubConn())
            {
                Remote.WriteLine(c.Ssl, "DESKS 1 " + Remote.RandomHex(8) + " " + phoneSecret);
                check((Remote.ReadLine(c.Ssl) ?? "").StartsWith("ERR"), "Unbekanntes Handy bekommt keine Liste");
            }
            using (var c = hubConn())
            {
                Remote.WriteLine(c.Ssl, "DESK 1 " + phoneId + " " + phoneSecret + " " + desk.HubId);
                string r = Remote.ReadLine(c.Ssl);
                check(r == "OK", "Server verbindet das Handy mit dem PC (" + r + ")");
                if (r == "OK")
                {
                    using (var inner = new SslStream(c.Ssl, true, (a, b, cc, d) => true))
                    {
                        inner.AuthenticateAsClient("pc", null, SslProtocols.Tls12, false);
                        Remote.WriteLine(inner, "DESK 1 " + phoneId + " - Test Phone");
                        check(Remote.ReadLine(inner) == "PIN 5", "Über den Server: TLS mit dem PC, der nach der PIN fragt");
                        Remote.WriteLine(inner, "PIN " + desk.Pin);
                        string ok = Remote.ReadLine(inner) ?? "";
                        check(ok.StartsWith("OK " + desk.PcId + " "), "Über den Server gekoppelt");
                        Write(inner, DeskProto.Config(320, 50, 5, 0, 0));
                        byte type = 0;
                        var p = DeskProto.Read(inner, out type);
                        check(p != null && (type == DeskProto.SScreen || type == DeskProto.SInfo), "Über den Server kommen Nachrichten vom PC an (Typ " + type + ")");
                    }
                }
            }
            desk.Dispose();
            if (ctl != null) ctl.Dispose();
            hub.Dispose();
            try { Directory.Delete(hubDir, true); } catch { }
            try { Directory.Delete(deskDir, true); } catch { }
        }
    }
}
