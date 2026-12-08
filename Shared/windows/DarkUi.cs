// Dark, modern look for the Windows programs (DroidLink.exe, DroidSetup.exe) in the colours of the Android apps.
// Compiled into both programs by their build.cmd. C# 5 (csc of the .NET Framework): no string interpolation,
// no ?. operator, no expression-bodied members.
//
// Theme.Apply(form) dresses a whole window (also controls added later). The own controls (DarkButton, DarkCheck,
// DarkRadio, DarkCombo, DarkList, CardPanel, AppHeader, DarkTabs) paint themselves; DarkMessage replaces MessageBox.
using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace Bollshii.Ui
{
    public enum ButtonKind { Normal, Primary, Danger }

    /// <summary>Colours, sizes and the function that dresses a whole window.</summary>
    public static class Theme
    {
        public static readonly Color Bg = Color.FromArgb(15, 16, 22);
        public static readonly Color Card = Color.FromArgb(25, 27, 36);
        public static readonly Color CardEdge = Color.FromArgb(37, 40, 54);
        public static readonly Color Input = Color.FromArgb(35, 38, 52);
        public static readonly Color Hover = Color.FromArgb(47, 51, 69);
        public static readonly Color Pressed = Color.FromArgb(58, 63, 85);
        public static readonly Color Border = Color.FromArgb(55, 59, 79);
        public static readonly Color Terminal = Color.FromArgb(11, 12, 17);
        public static readonly Color Text = Color.FromArgb(232, 232, 240);
        public static readonly Color Dim = Color.FromArgb(150, 153, 172);
        public static readonly Color Disabled = Color.FromArgb(92, 95, 114);
        public static readonly Color Accent = Color.FromArgb(140, 124, 255);
        public static readonly Color AccentHover = Color.FromArgb(162, 149, 255);
        public static readonly Color AccentPressed = Color.FromArgb(118, 102, 235);
        public static readonly Color OnAccent = Color.FromArgb(20, 16, 46);
        public static readonly Color Teal = Color.FromArgb(94, 211, 180);
        public static readonly Color Success = Color.FromArgb(76, 208, 125);
        public static readonly Color Danger = Color.FromArgb(229, 72, 77);
        public static readonly Color DangerText = Color.FromArgb(255, 122, 122);
        public static readonly Color Warning = Color.FromArgb(240, 180, 80);

        static float dpi;
        static readonly ConditionalWeakTable<Control, object> styled = new ConditionalWeakTable<Control, object>();

        /// <summary>Pixels for the screen DPI (the programs are DPI aware).</summary>
        public static int Px(int v)
        {
            if (dpi <= 0)
            {
                try { using (var g = Graphics.FromHwnd(IntPtr.Zero)) dpi = g.DpiX / 96f; }
                catch { dpi = 1; }
            }
            return (int)Math.Round(v * dpi);
        }

        public static Font Font(float size, FontStyle style = FontStyle.Regular)
        {
            return new Font("Segoe UI", size, style);
        }

        public static Font Semibold(float size)
        {
            var f = new Font("Segoe UI Semibold", size);
            return f.Name == "Segoe UI Semibold" ? f : new Font("Segoe UI", size, FontStyle.Bold);
        }

        /// <summary>Dresses the window and everything in it (also what is added later).</summary>
        public static void Apply(Form f)
        {
            AllowDark(IntPtr.Zero);
            f.BackColor = Bg;
            f.ForeColor = Text;
            if (f.IsHandleCreated) DarkTitleBar(f.Handle);
            f.HandleCreated += (s, e) => DarkTitleBar(f.Handle);
            Tree(f);
        }

        static void Tree(Control c)
        {
            foreach (Control child in c.Controls)
            {
                Style(child);
                Tree(child);
            }
            c.ControlAdded -= OnAdded;
            c.ControlAdded += OnAdded;
        }

        static void OnAdded(object sender, ControlEventArgs e)
        {
            Style(e.Control);
            Tree(e.Control);
        }

        /// <summary>Colours of one standard control (own controls paint themselves).</summary>
        public static void Style(Control c)
        {
            object seen;
            if (styled.TryGetValue(c, out seen)) return;
            styled.Add(c, null);
            if (c is DarkButton || c is DarkCheck || c is DarkRadio || c is DarkCombo || c is DarkList || c is AppHeader || c is DarkTabs) return;

            var tb = c as TextBoxBase;
            if (tb != null)
            {
                if (tb.BackColor.IsSystemColor) tb.BackColor = Input;
                if (tb.ForeColor.IsSystemColor) tb.ForeColor = Text;
                if (tb is RichTextBox || tb.Multiline)
                {
                    tb.BorderStyle = BorderStyle.None;
                    Themed(tb, "DarkMode_Explorer");
                }
                else
                {
                    tb.BorderStyle = BorderStyle.FixedSingle;
                    Themed(tb, "DarkMode_CFD");
                }
                return;
            }
            var lb = c as ListBox;
            if (lb != null)
            {
                lb.BackColor = Input;
                lb.ForeColor = Text;
                lb.BorderStyle = BorderStyle.None;
                Themed(lb, "DarkMode_Explorer");
                return;
            }
            var cb = c as ComboBox;
            if (cb != null)
            {
                cb.FlatStyle = FlatStyle.Flat;
                cb.BackColor = Input;
                cb.ForeColor = Text;
                Themed(cb, "DarkMode_CFD");
                return;
            }
            var ll = c as LinkLabel;
            if (ll != null)
            {
                ll.LinkColor = Accent;
                ll.VisitedLinkColor = Accent;
                ll.ActiveLinkColor = AccentHover;
                return;
            }
            var l = c as Label;
            if (l != null)
            {
                l.ForeColor = MapText(l.ForeColor);
                return;
            }
            var b = c as ButtonBase;
            if (b != null)
            {
                b.FlatStyle = FlatStyle.Flat;
                b.ForeColor = Text;
                var bt = b as Button;
                if (bt != null)
                {
                    bt.BackColor = Input;
                    bt.FlatAppearance.BorderColor = Border;
                    bt.FlatAppearance.MouseOverBackColor = Hover;
                    bt.FlatAppearance.MouseDownBackColor = Pressed;
                }
                return;
            }
            var ts = c as ToolStrip;
            if (ts != null)
            {
                ts.Renderer = new DarkRenderer();
                ts.BackColor = Card;
                ts.ForeColor = Text;
                return;
            }
            var sc = c as ScrollableControl;
            if (sc != null && sc.AutoScroll) Themed(sc, "DarkMode_Explorer");
        }

        /// <summary>System colours of the old light look in their dark counterparts.</summary>
        public static Color MapText(Color c)
        {
            if (c == SystemColors.GrayText || c == Color.DimGray || c == Color.Gray) return Dim;
            if (c == Color.Firebrick || c == Color.Red || c == Color.DarkRed) return DangerText;
            if (c == Color.ForestGreen || c == Color.Green || c == Color.SeaGreen) return Success;
            if (c.IsSystemColor || c == Color.Black) return Text;
            return c;
        }

        /// <summary>Dark scroll bars / borders of a native control (Windows 10 1809 and newer).</summary>
        public static void Themed(Control c, string theme)
        {
            c.HandleCreated += (s, e) => SetTheme(c.Handle, theme);
            if (c.IsHandleCreated) SetTheme(c.Handle, theme);
        }

        static bool appMode;

        /// <summary>Windows 10 1903 and newer can draw scroll bars and other parts of native controls dark.</summary>
        static bool DarkModeApi
        {
            get { var v = Environment.OSVersion.Version; return v.Major > 10 || (v.Major == 10 && v.Build >= 18362); }
        }

        static void AllowDark(IntPtr h)
        {
            if (!DarkModeApi) return;
            try
            {
                if (!appMode) { appMode = true; SetPreferredAppMode(1); }
                if (h != IntPtr.Zero) AllowDarkModeForWindow(h, true);
            }
            catch { }
        }

        static void SetTheme(IntPtr h, string theme)
        {
            AllowDark(h);
            try { SetWindowTheme(h, theme, null); } catch { }
        }

        /// <summary>Dark title bar (Windows 10 20H1+), on Windows 11 also in the card colour.</summary>
        public static void DarkTitleBar(IntPtr h)
        {
            try
            {
                int on = 1;
                if (DwmSetWindowAttribute(h, 20, ref on, 4) != 0) DwmSetWindowAttribute(h, 19, ref on, 4);
                int caption = ColorRef(Card), text = ColorRef(Text), border = ColorRef(CardEdge);
                DwmSetWindowAttribute(h, 35, ref caption, 4);
                DwmSetWindowAttribute(h, 36, ref text, 4);
                DwmSetWindowAttribute(h, 34, ref border, 4);
            }
            catch { }
        }

        static int ColorRef(Color c) { return c.R | (c.G << 8) | (c.B << 16); }

        [DllImport("dwmapi.dll")]
        static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

        [DllImport("uxtheme.dll", CharSet = CharSet.Unicode)]
        static extern int SetWindowTheme(IntPtr hwnd, string appName, string idList);

        [DllImport("uxtheme.dll", EntryPoint = "#133")]
        static extern bool AllowDarkModeForWindow(IntPtr hwnd, bool allow);

        [DllImport("uxtheme.dll", EntryPoint = "#135")]
        static extern int SetPreferredAppMode(int mode);

        // ---------------------------------------------------------------- drawing helpers

        public static GraphicsPath Round(RectangleF r, float radius)
        {
            var p = new GraphicsPath();
            float d = Math.Min(radius * 2, Math.Min(r.Width, r.Height));
            if (d <= 1) { p.AddRectangle(r); return p; }
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        public static void FillRound(Graphics g, Color fill, Color border, RectangleF r, float radius)
        {
            using (var path = Round(r, radius))
            {
                using (var b = new SolidBrush(fill)) g.FillPath(b, path);
                if (border.A > 0) using (var p = new Pen(border)) g.DrawPath(p, path);
            }
        }

        /// <summary>t = share of a.</summary>
        public static Color Blend(Color a, Color b, double t)
        {
            return Color.FromArgb((int)(a.R * t + b.R * (1 - t)), (int)(a.G * t + b.G * (1 - t)), (int)(a.B * t + b.B * (1 - t)));
        }

        /// <summary>The colour behind a control (for its rounded corners).</summary>
        public static Color ParentBack(Control c)
        {
            for (var p = c.Parent; p != null; p = p.Parent)
                if (p.BackColor.A == 255) return p.BackColor;
            return Bg;
        }

        // ---------------------------------------------------------------- log

        /// <summary>Appends a line to a log, coloured by its start (✓ green, ✗ red, ! yellow, $ violet).</summary>
        public static void AppendLog(RichTextBox box, string prefix, string text)
        {
            box.SelectionStart = box.TextLength;
            box.SelectionLength = 0;
            if (!string.IsNullOrEmpty(prefix))
            {
                box.SelectionColor = Dim;
                box.AppendText(prefix);
            }
            box.SelectionColor = LineColor(text);
            box.AppendText(text + Environment.NewLine);
            box.SelectionColor = box.ForeColor;
            box.SelectionStart = box.TextLength;
            box.ScrollToCaret();
        }

        public static Color LineColor(string text)
        {
            string t = (text ?? "").TrimStart();
            if (t.StartsWith("✓") || t.StartsWith("OK")) return Success;
            if (t.StartsWith("✗") || t.StartsWith("FEHLER") || t.StartsWith("Fehler")) return DangerText;
            if (t.StartsWith("!") || t.StartsWith("⚠") || t.StartsWith("■")) return Warning;
            if (t.StartsWith("$ ") || t.StartsWith("==") || t.StartsWith("──") || t.StartsWith("▶")) return AccentHover;
            return Text;
        }

        /// <summary>A terminal-like log box.</summary>
        public static RichTextBox LogBox()
        {
            return new RichTextBox
            {
                ReadOnly = true, BorderStyle = BorderStyle.None, WordWrap = true, DetectUrls = false,
                BackColor = Terminal, ForeColor = Text, Font = new Font("Consolas", 9.5f),
            };
        }
    }

    // ==================================================================== controls

    /// <summary>Rounded flat button: Normal (dark), Primary (violet) or Danger (red).</summary>
    public class DarkButton : Button
    {
        ButtonKind kind;
        bool hover, down;

        public DarkButton() : this("", ButtonKind.Normal) { }

        public DarkButton(string text, ButtonKind kind = ButtonKind.Normal)
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            Text = text;
            this.kind = kind;
            FlatStyle = FlatStyle.Flat;
            Cursor = Cursors.Hand;
            AutoSize = true;
            AutoSizeMode = AutoSizeMode.GrowAndShrink;
            Padding = new Padding(Theme.Px(14), Theme.Px(6), Theme.Px(14), Theme.Px(6));
            Margin = new Padding(0, Theme.Px(4), Theme.Px(8), Theme.Px(4));
        }

        public ButtonKind Kind { get { return kind; } set { kind = value; Invalidate(); } }

        public override Size GetPreferredSize(Size proposed)
        {
            var t = TextRenderer.MeasureText(Text, Font, Size.Empty, TextFormatFlags.SingleLine);
            return new Size(t.Width + Math.Max(Padding.Horizontal, Theme.Px(24)), Math.Max(Theme.Px(34), t.Height + Padding.Vertical));
        }

        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = down = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { if (e.Button == MouseButtons.Left) { down = true; Invalidate(); } base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { down = false; Invalidate(); base.OnMouseUp(e); }
        protected override void OnEnabledChanged(EventArgs e) { hover = down = false; Invalidate(); base.OnEnabledChanged(e); }
        protected override void OnGotFocus(EventArgs e) { Invalidate(); base.OnGotFocus(e); }
        protected override void OnLostFocus(EventArgs e) { Invalidate(); base.OnLostFocus(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            var back = Theme.ParentBack(this);
            g.Clear(back);
            g.SmoothingMode = SmoothingMode.AntiAlias;
            Color fill, text, border;
            if (!Enabled)
            {
                fill = Theme.Blend(Theme.Input, back, 0.55);
                text = Theme.Disabled;
                border = Color.Empty;
            }
            else if (kind == ButtonKind.Primary)
            {
                fill = down ? Theme.AccentPressed : hover ? Theme.AccentHover : Theme.Accent;
                text = Theme.OnAccent;
                border = Color.Empty;
            }
            else if (kind == ButtonKind.Danger)
            {
                fill = down ? Theme.Blend(Theme.Danger, Color.Black, 0.8) : hover ? Theme.Danger : Theme.Blend(Theme.Danger, back, 0.2);
                text = hover || down ? Color.White : Theme.DangerText;
                border = hover || down ? Color.Empty : Theme.Blend(Theme.Danger, back, 0.55);
            }
            else
            {
                fill = down ? Theme.Pressed : hover ? Theme.Hover : Theme.Input;
                text = Theme.Text;
                border = Theme.Border;
            }
            var r = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            Theme.FillRound(g, fill, border, r, Theme.Px(7));
            if (Focused && ShowFocusCues && Enabled)
                using (var path = Theme.Round(RectangleF.Inflate(r, -2, -2), Theme.Px(5)))
                using (var pen = new Pen(kind == ButtonKind.Primary ? Theme.OnAccent : Theme.Accent, 1.4f))
                    g.DrawPath(pen, path);
            TextRenderer.DrawText(g, Text, Font, ClientRectangle, text,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis);
        }
    }

    /// <summary>Shared painting of check boxes and radio buttons.</summary>
    static class CheckPaint
    {
        public static Size Preferred(Control c)
        {
            var t = TextRenderer.MeasureText(c.Text, c.Font);
            int box = Theme.Px(18);
            return new Size(box + Theme.Px(8) + t.Width + Theme.Px(2), Math.Max(box + Theme.Px(6), t.Height + Theme.Px(4)));
        }

        public static void Paint(Graphics g, Control c, bool on, bool radio, bool hover)
        {
            g.Clear(Theme.ParentBack(c));
            g.SmoothingMode = SmoothingMode.AntiAlias;
            int box = Theme.Px(18);
            var r = new RectangleF(1, (c.Height - box) / 2f, box - 1, box - 1);
            Color edge = !c.Enabled ? Theme.Disabled : hover ? Theme.Text : Theme.Dim;
            if (radio)
            {
                using (var b = new SolidBrush(Theme.Input)) g.FillEllipse(b, r);
                using (var p = new Pen(on && c.Enabled ? Theme.Accent : edge, Theme.Px(2))) g.DrawEllipse(p, RectangleF.Inflate(r, -1, -1));
                if (on)
                {
                    var dot = RectangleF.Inflate(r, -box * 0.27f, -box * 0.27f);
                    using (var b = new SolidBrush(c.Enabled ? Theme.Accent : Theme.Disabled)) g.FillEllipse(b, dot);
                }
            }
            else if (on)
            {
                Theme.FillRound(g, c.Enabled ? (hover ? Theme.AccentHover : Theme.Accent) : Theme.Disabled, Color.Empty, r, Theme.Px(5));
                using (var p = new Pen(Theme.OnAccent, Theme.Px(2)) { StartCap = LineCap.Round, EndCap = LineCap.Round, LineJoin = LineJoin.Round })
                    g.DrawLines(p, new[]
                    {
                        new PointF(r.X + box * 0.26f, r.Y + box * 0.52f),
                        new PointF(r.X + box * 0.43f, r.Y + box * 0.69f),
                        new PointF(r.X + box * 0.75f, r.Y + box * 0.33f),
                    });
            }
            else
            {
                Theme.FillRound(g, Theme.Input, Color.Empty, r, Theme.Px(5));
                using (var path = Theme.Round(RectangleF.Inflate(r, -0.5f, -0.5f), Theme.Px(5)))
                using (var p = new Pen(edge, Theme.Px(1) * 1.5f)) g.DrawPath(p, path);
            }
            var tr = new Rectangle(box + Theme.Px(8), 0, c.Width - box - Theme.Px(8), c.Height);
            TextRenderer.DrawText(g, c.Text, c.Font, tr, c.Enabled ? Theme.Text : Theme.Disabled,
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
        }
    }

    public class DarkCheck : CheckBox
    {
        bool hover;

        public DarkCheck()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            AutoSize = true;
            Cursor = Cursors.Hand;
        }

        public override Size GetPreferredSize(Size proposed) { return CheckPaint.Preferred(this); }
        protected override void OnPaint(PaintEventArgs e) { CheckPaint.Paint(e.Graphics, this, Checked, false, hover); }
        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; Invalidate(); base.OnMouseLeave(e); }
    }

    public class DarkRadio : RadioButton
    {
        bool hover;

        public DarkRadio()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            AutoSize = true;
            Cursor = Cursors.Hand;
        }

        public override Size GetPreferredSize(Size proposed) { return CheckPaint.Preferred(this); }
        protected override void OnPaint(PaintEventArgs e) { CheckPaint.Paint(e.Graphics, this, Checked, true, hover); }
        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; Invalidate(); base.OnMouseLeave(e); }
    }

    /// <summary>Drop-down list (DropDownList) painted in the theme, with a chevron.</summary>
    public class DarkCombo : ComboBox
    {
        bool hover;

        public DarkCombo()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            DropDownStyle = ComboBoxStyle.DropDownList;
            DrawMode = DrawMode.OwnerDrawFixed;
            FlatStyle = FlatStyle.Flat;
            BackColor = Theme.Input;
            ForeColor = Theme.Text;
            ItemHeight = Theme.Px(26);
            Cursor = Cursors.Hand;
        }

        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnDropDownClosed(EventArgs e) { Invalidate(); base.OnDropDownClosed(e); }
        protected override void OnSelectedIndexChanged(EventArgs e) { Invalidate(); base.OnSelectedIndexChanged(e); }
        protected override void OnGotFocus(EventArgs e) { Invalidate(); base.OnGotFocus(e); }
        protected override void OnLostFocus(EventArgs e) { Invalidate(); base.OnLostFocus(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.Clear(Theme.ParentBack(this));
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var r = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            Theme.FillRound(g, hover && Enabled ? Theme.Hover : Theme.Input, Focused || DroppedDown ? Theme.Accent : Theme.Border, r, Theme.Px(7));
            string text = SelectedIndex >= 0 ? GetItemText(SelectedItem) : "";
            var tr = new Rectangle(Theme.Px(10), 0, Width - Theme.Px(36), Height);
            TextRenderer.DrawText(g, text, Font, tr, Enabled ? Theme.Text : Theme.Disabled,
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
            float cx = Width - Theme.Px(17), cy = Height / 2f, s = Theme.Px(4);
            using (var p = new Pen(Enabled ? Theme.Dim : Theme.Disabled, Theme.Px(2)) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                g.DrawLines(p, new[] { new PointF(cx - s, cy - s / 2), new PointF(cx, cy + s / 2), new PointF(cx + s, cy - s / 2) });
        }

        protected override void OnDrawItem(DrawItemEventArgs e)
        {
            if (e.Index < 0 || e.Index >= Items.Count) return;
            bool sel = (e.State & DrawItemState.Selected) != 0;
            using (var b = new SolidBrush(sel ? Theme.Blend(Theme.Accent, Theme.Input, 0.35) : Theme.Input)) e.Graphics.FillRectangle(b, e.Bounds);
            var tr = new Rectangle(e.Bounds.X + Theme.Px(8), e.Bounds.Y, e.Bounds.Width - Theme.Px(10), e.Bounds.Height);
            TextRenderer.DrawText(e.Graphics, GetItemText(Items[e.Index]), Font, tr, Theme.Text,
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
        }
    }

    /// <summary>List with roomy rows, a violet selection and a hint while it is empty.</summary>
    public class DarkList : ListBox
    {
        public string Cue = "";

        public DarkList()
        {
            SetStyle(ControlStyles.ResizeRedraw, true);
            DrawMode = DrawMode.OwnerDrawFixed;
            BorderStyle = BorderStyle.None;
            IntegralHeight = false;
            BackColor = Theme.Input;
            ForeColor = Theme.Text;
            ItemHeight = Theme.Px(36);
            Theme.Themed(this, "DarkMode_Explorer");
        }

        protected override void OnDrawItem(DrawItemEventArgs e)
        {
            var g = e.Graphics;
            using (var b = new SolidBrush(BackColor)) g.FillRectangle(b, e.Bounds);
            if (e.Index < 0 || e.Index >= Items.Count) return;
            bool sel = (e.State & DrawItemState.Selected) != 0;
            var r = new RectangleF(e.Bounds.X + Theme.Px(4), e.Bounds.Y + Theme.Px(2), e.Bounds.Width - Theme.Px(8) - 1, e.Bounds.Height - Theme.Px(4) - 1);
            g.SmoothingMode = SmoothingMode.AntiAlias;
            if (sel)
            {
                Theme.FillRound(g, Theme.Blend(Theme.Accent, BackColor, 0.3), Color.Empty, r, Theme.Px(7));
                Theme.FillRound(g, Theme.Accent, Color.Empty, new RectangleF(r.X + Theme.Px(4), r.Y + Theme.Px(8), Theme.Px(3), r.Height - Theme.Px(16)), Theme.Px(2));
            }
            var tr = new Rectangle((int)r.X + Theme.Px(14), (int)r.Y, (int)r.Width - Theme.Px(18), (int)r.Height);
            TextRenderer.DrawText(g, GetItemText(Items[e.Index]), Font, tr, Theme.Text,
                TextFormatFlags.Left | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix);
        }

        protected override void WndProc(ref Message m)
        {
            base.WndProc(ref m);
            if (m.Msg == 0x000F && Items.Count == 0 && !string.IsNullOrEmpty(Cue)) // WM_PAINT
                using (var g = CreateGraphics())
                    TextRenderer.DrawText(g, Cue, Font, Rectangle.Inflate(ClientRectangle, -Theme.Px(20), -Theme.Px(10)), Theme.Dim,
                        TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.WordBreak);
        }
    }

    /// <summary>Rounded card on the window background.</summary>
    public class CardPanel : Panel
    {
        public CardPanel()
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            BackColor = Theme.Card;
            ForeColor = Theme.Text;
            Padding = new Padding(Theme.Px(14));
            Margin = new Padding(Theme.Px(6));
        }

        protected override void OnPaintBackground(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.Clear(Theme.ParentBack(this));
            g.SmoothingMode = SmoothingMode.AntiAlias;
            Theme.FillRound(g, Theme.Card, Theme.CardEdge, new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f), Theme.Px(12));
        }
    }

    /// <summary>Top bar: icon, program name, short description, version badge and a violet-to-teal line.</summary>
    public class AppHeader : Control
    {
        readonly string title, subtitle, badge;
        readonly Icon icon;

        public AppHeader(string title, string subtitle, string badge, Icon icon)
        {
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
            this.title = title;
            this.subtitle = subtitle;
            this.badge = badge;
            this.icon = icon;
            Dock = DockStyle.Top;
            Height = Theme.Px(66);
            BackColor = Theme.Card;
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.Clear(Theme.Card);
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.InterpolationMode = InterpolationMode.HighQualityBicubic;
            int x = Theme.Px(18), size = Theme.Px(34);
            if (icon != null)
            {
                try
                {
                    using (var ic = new Icon(icon, size, size))
                    using (var bmp = ic.ToBitmap())
                        g.DrawImage(bmp, new Rectangle(x, (Height - size) / 2, size, size));
                    x += size + Theme.Px(12);
                }
                catch { }
            }
            using (var tf = Theme.Semibold(14f))
            using (var sf = Theme.Font(9f))
            {
                var ts = TextRenderer.MeasureText(title, tf);
                var ss = TextRenderer.MeasureText(subtitle ?? "", sf);
                int y = (Height - ts.Height - ss.Height + Theme.Px(4)) / 2;
                TextRenderer.DrawText(g, title, tf, new Point(x - Theme.Px(2), y), Theme.Text);
                if (!string.IsNullOrEmpty(subtitle)) TextRenderer.DrawText(g, subtitle, sf, new Point(x, y + ts.Height - Theme.Px(4)), Theme.Dim);
                if (!string.IsNullOrEmpty(badge))
                {
                    var bs = TextRenderer.MeasureText(badge, sf);
                    var br = new RectangleF(Width - bs.Width - Theme.Px(38), (Height - bs.Height - Theme.Px(8)) / 2f, bs.Width + Theme.Px(20), bs.Height + Theme.Px(8));
                    Theme.FillRound(g, Theme.Input, Theme.Border, br, br.Height / 2);
                    TextRenderer.DrawText(g, badge, sf, Rectangle.Round(br), Theme.Dim, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
                }
            }
            var line = new Rectangle(0, Height - Theme.Px(2), Width, Theme.Px(2));
            if (line.Width > 0)
                using (var lg = new LinearGradientBrush(new Rectangle(0, line.Y, Math.Max(1, Width), line.Height), Theme.Accent, Theme.Teal, LinearGradientMode.Horizontal))
                    g.FillRectangle(lg, line);
        }
    }

    /// <summary>Tabs as a flat strip with a violet underline; pages sit on a card-coloured area.</summary>
    public class DarkTabs : Control
    {
        readonly List<string> titles = new List<string>();
        readonly List<Control> pages = new List<Control>();
        readonly Panel host = new Panel { Dock = DockStyle.Fill };
        readonly Strip strip;
        readonly Color stripBack, pageBack;
        int selected = -1;

        /// <summary>Tabs on the window background with the pages on a card-coloured area.</summary>
        public DarkTabs() : this(Theme.Bg, Theme.Card) { }

        /// <summary>stripBack == pageBack (e.g. both Theme.Card inside a CardPanel): flat tabs with only the underline.</summary>
        public DarkTabs(Color stripBack, Color pageBack)
        {
            this.stripBack = stripBack;
            this.pageBack = pageBack;
            BackColor = pageBack;
            host.BackColor = pageBack;
            strip = new Strip(this) { Dock = DockStyle.Top, Height = Theme.Px(stripBack == pageBack ? 38 : 42) };
            Controls.Add(host);
            Controls.Add(strip);
        }

        bool Flat { get { return stripBack == pageBack; } }

        public int Selected { get { return selected; } }

        public void AddPage(string title, Control page)
        {
            titles.Add(title);
            pages.Add(page);
            page.Dock = DockStyle.Fill;
            page.Visible = false;
            if (page.BackColor.IsSystemColor) page.BackColor = pageBack;
            host.Controls.Add(page);
            if (selected < 0) ShowPage(0);
            strip.Invalidate();
        }

        public void ShowPage(int i)
        {
            if (i < 0 || i >= pages.Count) return;
            selected = i;
            for (int k = 0; k < pages.Count; k++) pages[k].Visible = k == i;
            strip.Invalidate();
        }

        class Strip : Control
        {
            readonly DarkTabs owner;
            int hover = -1;

            public Strip(DarkTabs owner)
            {
                this.owner = owner;
                SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
                BackColor = owner.stripBack;
                Cursor = Cursors.Hand;
            }

            List<Rectangle> Tabs()
            {
                var list = new List<Rectangle>();
                int x = owner.Flat ? 0 : Theme.Px(10);
                using (var f = Theme.Semibold(10f))
                    foreach (var t in owner.titles)
                    {
                        int w = TextRenderer.MeasureText(t, f, Size.Empty, TextFormatFlags.NoPrefix).Width + Theme.Px(28);
                        list.Add(new Rectangle(x, 0, w, Height));
                        x += w + Theme.Px(4);
                    }
                return list;
            }

            protected override void OnPaint(PaintEventArgs e)
            {
                var g = e.Graphics;
                g.Clear(owner.stripBack);
                g.SmoothingMode = SmoothingMode.AntiAlias;
                var tabs = Tabs();
                if (owner.Flat)
                    using (var p = new Pen(Theme.CardEdge)) g.DrawLine(p, 0, Height - 1, Width, Height - 1);
                using (var f = Theme.Semibold(10f))
                    for (int i = 0; i < tabs.Count; i++)
                    {
                        var r = tabs[i];
                        bool sel = i == owner.selected;
                        if (owner.Flat)
                        {
                            if (!sel && i == hover)
                                Theme.FillRound(g, Theme.Input, Color.Empty, new RectangleF(r.X, r.Y + Theme.Px(4), r.Width, r.Height - Theme.Px(10)), Theme.Px(7));
                        }
                        else if (sel || i == hover)
                            Theme.FillRound(g, sel ? owner.pageBack : Theme.Blend(owner.pageBack, owner.stripBack, 0.5), Color.Empty,
                                new RectangleF(r.X, r.Y + Theme.Px(6), r.Width, r.Height), Theme.Px(9));
                        TextRenderer.DrawText(g, owner.titles[i], f, owner.Flat ? new Rectangle(r.X, r.Y, r.Width, r.Height - Theme.Px(3)) : new Rectangle(r.X, r.Y + Theme.Px(3), r.Width, r.Height - Theme.Px(3)),
                            sel ? Theme.Text : i == hover ? Theme.Text : Theme.Dim, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
                        if (sel)
                            Theme.FillRound(g, Theme.Accent, Color.Empty, new RectangleF(r.X + Theme.Px(14), r.Bottom - Theme.Px(4), r.Width - Theme.Px(28), Theme.Px(3)), Theme.Px(2));
                    }
            }

            protected override void OnMouseMove(MouseEventArgs e)
            {
                int h = Tabs().FindIndex(r => r.Contains(e.Location));
                if (h != hover) { hover = h; Invalidate(); }
                base.OnMouseMove(e);
            }

            protected override void OnMouseLeave(EventArgs e) { hover = -1; Invalidate(); base.OnMouseLeave(e); }

            protected override void OnMouseDown(MouseEventArgs e)
            {
                int i = Tabs().FindIndex(r => r.Contains(e.Location));
                if (i >= 0) owner.ShowPage(i);
                base.OnMouseDown(e);
            }
        }
    }

    /// <summary>ToolStrip and its drop-downs in the theme, with rounded hover highlights.</summary>
    public class DarkRenderer : ToolStripProfessionalRenderer
    {
        public DarkRenderer() : base(new DarkColors()) { RoundedEdges = false; }

        protected override void OnRenderToolStripBackground(ToolStripRenderEventArgs e) { e.Graphics.Clear(Theme.Card); }

        protected override void OnRenderToolStripBorder(ToolStripRenderEventArgs e)
        {
            if (e.ToolStrip is ToolStripDropDown)
                using (var p = new Pen(Theme.Border)) e.Graphics.DrawRectangle(p, 0, 0, e.ToolStrip.Width - 1, e.ToolStrip.Height - 1);
            else
                using (var p = new Pen(Theme.CardEdge)) e.Graphics.DrawLine(p, 0, e.ToolStrip.Height - 1, e.ToolStrip.Width, e.ToolStrip.Height - 1);
        }

        protected override void OnRenderImageMargin(ToolStripRenderEventArgs e) { }

        static void Highlight(ToolStripItemRenderEventArgs e, bool menu)
        {
            var item = e.Item;
            var b = item as ToolStripButton;
            bool on = item.Pressed || (b != null && b.Checked) || (item.Selected && item.Enabled);
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var r = menu ? new RectangleF(Theme.Px(4), 1, item.Width - Theme.Px(8) - 1, item.Height - 2) : new RectangleF(1, 2, item.Width - 3, item.Height - 5);
            if (IsDanger(item))
            {
                // Tag "danger": red button (stop), filled while the mouse is on it.
                if (!item.Enabled) Theme.FillRound(g, Theme.Input, Color.Empty, r, Theme.Px(6));
                else if (on) Theme.FillRound(g, item.Pressed ? Theme.Blend(Theme.Danger, Color.Black, 0.8) : Theme.Danger, Color.Empty, r, Theme.Px(6));
                else Theme.FillRound(g, Theme.Blend(Theme.Danger, Theme.Card, 0.18), Theme.Blend(Theme.Danger, Theme.Card, 0.55), r, Theme.Px(6));
                return;
            }
            if (!on) return;
            Theme.FillRound(g, item.Pressed ? Theme.Pressed : Theme.Hover, Color.Empty, r, Theme.Px(6));
        }

        protected override void OnRenderButtonBackground(ToolStripItemRenderEventArgs e) { Highlight(e, false); }

        protected override void OnRenderOverflowButtonBackground(ToolStripItemRenderEventArgs e)
        {
            Highlight(e, false);
            var g = e.Graphics;
            float cx = e.Item.Width / 2f, cy = e.Item.Height / 2f, s = Theme.Px(3);
            using (var p = new Pen(Theme.Dim, Theme.Px(2)) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                g.DrawLines(p, new[] { new PointF(cx - s, cy - s / 2), new PointF(cx, cy + s / 2), new PointF(cx + s, cy - s / 2) });
        }
        protected override void OnRenderDropDownButtonBackground(ToolStripItemRenderEventArgs e) { Highlight(e, false); }
        protected override void OnRenderMenuItemBackground(ToolStripItemRenderEventArgs e) { Highlight(e, true); }

        static bool IsDanger(ToolStripItem item) { return "danger".Equals(item.Tag); }

        protected override void OnRenderItemText(ToolStripItemTextRenderEventArgs e)
        {
            if (!e.Item.Enabled) e.TextColor = Theme.Disabled;
            else if (IsDanger(e.Item)) e.TextColor = e.Item.Selected || e.Item.Pressed ? Color.White : Theme.DangerText;
            else if (e.Item.ForeColor.IsSystemColor || e.Item.ForeColor == Theme.Text) e.TextColor = Theme.Text;
            base.OnRenderItemText(e);
        }

        protected override void OnRenderArrow(ToolStripArrowRenderEventArgs e)
        {
            e.ArrowColor = e.Item != null && !e.Item.Enabled ? Theme.Disabled : Theme.Dim;
            base.OnRenderArrow(e);
        }

        protected override void OnRenderSeparator(ToolStripSeparatorRenderEventArgs e)
        {
            using (var p = new Pen(Theme.Border))
            {
                if (e.Vertical) e.Graphics.DrawLine(p, e.Item.Width / 2, Theme.Px(6), e.Item.Width / 2, e.Item.Height - Theme.Px(6));
                else e.Graphics.DrawLine(p, Theme.Px(8), e.Item.Height / 2, e.Item.Width - Theme.Px(8), e.Item.Height / 2);
            }
        }

        class DarkColors : ProfessionalColorTable
        {
            public override Color ToolStripGradientBegin { get { return Theme.Card; } }
            public override Color ToolStripGradientMiddle { get { return Theme.Card; } }
            public override Color ToolStripGradientEnd { get { return Theme.Card; } }
            public override Color ToolStripDropDownBackground { get { return Theme.Card; } }
            public override Color ToolStripBorder { get { return Theme.Card; } }
            public override Color MenuBorder { get { return Theme.Border; } }
            public override Color MenuItemBorder { get { return Theme.Hover; } }
            public override Color MenuItemSelected { get { return Theme.Hover; } }
            public override Color ImageMarginGradientBegin { get { return Theme.Card; } }
            public override Color ImageMarginGradientMiddle { get { return Theme.Card; } }
            public override Color ImageMarginGradientEnd { get { return Theme.Card; } }
            public override Color SeparatorDark { get { return Theme.Border; } }
            public override Color SeparatorLight { get { return Theme.Card; } }
            public override Color ButtonSelectedBorder { get { return Theme.Hover; } }
            public override Color ButtonSelectedHighlight { get { return Theme.Hover; } }
            public override Color ButtonPressedHighlight { get { return Theme.Pressed; } }
            public override Color ButtonCheckedHighlight { get { return Theme.Hover; } }
        }
    }

    /// <summary>MessageBox in the theme (German buttons). Same arguments as MessageBox.Show.</summary>
    public static class DarkMessage
    {
        public static DialogResult Show(IWin32Window owner, string text, string caption, MessageBoxButtons buttons = MessageBoxButtons.OK,
            MessageBoxIcon icon = MessageBoxIcon.None)
        {
            using (var f = new Form())
            {
                f.Text = caption;
                f.Font = Theme.Font(9.75f);
                f.FormBorderStyle = FormBorderStyle.FixedDialog;
                f.MinimizeBox = f.MaximizeBox = false;
                f.ShowInTaskbar = owner == null;
                f.StartPosition = owner != null ? FormStartPosition.CenterParent : FormStartPosition.CenterScreen;
                int pad = Theme.Px(22), glyph = icon == MessageBoxIcon.None ? 0 : Theme.Px(38);

                var label = new Label { AutoSize = true, MaximumSize = new Size(Theme.Px(480), 0), Text = text, Font = f.Font, ForeColor = Theme.Text };
                var size = label.GetPreferredSize(new Size(Theme.Px(480), 0));
                label.Location = new Point(pad + (glyph > 0 ? glyph + Theme.Px(16) : 0), pad + Math.Max(0, (glyph - size.Height) / 2));

                var defs = new List<KeyValuePair<string, DialogResult>>();
                switch (buttons)
                {
                    case MessageBoxButtons.OKCancel: defs.Add(Pair("OK", DialogResult.OK)); defs.Add(Pair("Abbrechen", DialogResult.Cancel)); break;
                    case MessageBoxButtons.YesNo: defs.Add(Pair("Ja", DialogResult.Yes)); defs.Add(Pair("Nein", DialogResult.No)); break;
                    case MessageBoxButtons.YesNoCancel: defs.Add(Pair("Ja", DialogResult.Yes)); defs.Add(Pair("Nein", DialogResult.No)); defs.Add(Pair("Abbrechen", DialogResult.Cancel)); break;
                    case MessageBoxButtons.RetryCancel: defs.Add(Pair("Wiederholen", DialogResult.Retry)); defs.Add(Pair("Abbrechen", DialogResult.Cancel)); break;
                    default: defs.Add(Pair("OK", DialogResult.OK)); break;
                }
                var footer = new Panel { Dock = DockStyle.Bottom, BackColor = Theme.Card, Height = Theme.Px(62) };
                var made = new List<DarkButton>();
                foreach (var d in defs)
                {
                    var b = new DarkButton(d.Key, made.Count == 0 ? ButtonKind.Primary : ButtonKind.Normal) { DialogResult = d.Value, AutoSize = false, Font = f.Font };
                    var ps = b.GetPreferredSize(Size.Empty);
                    b.Size = new Size(Math.Max(Theme.Px(96), ps.Width), ps.Height);
                    made.Add(b);
                }
                int buttonsWidth = 0;
                foreach (var b in made) buttonsWidth += b.Width + Theme.Px(8);
                int width = Math.Max(label.Left + size.Width + pad, buttonsWidth + 2 * pad);
                int body = pad + Math.Max(glyph, size.Height) + pad;
                f.ClientSize = new Size(width, body + footer.Height);
                int x = width - pad;
                for (int i = made.Count - 1; i >= 0; i--)
                {
                    x -= made[i].Width;
                    made[i].Location = new Point(x, (footer.Height - made[i].Height) / 2);
                    x -= Theme.Px(8);
                    footer.Controls.Add(made[i]);
                }
                f.AcceptButton = made[0];
                f.CancelButton = made[made.Count - 1];
                f.Controls.Add(label);
                f.Controls.Add(footer);
                if (glyph > 0)
                {
                    var g = new Glyph(icon) { Location = new Point(pad, pad), Size = new Size(glyph, glyph) };
                    f.Controls.Add(g);
                }
                Theme.Apply(f);
                f.Shown += (s, e) => made[0].Focus();
                return f.ShowDialog(owner);
            }
        }

        static KeyValuePair<string, DialogResult> Pair(string t, DialogResult r) { return new KeyValuePair<string, DialogResult>(t, r); }

        class Glyph : Control
        {
            readonly MessageBoxIcon icon;

            public Glyph(MessageBoxIcon icon)
            {
                this.icon = icon;
                SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer, true);
            }

            protected override void OnPaint(PaintEventArgs e)
            {
                var g = e.Graphics;
                g.Clear(Theme.ParentBack(this));
                g.SmoothingMode = SmoothingMode.AntiAlias;
                Color c;
                string t;
                switch (icon)
                {
                    case MessageBoxIcon.Error: c = Theme.Danger; t = "✕"; break;
                    case MessageBoxIcon.Warning: c = Theme.Warning; t = "!"; break;
                    case MessageBoxIcon.Question: c = Theme.Accent; t = "?"; break;
                    default: c = Theme.Accent; t = "i"; break;
                }
                var r = new RectangleF(1, 1, Width - 3, Height - 3);
                using (var b = new SolidBrush(Theme.Blend(c, Theme.Bg, 0.22))) g.FillEllipse(b, r);
                using (var p = new Pen(c, Theme.Px(2))) g.DrawEllipse(p, RectangleF.Inflate(r, -1, -1));
                using (var font = Theme.Semibold(13f))
                    TextRenderer.DrawText(g, t, font, ClientRectangle, c, TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter);
            }
        }
    }
}
