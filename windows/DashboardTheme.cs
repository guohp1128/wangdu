using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace Wangdu {
    internal static class DashboardTheme {
        internal static Color Hex(int rgb) { return Color.FromArgb((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255); }
        internal static readonly Color Ink = Hex(0x202228), Muted = Hex(0x5E626B), Accent = Hex(0x365FB6);
        internal static readonly Color Back = Hex(0xEFF0F2), Surface = Hex(0xFFFFFF), Pale = Hex(0xF5F5F6), Line = Hex(0xDCDDDF);
        internal static readonly Color Selected = Hex(0xE8EEF9), OnSelected = Hex(0x244A96), Disabled = Hex(0x73767D);

        internal static GraphicsPath Round(RectangleF r, float radius) {
            var path = new GraphicsPath();
            float d = Math.Min(radius * 2, Math.Min(r.Width, r.Height));
            if (d <= 1) { path.AddRectangle(r); return path; }
            path.AddArc(r.Left, r.Top, d, d, 180, 90);
            path.AddArc(r.Right - d, r.Top, d, d, 270, 90);
            path.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            path.AddArc(r.Left, r.Bottom - d, d, d, 90, 90);
            path.CloseFigure(); return path;
        }
        internal static void Fill(Graphics g, RectangleF r, float radius, Color fill) {
            using (var path = Round(r, radius))
            using (var brush = new SolidBrush(fill)) g.FillPath(brush, path);
        }
        internal static void Frame(Graphics g, RectangleF r, float radius, Color color) {
            using (var path = Round(r, radius))
            using (var pen = new Pen(color)) g.DrawPath(pen, path);
        }
        internal static void DrawIcon(Graphics g, string kind, RectangleF r, Color color) {
            if (r.Width <= 0 || r.Height <= 0) return;
            var save = g.Save();
            try {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.TranslateTransform(r.X, r.Y); g.ScaleTransform(r.Width / 24f, r.Height / 24f);
                using (var pen = new Pen(color, 1.55f)) {
                    pen.StartCap = pen.EndCap = LineCap.Round; pen.LineJoin = LineJoin.Round;
                    if (kind == "qr") {
                        g.DrawRectangle(pen, 3.5f, 3.5f, 6, 6); g.DrawRectangle(pen, 14.5f, 3.5f, 6, 6); g.DrawRectangle(pen, 3.5f, 14.5f, 6, 6);
                        g.DrawLines(pen, new[] { new PointF(14.5f, 14.5f), new PointF(18, 14.5f), new PointF(18, 17.5f), new PointF(21, 17.5f), new PointF(21, 21) });
                        g.DrawLine(pen, 14.5f, 18.5f, 14.5f, 21);
                    } else if (kind == "folder") {
                        g.DrawPolygon(pen, new[] { new PointF(2.5f, 19), new PointF(2.5f, 5.5f), new PointF(9, 5.5f), new PointF(11.5f, 8), new PointF(21.5f, 8), new PointF(21.5f, 19) });
                    } else {
                        g.DrawPolygon(pen, new[] { new PointF(6, 3), new PointF(14, 3), new PointF(19, 8), new PointF(19, 21), new PointF(6, 21) });
                        g.DrawLines(pen, new[] { new PointF(14, 3), new PointF(14, 8), new PointF(19, 8) });
                        g.DrawLine(pen, 9, 12, 16, 12); g.DrawLine(pen, 9, 16, 16, 16);
                    }
                }
            } finally { g.Restore(save); }
        }
    }

    internal sealed class DashboardSurface : TableLayoutPanel {
        internal DashboardSurface() {
            BackColor = Color.Transparent;
            SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        }
        protected override void OnPaintBackground(PaintEventArgs e) {
            base.OnPaintBackground(e);
            if (Width < 3 || Height < 3) return;
            var g = e.Graphics; var smoothing = g.SmoothingMode;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var box = new RectangleF(.5f, .5f, Width - 1f, Height - 1f);
            DashboardTheme.Fill(g, box, 9, DashboardTheme.Surface);
            DashboardTheme.Frame(g, box, 9, DashboardTheme.Line);
            g.SmoothingMode = smoothing;
        }
    }

    internal sealed class DashboardState : Label {
        internal bool Active { get; set; }
        internal DashboardState() { BackColor = Color.Transparent; SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true); }
        protected override void OnPaint(PaintEventArgs e) {
            var g = e.Graphics; var smoothing = g.SmoothingMode;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var flags = TextFormatFlags.NoPrefix | TextFormatFlags.SingleLine | TextFormatFlags.NoPadding;
            int textWidth = Math.Min(Width - 13, TextRenderer.MeasureText(g, Text, Font, Size.Empty, flags).Width);
            if (textWidth < 1) { g.SmoothingMode = smoothing; return; }
            int x = Width - textWidth - 13;
            using (var dot = new SolidBrush(Active ? DashboardTheme.Accent : DashboardTheme.Disabled))
                g.FillEllipse(dot, x, (Height - 6) / 2f, 6, 6);
            TextRenderer.DrawText(g, Text, Font, new Rectangle(x + 13, 0, textWidth, Height), DashboardTheme.Muted, flags | TextFormatFlags.VerticalCenter);
            g.SmoothingMode = smoothing;
        }
    }

    internal sealed class DashboardEmpty : Label {
        private readonly string glyph;
        private Font titleFont;
        internal DashboardEmpty(string glyph) {
            this.glyph = glyph; BackColor = Color.Transparent;
            SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw, true);
        }
        protected override void OnFontChanged(EventArgs e) {
            if (titleFont != null) titleFont.Dispose();
            titleFont = new Font(Font, FontStyle.Bold);
            base.OnFontChanged(e);
        }
        protected override void OnPaint(PaintEventArgs e) {
            if (Width < 8 || Height < 8) return;
            var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
            var rect = new RectangleF(.75f, .75f, Width - 2.5f, Height - 2.5f);
            DashboardTheme.Fill(g, rect, 6, DashboardTheme.Pale);
            var parts = Text.Split(new[] { "\n\n" }, 2, StringSplitOptions.None);
            int textLine = Font.Height + 3, iconSize = Math.Max(18, Math.Min(Font.Height + 4, 28)), gap = 8;
            if (Height < iconSize + gap + textLine * parts.Length + 12) iconSize = 0;
            int contentHeight = (iconSize == 0 ? 0 : iconSize + gap) + textLine * parts.Length;
            int y = (Height - contentHeight) / 2;
            if (iconSize > 0) {
                DashboardTheme.DrawIcon(g, glyph, new RectangleF((Width - iconSize) / 2f, y, iconSize, iconSize), DashboardTheme.Muted);
                y += iconSize + gap;
            }
            var flags = TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix;
            TextRenderer.DrawText(g, parts[0], titleFont ?? Font, new Rectangle(5, y, Width - 10, textLine), DashboardTheme.Ink, flags);
            if (parts.Length > 1) TextRenderer.DrawText(g, parts[1], Font, new Rectangle(5, y + textLine, Width - 10, textLine), ForeColor, flags);
        }
        protected override void Dispose(bool disposing) {
            if (disposing && titleFont != null) { titleFont.Dispose(); titleFont = null; }
            base.Dispose(disposing);
        }
    }

    internal sealed class DashboardButton : Button {
        private bool primary;
        internal bool Primary { get { return primary; } set { if (primary != value) { primary = value; Invalidate(); } } }
        private bool hovered, held;
        internal DashboardButton() {
            FlatStyle = FlatStyle.Flat; FlatAppearance.BorderSize = 0;
            UseVisualStyleBackColor = false; BackColor = DashboardTheme.Surface;
            SetStyle(ControlStyles.UserPaint | ControlStyles.AllPaintingInWmPaint |
                ControlStyles.OptimizedDoubleBuffer | ControlStyles.ResizeRedraw | ControlStyles.Opaque, true);
        }
        protected override void OnMouseEnter(EventArgs e) { base.OnMouseEnter(e); hovered = true; Invalidate(); }
        protected override void OnMouseLeave(EventArgs e) { base.OnMouseLeave(e); hovered = false; held = false; Invalidate(); }
        protected override void OnMouseDown(MouseEventArgs e) { base.OnMouseDown(e); if (e.Button == MouseButtons.Left) { held = true; Invalidate(); } }
        protected override void OnMouseUp(MouseEventArgs e) { base.OnMouseUp(e); held = false; Invalidate(); }
        protected override void OnMouseCaptureChanged(EventArgs e) { base.OnMouseCaptureChanged(e); if (!Capture) { held = false; Invalidate(); } }
        protected override void OnPaint(PaintEventArgs e) {
            var g = e.Graphics;
            // Paint the entire control so the area outside the rounded path cannot retain stale pixels.
            g.SmoothingMode = SmoothingMode.None;
            using (var background = new SolidBrush(BackColor)) g.FillRectangle(background, e.ClipRectangle);
            if (Width < 5 || Height < 5) return;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            var box = new RectangleF(.8f, .8f, Width - 2.6f, Height - 2.6f);
            bool filled = Enabled && Primary;
            Color fill = filled ? (held ? DashboardTheme.Hex(0x284B98) : hovered ? DashboardTheme.Hex(0x2F55A8) : DashboardTheme.Accent)
                : !Enabled ? DashboardTheme.Pale : held ? DashboardTheme.Hex(0xE5E6E9) : hovered ? DashboardTheme.Pale : DashboardTheme.Surface;
            DashboardTheme.Fill(g, box, 6, fill);
            if (!filled && Enabled) DashboardTheme.Frame(g, box, 6, DashboardTheme.Line);
            if (Focused && ShowFocusCues) {
                using (var pen = new Pen(filled ? Color.White : DashboardTheme.Muted))
                    g.DrawLine(pen, Width / 2f - 7, Height - 5, Width / 2f + 7, Height - 5);
            }
            TextRenderer.DrawText(g, Text, Font, ClientRectangle, filled ? Color.White : Enabled ? DashboardTheme.Ink : DashboardTheme.Disabled,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | (ShowKeyboardCues ? 0 : TextFormatFlags.HidePrefix));
        }
    }
}