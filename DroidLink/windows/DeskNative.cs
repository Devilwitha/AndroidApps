// DroidLink – "PC steuern", the Windows side of it: screen pictures (GDI), input (SendInput) and the PC's sound
// (WASAPI loopback). Written for the C# 5 compiler of the .NET Framework (no newer syntax).

using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace DroidLink
{
    /// <summary>Pictures of one monitor, scaled down in one step (StretchBlt) into a DIB that also feeds the JPEG encoder.</summary>
    class DeskScreen : IDisposable
    {
        [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X, Y; }
        [StructLayout(LayoutKind.Sequential)] struct RECT { public int Left, Top, Right, Bottom; }
        [StructLayout(LayoutKind.Sequential)] struct MONITORINFO { public int cbSize; public RECT rcMonitor, rcWork; public int dwFlags; }
        [StructLayout(LayoutKind.Sequential)] struct CURSORINFO { public int cbSize, flags; public IntPtr hCursor; public POINT pt; }
        [StructLayout(LayoutKind.Sequential)] struct ICONINFO { public bool fIcon; public int xHotspot, yHotspot; public IntPtr hbmMask, hbmColor; }
        [StructLayout(LayoutKind.Sequential)]
        struct BITMAPINFOHEADER
        {
            public int biSize, biWidth, biHeight;
            public short biPlanes, biBitCount;
            public int biCompression, biSizeImage, biXPelsPerMeter, biYPelsPerMeter, biClrUsed, biClrImportant;
        }

        delegate bool MonitorEnumProc(IntPtr monitor, IntPtr hdc, IntPtr rect, IntPtr data);

        [DllImport("user32.dll")] static extern bool EnumDisplayMonitors(IntPtr hdc, IntPtr clip, MonitorEnumProc proc, IntPtr data);
        [DllImport("user32.dll")] static extern bool GetMonitorInfo(IntPtr monitor, ref MONITORINFO mi);
        [DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr hwnd);
        [DllImport("user32.dll")] static extern int ReleaseDC(IntPtr hwnd, IntPtr hdc);
        [DllImport("gdi32.dll")] static extern IntPtr CreateCompatibleDC(IntPtr hdc);
        [DllImport("gdi32.dll")] static extern bool DeleteDC(IntPtr hdc);
        [DllImport("gdi32.dll")] static extern IntPtr SelectObject(IntPtr hdc, IntPtr obj);
        [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr obj);
        [DllImport("gdi32.dll")] static extern IntPtr CreateDIBSection(IntPtr hdc, ref BITMAPINFOHEADER bmi, int usage, out IntPtr bits, IntPtr section, int offset);
        [DllImport("gdi32.dll", SetLastError = true)] static extern bool BitBlt(IntPtr dst, int x, int y, int w, int h, IntPtr src, int sx, int sy, int rop);
        [DllImport("gdi32.dll", SetLastError = true)] static extern bool StretchBlt(IntPtr dst, int x, int y, int w, int h, IntPtr src, int sx, int sy, int sw, int sh, int rop);
        [DllImport("gdi32.dll")] static extern int SetStretchBltMode(IntPtr hdc, int mode);
        [DllImport("gdi32.dll")] static extern bool SetBrushOrgEx(IntPtr hdc, int x, int y, IntPtr old);
        [DllImport("gdi32.dll")] static extern bool GdiFlush();
        [DllImport("user32.dll")] static extern bool GetCursorInfo(ref CURSORINFO ci);
        [DllImport("user32.dll")] static extern bool GetIconInfo(IntPtr icon, out ICONINFO ii);
        [DllImport("user32.dll")] static extern bool DrawIconEx(IntPtr hdc, int x, int y, IntPtr icon, int cx, int cy, int step, IntPtr brush, int flags);
        [DllImport("user32.dll")] static extern int GetSystemMetrics(int index);
        [DllImport("msvcrt.dll", CallingConvention = CallingConvention.Cdecl)] static extern int memcmp(byte[] a, byte[] b, UIntPtr count);
        [DllImport("wtsapi32.dll")] static extern bool WTSQuerySessionInformation(IntPtr server, int session, int infoClass, out IntPtr buffer, out int bytes);
        [DllImport("wtsapi32.dll")] static extern void WTSFreeMemory(IntPtr p);
        [DllImport("user32.dll", SetLastError = true)] static extern IntPtr OpenInputDesktop(int flags, bool inherit, int access);
        [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr desktop);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool GetUserObjectInformation(IntPtr obj, int index, StringBuilder info, int length, out int needed);

        const int SRCCOPY = 0x00CC0020, HALFTONE = 4, DI_NORMAL = 3;

        IntPtr memDc, dib, oldBitmap, bits;
        int width, height;

        public IntPtr Bits { get { return bits; } }

        /// <summary>All monitors in physical pixels (the program is per-monitor DPI aware), the main monitor first.</summary>
        public static Rectangle[] Monitors()
        {
            var list = new List<KeyValuePair<Rectangle, bool>>();
            EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, (mon, hdc, r, d) =>
            {
                var mi = new MONITORINFO { cbSize = Marshal.SizeOf(typeof(MONITORINFO)) };
                if (GetMonitorInfo(mon, ref mi))
                    list.Add(new KeyValuePair<Rectangle, bool>(Rectangle.FromLTRB(mi.rcMonitor.Left, mi.rcMonitor.Top, mi.rcMonitor.Right, mi.rcMonitor.Bottom), (mi.dwFlags & 1) != 0));
                return true;
            }, IntPtr.Zero);
            var all = list.OrderByDescending(x => x.Value).ThenBy(x => x.Key.X).ThenBy(x => x.Key.Y).Select(x => x.Key).Where(r => r.Width > 0 && r.Height > 0).ToArray();
            return all.Length > 0 ? all : new[] { new Rectangle(0, 0, Math.Max(640, GetSystemMetrics(0)), Math.Max(480, GetSystemMetrics(1))) };
        }

        void Alloc(int w, int h)
        {
            Free();
            memDc = CreateCompatibleDC(IntPtr.Zero);
            var bmi = new BITMAPINFOHEADER { biSize = 40, biWidth = w, biHeight = -h, biPlanes = 1, biBitCount = 32 };
            dib = CreateDIBSection(memDc, ref bmi, 0, out bits, IntPtr.Zero, 0);
            if (dib == IntPtr.Zero) throw new Exception("Kein Speicher für das Bild (" + w + "×" + h + ")");
            oldBitmap = SelectObject(memDc, dib);
            width = w;
            height = h;
        }

        void Free()
        {
            if (memDc != IntPtr.Zero)
            {
                SelectObject(memDc, oldBitmap);
                DeleteDC(memDc);
                memDc = IntPtr.Zero;
            }
            if (dib != IntPtr.Zero) { DeleteObject(dib); dib = IntPtr.Zero; }
            bits = IntPtr.Zero;
        }

        public void Dispose() { Free(); }

        /// <summary>Monitor <paramref name="m"/> scaled to <paramref name="w"/>×<paramref name="h"/>, with the mouse pointer.</summary>
        public bool Grab(Rectangle m, int w, int h, out string error)
        {
            error = null;
            if (w != width || h != height || memDc == IntPtr.Zero) Alloc(w, h);
            IntPtr screen = GetDC(IntPtr.Zero);
            if (screen == IntPtr.Zero) { error = "kein Bildschirm"; return false; }
            bool ok;
            try
            {
                if (w == m.Width && h == m.Height) ok = BitBlt(memDc, 0, 0, w, h, screen, m.X, m.Y, SRCCOPY);
                else
                {
                    SetStretchBltMode(memDc, HALFTONE);
                    SetBrushOrgEx(memDc, 0, 0, IntPtr.Zero);
                    ok = StretchBlt(memDc, 0, 0, w, h, screen, m.X, m.Y, m.Width, m.Height, SRCCOPY);
                }
                if (!ok) error = new Win32Exception(Marshal.GetLastWin32Error()).Message;
            }
            finally { ReleaseDC(IntPtr.Zero, screen); }
            if (ok) DrawCursor(m, w, h);
            GdiFlush();
            return ok;
        }

        void DrawCursor(Rectangle m, int w, int h)
        {
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
            if (!GetCursorInfo(ref ci) || (ci.flags & 1) == 0 || ci.hCursor == IntPtr.Zero) return;
            int hx = 0, hy = 0;
            ICONINFO ii;
            if (GetIconInfo(ci.hCursor, out ii))
            {
                hx = ii.xHotspot;
                hy = ii.yHotspot;
                if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
            }
            double sx = (double)w / m.Width, sy = (double)h / m.Height;
            int native = Math.Max(16, GetSystemMetrics(13)); // SM_CXCURSOR
            int size = Math.Max(16, (int)Math.Round(native * sx));
            double k = (double)size / native;
            DrawIconEx(memDc, (int)Math.Round((ci.pt.X - m.X) * sx - hx * k), (int)Math.Round((ci.pt.Y - m.Y) * sy - hy * k), ci.hCursor, size, size, 0, IntPtr.Zero, DI_NORMAL);
        }

        /// <summary>The DIB as a bitmap (shares the memory; dispose it before the next <see cref="Grab"/>).</summary>
        public Bitmap Bitmap() { return new Bitmap(width, height, width * 4, PixelFormat.Format32bppRgb, bits); }

        /// <summary>Mouse pointer within monitor <paramref name="m"/>, 0..65535; false if hidden or on another monitor.</summary>
        public static bool CursorIn(Rectangle m, out int x, out int y)
        {
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
            x = y = 0;
            if (!GetCursorInfo(ref ci)) return false;
            int px = Math.Max(m.Left, Math.Min(m.Right - 1, ci.pt.X)), py = Math.Max(m.Top, Math.Min(m.Bottom - 1, ci.pt.Y));
            x = (int)((long)(px - m.X) * 65535 / Math.Max(1, m.Width - 1));
            y = (int)((long)(py - m.Y) * 65535 / Math.Max(1, m.Height - 1));
            return (ci.flags & 1) != 0 && m.Contains(ci.pt.X, ci.pt.Y);
        }

        public static bool Same(byte[] a, byte[] b) { return a.Length == b.Length && memcmp(a, b, (UIntPtr)a.Length) == 0; }

        /// <summary>WTS_CONNECTSTATE_CLASS of this Windows session (0 active, 4 disconnected), -1 if unknown.</summary>
        public static int ConnectState()
        {
            IntPtr buf;
            int n;
            if (!WTSQuerySessionInformation(IntPtr.Zero, -1, 8, out buf, out n)) return -1;
            try { return Marshal.ReadInt32(buf); }
            finally { WTSFreeMemory(buf); }
        }

        /// <summary>Why there can be no picture right now (INFO code and text), or InfoOk.</summary>
        public static byte Problem(out string text)
        {
            if (ConnectState() == 4)
            {
                text = "Die Windows-Sitzung ist getrennt (Remotedesktop geschlossen). „Bildschirm wecken“ holt sie an die Konsole des PCs, dann gibt es wieder ein Bild.";
                return DeskProto.InfoDisconnected;
            }
            IntPtr d = OpenInputDesktop(0, false, 0x0001); // DESKTOP_READOBJECTS
            if (d == IntPtr.Zero)
            {
                if (Marshal.GetLastWin32Error() == 5)
                {
                    text = "Der PC ist gesperrt oder zeigt eine Windows-Sicherheitsabfrage – die lässt sich von hier nicht bedienen.";
                    return DeskProto.InfoLocked;
                }
                text = null;
                return DeskProto.InfoOk;
            }
            try
            {
                var sb = new StringBuilder(64);
                int need;
                if (GetUserObjectInformation(d, 2, sb, sb.Capacity * 2, out need) && sb.Length > 0 && !string.Equals(sb.ToString(), "Default", StringComparison.OrdinalIgnoreCase))
                {
                    text = "Der PC ist gesperrt oder zeigt eine Windows-Sicherheitsabfrage – die lässt sich von hier nicht bedienen.";
                    return DeskProto.InfoLocked;
                }
            }
            finally { CloseDesktop(d); }
            text = null;
            return DeskProto.InfoOk;
        }

        /// <summary>
        /// A disconnected remote desktop session has no picture. tscon moves it to the PC's console, where it keeps
        /// drawing (needs administrator rights; a new remote desktop connection takes it back).
        /// </summary>
        public static string MoveSessionToConsole()
        {
            if (ConnectState() != 4) return "✗ Die Sitzung ist nicht getrennt – nichts zu tun.";
            int sid = Process.GetCurrentProcess().SessionId;
            string sys = Environment.GetFolderPath(Environment.SpecialFolder.Windows);
            string tscon = Path.Combine(sys, "Sysnative", "tscon.exe");
            if (!File.Exists(tscon)) tscon = Path.Combine(sys, "System32", "tscon.exe");
            if (!File.Exists(tscon)) return "✗ tscon.exe fehlt auf diesem PC (Windows Home?).";
            var r = Tools.Run(tscon, sid + " /dest:console", 20000);
            if (r.Ok) return "✓ Die Sitzung läuft jetzt an der Konsole des PCs – das Bild kommt gleich.";
            string o = (r.Output ?? "").Trim();
            if (o.IndexOf("verweigert", StringComparison.OrdinalIgnoreCase) >= 0 || o.IndexOf("denied", StringComparison.OrdinalIgnoreCase) >= 0 || r.ExitCode == 5)
                return "✗ tscon: Zugriff verweigert – „PC freigeben“ braucht dafür Administratorrechte.";
            return "✗ tscon: " + (o.Length > 0 ? o : "Fehler " + r.ExitCode);
        }
    }

    /// <summary>Mouse and keyboard as if they were attached to this PC (SendInput).</summary>
    static class DeskInput
    {
        [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx, dy, mouseData, dwFlags, time; public IntPtr dwExtraInfo; }
        [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk, wScan; public int dwFlags, time; public IntPtr dwExtraInfo; }
        [StructLayout(LayoutKind.Explicit)] struct InputUnion { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
        [StructLayout(LayoutKind.Sequential)] struct INPUT { public int type; public InputUnion u; }

        [DllImport("user32.dll", SetLastError = true)] static extern int SendInput(int count, INPUT[] inputs, int size);
        [DllImport("user32.dll")] static extern int GetSystemMetrics(int index);
        [DllImport("user32.dll")] public static extern bool GetCursorPos(out DeskScreen.POINT p);
        [DllImport("user32.dll")] static extern int MapVirtualKey(int code, int type);
        [DllImport("user32.dll")] public static extern bool LockWorkStation();

        const int MOVE = 0x0001, ABSOLUTE = 0x8000, VIRTUALDESK = 0x4000, WHEEL = 0x0800, HWHEEL = 0x1000;
        const int KEYUP = 0x0002, UNICODE = 0x0004, EXTENDED = 0x0001;

        static readonly HashSet<int> Extended = new HashSet<int>
        {
            0x03, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D, 0x6F, 0x90, 0xA3, 0xA5,
            0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xAB, 0xAC, 0xAD, 0xAE, 0xAF, 0xB0, 0xB1, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7,
        };

        /// <summary>Number of events Windows accepted last (0 = blocked, e.g. a window with administrator rights in front).</summary>
        public static int LastAccepted;

        static void Send(params INPUT[] inputs)
        {
            LastAccepted = SendInput(inputs.Length, inputs, Marshal.SizeOf(typeof(INPUT)));
        }

        static INPUT Mouse(int flags, int dx, int dy, int data)
        {
            var i = new INPUT { type = 0 };
            i.u.mi = new MOUSEINPUT { dx = dx, dy = dy, mouseData = data, dwFlags = flags };
            return i;
        }

        static INPUT KeyInput(int vk, int scan, int flags)
        {
            var i = new INPUT { type = 1 };
            i.u.ki = new KEYBDINPUT { wVk = (ushort)vk, wScan = (ushort)scan, dwFlags = flags };
            return i;
        }

        public static void MoveTo(int x, int y)
        {
            int vx = GetSystemMetrics(76), vy = GetSystemMetrics(77), vw = Math.Max(2, GetSystemMetrics(78)), vh = Math.Max(2, GetSystemMetrics(79));
            x = Math.Max(vx, Math.Min(vx + vw - 1, x));
            y = Math.Max(vy, Math.Min(vy + vh - 1, y));
            int nx = (int)Math.Round((x - vx) * 65535.0 / (vw - 1)), ny = (int)Math.Round((y - vy) * 65535.0 / (vh - 1));
            Send(Mouse(MOVE | ABSOLUTE | VIRTUALDESK, nx, ny, 0));
        }

        public static void MoveBy(int dx, int dy)
        {
            DeskScreen.POINT p;
            if (!GetCursorPos(out p)) return;
            MoveTo(p.X + dx, p.Y + dy);
        }

        public static void Button(int button, bool down)
        {
            int f = button == 0 ? (down ? 0x0002 : 0x0004) : button == 1 ? (down ? 0x0008 : 0x0010) : (down ? 0x0020 : 0x0040);
            Send(Mouse(f, 0, 0, 0));
        }

        public static void Wheel(int vertical, int horizontal)
        {
            if (vertical != 0) Send(Mouse(WHEEL, 0, 0, vertical));
            if (horizontal != 0) Send(Mouse(HWHEEL, 0, 0, horizontal));
        }

        public static void Key(int vk, bool down)
        {
            if (vk <= 0 || vk > 0xFE) return;
            Send(KeyInput(vk, MapVirtualKey(vk, 0), (down ? 0 : KEYUP) | (Extended.Contains(vk) ? EXTENDED : 0)));
        }

        /// <summary>Text as Unicode characters, independent of the keyboard layout; line breaks and tabs as keys.</summary>
        public static void Text(string text)
        {
            var list = new List<INPUT>();
            foreach (char c in (text ?? "").Replace("\r\n", "\n"))
            {
                int vk = c == '\n' || c == '\r' ? 0x0D : c == '\t' ? 0x09 : c == '\b' ? 0x08 : 0;
                if (vk != 0)
                {
                    list.Add(KeyInput(vk, MapVirtualKey(vk, 0), 0));
                    list.Add(KeyInput(vk, MapVirtualKey(vk, 0), KEYUP));
                    continue;
                }
                if (char.IsControl(c)) continue;
                list.Add(KeyInput(0, c, UNICODE));
                list.Add(KeyInput(0, c, UNICODE | KEYUP));
            }
            if (list.Count > 0) Send(list.ToArray());
        }
    }

    /// <summary>
    /// What the PC plays ("loopback" of the default output device, WASAPI shared mode): interleaved stereo 16-bit
    /// samples in small pieces (~10 ms). Starts again on its own when the output device changes.
    /// </summary>
    class LoopbackAudio : IDisposable
    {
        [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorCom { }

        [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDeviceEnumerator
        {
            [PreserveSig] int EnumAudioEndpoints(int dataFlow, int stateMask, out IntPtr devices);
            [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
        }

        [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDevice
        {
            [PreserveSig] int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
        }

        [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioClient
        {
            [PreserveSig] int Initialize(int shareMode, int streamFlags, long bufferDuration, long periodicity, IntPtr format, IntPtr sessionGuid);
            [PreserveSig] int GetBufferSize(out int frames);
            [PreserveSig] int GetStreamLatency(out long latency);
            [PreserveSig] int GetCurrentPadding(out int padding);
            [PreserveSig] int IsFormatSupported(int shareMode, IntPtr format, out IntPtr closest);
            [PreserveSig] int GetMixFormat(out IntPtr format);
            [PreserveSig] int GetDevicePeriod(out long defaultPeriod, out long minimumPeriod);
            [PreserveSig] int Start();
            [PreserveSig] int Stop();
            [PreserveSig] int Reset();
            [PreserveSig] int SetEventHandle(IntPtr handle);
            [PreserveSig] int GetService(ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object service);
        }

        [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IAudioCaptureClient
        {
            [PreserveSig] int GetBuffer(out IntPtr data, out int frames, out int flags, out long devicePosition, out long qpcPosition);
            [PreserveSig] int ReleaseBuffer(int frames);
            [PreserveSig] int GetNextPacketSize(out int frames);
        }

        static readonly Guid FloatFormat = new Guid("00000003-0000-0010-8000-00aa00389b71");
        static readonly Guid PcmFormat = new Guid("00000001-0000-0010-8000-00aa00389b71");

        readonly Action<short[], int, int> onData;
        readonly ManualResetEvent ready = new ManualResetEvent(false);
        volatile bool stop;
        bool started;
        string initError;
        Thread thread;

        LoopbackAudio(Action<short[], int, int> onData) { this.onData = onData; }

        /// <summary>Starts the capture; null with <paramref name="error"/> if there is no sound (no output device …).</summary>
        public static LoopbackAudio Start(Action<short[], int, int> onData, out string error)
        {
            var a = new LoopbackAudio(onData);
            a.thread = new Thread(a.Loop) { IsBackground = true, Name = "desk-audio" };
            a.thread.SetApartmentState(ApartmentState.MTA);
            a.thread.Start();
            if (!a.ready.WaitOne(8000)) { a.Dispose(); error = "die Tonaufnahme startet nicht"; return null; }
            if (!a.started) { error = a.initError; a.Dispose(); return null; }
            error = null;
            return a;
        }

        public void Dispose()
        {
            stop = true;
            if (thread != null && thread != Thread.CurrentThread) thread.Join(2000);
        }

        void Loop()
        {
            while (!stop)
            {
                try { Capture(); }
                catch (Exception e)
                {
                    if (!started)
                    {
                        initError = e.Message;
                        ready.Set();
                        return;
                    }
                }
                if (stop) return;
                Thread.Sleep(1000); // output device changed or gone: start again with the new default device
            }
        }

        static void Check(int hr, string what)
        {
            if (hr == 0) return;
            if ((uint)hr == 0x80070490) throw new Exception("kein Ausgabegerät (Lautsprecher/Kopfhörer) gefunden");
            throw new Exception(what + " (0x" + hr.ToString("X8") + ")");
        }

        void Capture()
        {
            IMMDeviceEnumerator en = null;
            IMMDevice dev = null;
            IAudioClient client = null;
            IAudioCaptureClient cap = null;
            IntPtr fmt = IntPtr.Zero;
            try
            {
                en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
                Check(en.GetDefaultAudioEndpoint(0, 1, out dev), "Ausgabegerät"); // eRender, eMultimedia
                var iid = typeof(IAudioClient).GUID;
                object o;
                Check(dev.Activate(ref iid, 23, IntPtr.Zero, out o), "Tonausgabe öffnen");
                client = (IAudioClient)o;
                Check(client.GetMixFormat(out fmt), "Tonformat");
                int tag = Marshal.ReadInt16(fmt, 0) & 0xFFFF, channels = Marshal.ReadInt16(fmt, 2), rate = Marshal.ReadInt32(fmt, 4);
                int blockAlign = Marshal.ReadInt16(fmt, 12), bits = Marshal.ReadInt16(fmt, 14);
                bool isFloat = tag == 3;
                if (tag == 0xFFFE)
                {
                    var sub = new byte[16];
                    Marshal.Copy(fmt + 24, sub, 0, 16);
                    var g = new Guid(sub);
                    isFloat = g == FloatFormat;
                    if (!isFloat && g != PcmFormat) throw new Exception("Tonformat nicht unterstützt");
                }
                if (channels < 1 || isFloat && bits != 32 || !isFloat && bits != 16 && bits != 24 && bits != 32)
                    throw new Exception("Tonformat " + bits + " Bit / " + channels + " Kanäle nicht unterstützt");
                Check(client.Initialize(0, 0x00020000, 2000000, 0, fmt, IntPtr.Zero), "Tonaufnahme starten"); // shared, loopback, 200 ms
                var iidc = typeof(IAudioCaptureClient).GUID;
                object so;
                Check(client.GetService(ref iidc, out so), "Tonaufnahme");
                cap = (IAudioCaptureClient)so;
                Check(client.Start(), "Tonaufnahme starten");
                bool halve = rate >= 88200;
                int outRate = halve ? rate / 2 : rate, bytesPer = bits / 8;
                if (!started) { started = true; ready.Set(); }

                var raw = new byte[0];
                var pcm = new short[0];
                var frameL = new float[0];
                var frameR = new float[0];
                while (!stop)
                {
                    Thread.Sleep(10);
                    int packet;
                    Check(cap.GetNextPacketSize(out packet), "Ton lesen");
                    while (packet > 0 && !stop)
                    {
                        IntPtr data;
                        int frames, flags;
                        long p1, p2;
                        Check(cap.GetBuffer(out data, out frames, out flags, out p1, out p2), "Ton lesen");
                        int bytes = frames * blockAlign;
                        if (raw.Length < bytes) raw = new byte[bytes];
                        bool silent = (flags & 2) != 0;
                        if (!silent && bytes > 0) Marshal.Copy(data, raw, 0, bytes);
                        cap.ReleaseBuffer(frames);
                        if (frameL.Length < frames) { frameL = new float[frames]; frameR = new float[frames]; }
                        for (int i = 0; i < frames; i++)
                        {
                            if (silent) { frameL[i] = frameR[i] = 0; continue; }
                            int o0 = i * blockAlign;
                            float a = Sample(raw, o0, isFloat, bytesPer);
                            float b = channels > 1 ? Sample(raw, o0 + bytesPer, isFloat, bytesPer) : a;
                            if (channels >= 3)
                            {
                                // 5.1/7.1: centre (dialogue) and the rear/side channels into both sides
                                float c = Sample(raw, o0 + 2 * bytesPer, isFloat, bytesPer);
                                float bl = channels >= 6 ? Sample(raw, o0 + 4 * bytesPer, isFloat, bytesPer) : 0;
                                float br = channels >= 6 ? Sample(raw, o0 + 5 * bytesPer, isFloat, bytesPer) : 0;
                                a = (a + 0.7f * c + 0.5f * bl) * 0.6f;
                                b = (b + 0.7f * c + 0.5f * br) * 0.6f;
                            }
                            frameL[i] = a;
                            frameR[i] = b;
                        }
                        int outFrames = halve ? frames / 2 : frames;
                        if (pcm.Length < outFrames * 2) pcm = new short[outFrames * 2];
                        for (int i = 0; i < outFrames; i++)
                        {
                            float l = halve ? (frameL[2 * i] + frameL[2 * i + 1]) * 0.5f : frameL[i];
                            float r = halve ? (frameR[2 * i] + frameR[2 * i + 1]) * 0.5f : frameR[i];
                            pcm[2 * i] = ToShort(l);
                            pcm[2 * i + 1] = ToShort(r);
                        }
                        if (outFrames > 0) onData(pcm, outFrames, outRate);
                        Check(cap.GetNextPacketSize(out packet), "Ton lesen");
                    }
                }
                client.Stop();
            }
            finally
            {
                if (fmt != IntPtr.Zero) Marshal.FreeCoTaskMem(fmt);
                foreach (var c in new object[] { cap, client, dev, en }) if (c != null) try { Marshal.ReleaseComObject(c); } catch { }
            }
        }

        static float Sample(byte[] b, int o, bool isFloat, int bytes)
        {
            if (isFloat) return BitConverter.ToSingle(b, o);
            if (bytes == 2) return BitConverter.ToInt16(b, o) / 32768f;
            if (bytes == 3) return ((b[o] | b[o + 1] << 8 | (sbyte)b[o + 2] << 16)) / 8388608f;
            return BitConverter.ToInt32(b, o) / 2147483648f;
        }

        static short ToShort(float v)
        {
            int s = (int)Math.Round(v * 32767f);
            return (short)(s > 32767 ? 32767 : s < -32768 ? -32768 : s);
        }
    }
}
