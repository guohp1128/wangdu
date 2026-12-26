using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Authentication;
using System.Threading.Tasks;
using System.Windows.Forms;
using ZXing;
using ZXing.QrCode;

[assembly: AssemblyTitle("网渡")]
[assembly: AssemblyProduct("网渡")]
[assembly: AssemblyDescription("同一网络，设备间文件互传")]
[assembly: AssemblyCopyright("Copyright (c) 2026 guohp1128")]
[assembly: AssemblyFileVersion("1.2.9.0")]

namespace Wangdu {
    internal static class Program {
        [STAThread]
        private static void Main() {
            AppDomain.CurrentDomain.AssemblyResolve += delegate(object sender, ResolveEventArgs args) {
                string name = new AssemblyName(args.Name).Name;
                if (name != "zxing" && name != "BouncyCastle.Cryptography") return null;
                using (var src = Assembly.GetExecutingAssembly().GetManifestResourceStream("Wangdu." + name + ".dll"))
                using (var buf = new MemoryStream()) { src.CopyTo(buf); return Assembly.Load(buf.ToArray()); }
            };
            Run();
        }
        private static void Run() {
            Application.EnableVisualStyles(); Application.SetCompatibleTextRenderingDefault(false); Application.Run(new Dashboard());
        }
    }
    internal sealed class Dashboard : Form {
        private readonly Color ink = DashboardTheme.Ink, muted = DashboardTheme.Muted;
        private readonly Color back = DashboardTheme.Back, pale = DashboardTheme.Pale;
        private readonly DashboardState connectionState = new DashboardState();
        private readonly Label fileCount = new Label();
        private readonly ComboBox networks = new ComboBox();
        private readonly DashboardButton toggle = new DashboardButton(), add = new DashboardButton(), remove = new DashboardButton();
        private readonly Label connection = new Label(), storage = new Label(), status = new Label(), percent = new Label();
        private readonly Label codeHint = new DashboardEmpty("qr"), emptyList = new DashboardEmpty("file");
        private readonly Meter progress = new Meter();
        private readonly PictureBox qr = new PictureBox();
        private readonly Label pairingCode = new Label();
        private readonly ListBox list = new ListBox();
        private readonly ToolTip tips = new ToolTip();
        private const string NotHosting = "尚未连接 · 开启后可出示二维码，或加入对方设备。";
        private string folder = DefaultFolder();
        private TransferServer server;
        private TransferClient client;
        private bool busy;
        private readonly DashboardButton join = new DashboardButton(), refresh = new DashboardButton(), download = new DashboardButton(), scanNetworks = new DashboardButton();
        private readonly Label section = new Label();
        private sealed class Network {
            public IPAddress Address; public string Name;
            public override string ToString() { return Address + "  ·  " + Name; }
        }
        private sealed class Row {
            public SharedFile File;
            public override string ToString() { return File.Name + "   ·   " + Wire.Size(File.Length); }
        }
        public Dashboard() {
            Text = "网渡"; StartPosition = FormStartPosition.CenterScreen;
            Font = new Font("Microsoft YaHei UI", 10F); BackColor = back; ForeColor = ink;
            DoubleBuffered = true; SetStyle(ControlStyles.ResizeRedraw, true);
            AutoScaleMode = AutoScaleMode.Font; ClientSize = new Size(864, 674); MinimumSize = new Size(798, 626);
            Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath);
            var root = Grid(1, 5, new Padding(22, 12, 22, 12)); root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 84)); root.RowStyles.Add(new RowStyle(SizeType.Absolute, 250));
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 64)); root.RowStyles.Add(new RowStyle(SizeType.Percent, 100)); root.RowStyles.Add(new RowStyle(SizeType.Absolute, 48));
            Controls.Add(root);

            var hero = Grid(3, 1, new Padding(0, 0, 2, 0)); hero.Margin = new Padding(0, 0, 0, 10);
            hero.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 60)); hero.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100)); hero.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 108));
            var brand = new PictureBox { Anchor = AnchorStyles.Left, Size = new Size(46, 46), Margin = new Padding(0), SizeMode = PictureBoxSizeMode.Zoom, BackColor = Color.Transparent, Image = LoadBrand() };
            hero.Controls.Add(brand, 0, 0);
            var brandText = Stack(); hero.Controls.Add(brandText, 1, 0);
            var heading = Title("网渡", 23); brandText.Controls.Add(heading);
            var subtitle = Hint("同一网络，设备间文件互传"); subtitle.Margin = new Padding(3, 2, 2, 0); brandText.Controls.Add(subtitle);
            connectionState.Text = "未连接"; connectionState.Anchor = AnchorStyles.Right;
            connectionState.Size = new Size(104, 30); connectionState.Margin = new Padding(0);
            hero.Controls.Add(connectionState, 2, 0); root.Controls.Add(hero, 0, 0);
            connection.TextChanged += (s,e) => UpdateConnectionState();

            var pair = Card(2, 1, new Padding(14, 12, 14, 12)); pair.Margin = new Padding(0, 0, 0, 10);
            pair.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 200)); pair.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            root.Controls.Add(pair, 0, 1);
            var codeTile = new Panel { Dock = DockStyle.Fill, Margin = new Padding(0, 0, 16, 0), Padding = new Padding(3), BackColor = Color.Transparent };
            qr.Dock = DockStyle.Fill; qr.SizeMode = PictureBoxSizeMode.Zoom; qr.BackColor = Color.White;
            qr.AccessibleName = "设备配对二维码"; qr.Visible = false;
            codeHint.Dock = DockStyle.Fill; codeHint.TextAlign = ContentAlignment.MiddleCenter; codeHint.ForeColor = muted;
            codeHint.Text = "配对二维码\n\n开启连接后显示";
            codeTile.Controls.Add(qr); codeTile.Controls.Add(codeHint); pair.Controls.Add(codeTile, 0, 0);
            var setup = Grid(1, 5, new Padding(0, 0, 0, 0));
            setup.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            setup.RowStyles.Add(new RowStyle(SizeType.Absolute, 32)); setup.RowStyles.Add(new RowStyle(SizeType.Absolute, 27));
            setup.RowStyles.Add(new RowStyle(SizeType.Absolute, 39)); setup.RowStyles.Add(new RowStyle(SizeType.Absolute, 43)); setup.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            pair.Controls.Add(setup, 1, 0);
            setup.Controls.Add(Title("设备配对", 13), 0, 0);
            setup.Controls.Add(Hint("一台开启连接，另一台输入 6 位码（手机也可扫码）。"), 0, 1);
            var row = Grid(2, 1, new Padding(2, 3, 0, 0)); row.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100)); row.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 94));
            networks.DropDownStyle = ComboBoxStyle.DropDownList; networks.FlatStyle = FlatStyle.Flat; networks.BackColor = pale; networks.ForeColor = ink;
            networks.Dock = DockStyle.Fill; networks.Margin = new Padding(0, 6, 6, 0); networks.AccessibleName = "电脑 IPv4 网卡";
            row.Controls.Add(networks, 0, 0); ApplyButton(scanNetworks, "刷新网卡", (s,e) => FindNetworks(), 90, false); row.Controls.Add(scanNetworks, 1, 0); setup.Controls.Add(row, 0, 2);
            var actions = Inline(); setup.Controls.Add(actions, 0, 3);
            ApplyButton(toggle, "开启连接", (s,e) => Toggle(), 118, true); actions.Controls.Add(toggle);
            ApplyButton(join, "加入对方设备", (s,e) => Join(), 126, false); actions.Controls.Add(join);
            connection.ForeColor = muted; connection.BackColor = Color.Transparent; connection.Dock = DockStyle.Fill; connection.TextAlign = ContentAlignment.MiddleLeft;
            connection.Margin = new Padding(0); connection.AccessibleName = "连接状态";
            connection.Text = NotHosting;
            var codeDetails = new Panel { Dock = DockStyle.Fill, Margin = new Padding(2, 2, 0, 0), BackColor = Color.Transparent };
            pairingCode.Dock = DockStyle.Bottom; pairingCode.TextAlign = ContentAlignment.MiddleCenter;
            pairingCode.Font = new Font("Consolas", 22F, FontStyle.Bold); pairingCode.Height = 46;
            pairingCode.BackColor = pale; pairingCode.ForeColor = ink;
            pairingCode.AccessibleName = "本机一次性配对码"; pairingCode.Visible = false;
            codeDetails.Controls.Add(connection); codeDetails.Controls.Add(pairingCode);
            setup.Controls.Add(codeDetails, 0, 4);
            tips.SetToolTip(toggle, "如 Windows 询问是否允许访问网络，只在可信的专用网络上放行。");

            var save = Card(4, 1, new Padding(14, 5, 12, 6)); save.Margin = new Padding(0, 0, 0, 10);
            save.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 115)); save.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            save.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 100)); save.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 94));
            root.Controls.Add(save, 0, 2);
            save.Controls.Add(new Label { Text = "接收目录", Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft, ForeColor = ink, Margin = new Padding(2, 0, 8, 0) }, 0, 0);
            storage.AutoEllipsis = true; storage.Dock = DockStyle.Fill; storage.TextAlign = ContentAlignment.MiddleLeft;
            storage.ForeColor = muted; storage.AccessibleName = "文件接收路径"; ShowFolder(); save.Controls.Add(storage, 1, 0);
            save.Controls.Add(MakeButton("选择目录", (s,e) => ChooseFolder(), 92), 2, 0);
            save.Controls.Add(MakeButton("打开目录", (s,e) => OpenFolder(), 86), 3, 0);

            var shared = Card(1, 2, new Padding(14, 9, 14, 13)); shared.Margin = new Padding(0, 0, 0, 10);
            shared.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100)); shared.RowStyles.Add(new RowStyle(SizeType.Absolute, 44)); shared.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            root.Controls.Add(shared, 0, 3);
            var fileToolbar = Grid(3, 1, new Padding(0)); shared.Controls.Add(fileToolbar, 0, 0);
            fileToolbar.RowStyles.Add(new RowStyle(SizeType.Absolute, 40));
            fileToolbar.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
            fileToolbar.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 64));
            fileToolbar.ColumnStyles.Add(new ColumnStyle(SizeType.AutoSize));
            section.Font = new Font(Font.FontFamily, 13, FontStyle.Bold); section.Dock = DockStyle.Fill; section.TextAlign = ContentAlignment.MiddleLeft; section.Margin = new Padding(2, 0, 5, 3);
            fileToolbar.Controls.Add(section, 0, 0);
            fileCount.Dock = DockStyle.Fill; fileCount.TextAlign = ContentAlignment.MiddleRight; fileCount.ForeColor = muted; fileCount.Margin = new Padding(0, 0, 9, 3);
            fileToolbar.Controls.Add(fileCount, 1, 0);
            var fileActions = Inline(); fileActions.AutoSize = true; fileActions.AutoSizeMode = AutoSizeMode.GrowAndShrink;
            fileActions.FlowDirection = FlowDirection.RightToLeft; fileToolbar.Controls.Add(fileActions, 2, 0);
            ApplyButton(add, "添加文件", (s,e) => AddFiles(), 101, false); fileActions.Controls.Add(add);
            ApplyButton(download, "下载所选", (s,e) => DownloadRemote(), 100, false); fileActions.Controls.Add(download);
            ApplyButton(refresh, "刷新列表", (s,e) => RefreshRemote(), 100, false); fileActions.Controls.Add(refresh);
            ApplyButton(remove, "移除", (s,e) => RemoveFiles(), 78, false); fileActions.Controls.Add(remove);
            var fileArea = new Panel { Dock = DockStyle.Fill, Margin = new Padding(0, 0, 0, 0), BackColor = Color.Transparent };
            list.Dock = DockStyle.Fill; list.BorderStyle = BorderStyle.None; list.IntegralHeight = false;
            list.DrawMode = DrawMode.OwnerDrawFixed; list.BackColor = DashboardTheme.Surface; list.ItemHeight = Math.Max(30, Font.Height + 14); list.DrawItem += DrawFileRow;
            list.SelectionMode = SelectionMode.MultiExtended; list.AccessibleName = "传输文件列表";
            list.SelectedIndexChanged += (s,e) => UpdateSelection();
            emptyList.Dock = DockStyle.Fill; emptyList.TextAlign = ContentAlignment.MiddleCenter; emptyList.ForeColor = muted;
            foreach (var surface in new Control[] { list, emptyList }) {
                surface.AllowDrop = true;
                surface.DragEnter += (s,e) => { if (!busy && e.Data.GetDataPresent(DataFormats.FileDrop)) e.Effect = DragDropEffects.Copy; };
                surface.DragDrop += (s,e) => { var paths = e.Data.GetData(DataFormats.FileDrop) as string[]; if (!busy && paths != null) { if (client == null) AddPaths(paths); else SendRemote(paths); } };
            }
            fileArea.Controls.Add(list); fileArea.Controls.Add(emptyList); shared.Controls.Add(fileArea, 0, 1);

            var footer = Grid(3, 2, new Padding(2, 0, 2, 6));
            footer.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 85)); footer.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100)); footer.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 62));
            footer.RowStyles.Add(new RowStyle(SizeType.Percent, 100)); footer.RowStyles.Add(new RowStyle(SizeType.Absolute, 5));
            status.Dock = DockStyle.Fill; status.AutoEllipsis = true; status.TextAlign = ContentAlignment.MiddleLeft; status.ForeColor = ink; status.AccessibleName = "传输状态";
            percent.Dock = DockStyle.Fill; percent.TextAlign = ContentAlignment.MiddleRight; percent.ForeColor = muted; percent.AccessibleName = "传输百分比";
            progress.Dock = DockStyle.Fill; progress.Margin = new Padding(0); progress.BackColor = Color.Transparent;
            root.Controls.Add(footer, 0, 4);
            footer.Controls.Add(new Label { Text = "传输进度", Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft, ForeColor = muted, Margin = new Padding(0, 0, 8, 0) }, 0, 0);
            footer.Controls.Add(status, 1, 0); footer.Controls.Add(percent, 2, 0); footer.Controls.Add(progress, 0, 1); footer.SetColumnSpan(progress, 3);
            SetStatus("就绪 · 可以将文件拖到共享列表。", 0);
            FindNetworks(); UpdateMode(); FormClosed += (s,e) => { if (client != null) client.Dispose(); StopServer(); };
            Disposed += (s,e) => { tips.Dispose(); if (brand.Image != null) brand.Image.Dispose(); if (qr.Image != null) qr.Image.Dispose(); };
        }
        private void UpdateConnectionState() {
            bool linked = client != null || (server != null && server.IsPaired);
            connectionState.Active = linked;
            connectionState.Text = linked ? "已配对" : server != null ? "等待配对" : "未连接";
            connectionState.Invalidate();
        }
        private static string DefaultFolder() {
            string documents = Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
            string preferred = Path.Combine(documents, "网渡接收");
            if (!Directory.Exists(preferred)) {
                foreach (string legacy in new[] { "一网间接收", "同网传接收" }) {
                    string existing = Path.Combine(documents, legacy);
                    if (Directory.Exists(existing)) return existing;
                }
            }
            return preferred;
        }
        private void ShowFolder() { storage.Text = folder; tips.SetToolTip(storage, folder); }
        private static TableLayoutPanel Grid(int columns, int rows, Padding padding) {
            return new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = columns, RowCount = rows, Padding = padding, Margin = new Padding(0), BackColor = Color.Transparent };
        }
        private static TableLayoutPanel Card(int columns, int rows, Padding padding) {
            return new DashboardSurface() { Dock = DockStyle.Fill, ColumnCount = columns, RowCount = rows, Padding = padding, Margin = new Padding(0) };
        }
        private static FlowLayoutPanel Stack() {
            return new FlowLayoutPanel { Anchor = AnchorStyles.Left, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink,
                FlowDirection = FlowDirection.TopDown, WrapContents = false, Margin = new Padding(0), BackColor = Color.Transparent };
        }
        private static Bitmap LoadBrand() {
            using (var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Wangdu.Brand.png"))
            using (var source = Image.FromStream(stream)) return new Bitmap(source);
        }
        private static FlowLayoutPanel Inline() { return new FlowLayoutPanel { Dock = DockStyle.Fill, WrapContents = false, Margin = new Padding(0), BackColor = Color.Transparent }; }
        private Label Title(string text, int size) { return new Label { Text = text, ForeColor = ink, AutoSize = true, Margin = new Padding(2, 1, 8, 1), Font = new Font(Font.FontFamily, size, FontStyle.Bold) }; }
        private Label Hint(string text) { return new Label { Text = text, ForeColor = muted, AutoSize = true, Margin = new Padding(2, 3, 3, 3) }; }
        private Button MakeButton(string text, EventHandler click, int width) { var b = new DashboardButton(); ApplyButton(b,text,click,width,false); return b; }
        private void ApplyButton(DashboardButton b, string text, EventHandler click, int width, bool primary) {
            b.Text = text; b.Width = width; b.Height = 32; b.Margin = new Padding(2, 4, 3, 3);
            b.FlatAppearance.BorderSize = 0; b.Cursor = Cursors.Hand; b.UseVisualStyleBackColor = false;
            b.Primary = primary;
            if (click != null) b.Click += click;
        }
        private void DrawFileRow(object sender, DrawItemEventArgs e) {
            if (e.Index < 0 || e.Index >= list.Items.Count) return;
            var local = list.Items[e.Index] as Row;
            var remote = list.Items[e.Index] as TransferClient.Entry;
            if (local == null && remote == null) return;
            string name = local != null ? local.File.Name : remote.Name;
            string size = Wire.Size(local != null ? local.File.Length : remote.Length);
            bool selected = (e.State & DrawItemState.Selected) != 0;
            using (var brush = new SolidBrush(selected ? DashboardTheme.Selected : e.Index % 2 == 0 ? pale : DashboardTheme.Surface)) e.Graphics.FillRectangle(brush, e.Bounds);
            var flags = TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix;
            int sizeWidth = TextRenderer.MeasureText(size, e.Font).Width + 6;
            var nameArea = new Rectangle(e.Bounds.Left + 10, e.Bounds.Top, Math.Max(0, e.Bounds.Width - sizeWidth - 27), e.Bounds.Height);
            var sizeArea = new Rectangle(e.Bounds.Right - sizeWidth - 10, e.Bounds.Top, sizeWidth, e.Bounds.Height);
            TextRenderer.DrawText(e.Graphics, name, e.Font, nameArea, selected ? DashboardTheme.OnSelected : ink, flags);
            TextRenderer.DrawText(e.Graphics, size, e.Font, sizeArea, selected ? DashboardTheme.OnSelected : muted, flags | TextFormatFlags.Right);
            e.DrawFocusRectangle();
        }
        private void UpdateSelection() {
            remove.Enabled = !busy && client == null && list.SelectedItems.Count > 0;
            download.Enabled = !busy && client != null && list.SelectedItems.Count > 0;
            var selected = list.SelectedItem;
            var local = selected as Row; var remote = selected as TransferClient.Entry;
            tips.SetToolTip(list, local != null ? local.File.Name : remote != null ? remote.Name : null);
        }
        private void UpdateFiles() {
            emptyList.Text = client == null ? "还没有共享文件\n\n点击「添加文件」，或直接把文件拖到这里" : "暂无对方共享文件\n\n对方添加文件后，点击上方「刷新列表」";
            fileCount.Text = list.Items.Count + " 项";
            bool noFiles = list.Items.Count == 0;
            list.Visible = !noFiles; emptyList.Visible = noFiles;
            UpdateSelection();
        }
        private sealed class Meter : Control {
            private int value;
            public int Value { set { this.value = value; Invalidate(); } }
            public Meter() { SetStyle(ControlStyles.SupportsTransparentBackColor | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint | ControlStyles.ResizeRedraw, true); }
            protected override void OnPaint(PaintEventArgs e) {
                if (Width <= 0 || Height <= 0) return;
                var g = e.Graphics; g.SmoothingMode = SmoothingMode.AntiAlias;
                var bar = new RectangleF(0, 0, Width - 1, Height - 1);
                DashboardTheme.Fill(g, bar, 4, DashboardTheme.Line);
                if (value > 0) {
                    bar.Width = Math.Max(2, bar.Width * value / 100f);
                    DashboardTheme.Fill(g, bar, 4, DashboardTheme.Accent);
                }
            }
        }
        private void FindNetworks() {
            var selected = networks.SelectedItem as Network; var addresses = new List<Network>();
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces()) {
                if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback || nic.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                try {
                    foreach (var ip in nic.GetIPProperties().UnicastAddresses) {
                        if (ip.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(ip.Address) && !ip.Address.ToString().StartsWith("169.254.")) addresses.Add(new Network { Address = ip.Address, Name = nic.Name });
                    }
                } catch (NetworkInformationException) {}
            }
            networks.Items.Clear(); networks.Items.AddRange(addresses.Cast<object>().ToArray());
            int index = selected == null ? -1 : addresses.FindIndex(n => n.Address.Equals(selected.Address));
            if (addresses.Count > 0) { networks.SelectedIndex = Math.Max(0, index); if (server == null && client == null) connection.Text = NotHosting; }
            else if (server == null) connection.Text = "未发现可用网卡。连接 Wi-Fi 或手机热点后刷新。";
        }
        private void Toggle() {
            if (busy) return;
            if (server != null) { StopServer(); SetStatus("连接已关闭；可重新开启并配对。", 0); return; }
            var net = networks.SelectedItem as Network;
            if (net == null) { Warn("请先连接 Wi-Fi 或手机热点，然后刷新网卡。"); return; }
            try {
                var active = new TransferServer(net.Address, 47741, folder); server = active;
                active.Paired += () => Post(active, () => {
                    ShowCode(null); connection.Text = "设备已配对。添加文件后，请对方刷新共享列表。";
                    codeHint.Text = "配对完成\n\n配对码已失效";
                    SetStatus("已连接 · 等待文件传输。", 0);
                });
                active.ShortCodeDisabled += () => Post(active, () => { if (!active.IsPaired) UpdateShortCode(null); });
                active.Transfer += (text, value) => Post(active, () => SetStatus(text, value));
                active.Faulted += () => Post(active, () => { StopServer(); SetStatus("网络监听已停止，请检查网卡后重新开启。", 0); });
                foreach (Row entry in list.Items) active.Add(entry.File);
                ShowCode(active.InvitationCode); UpdateMode(); toggle.Text = "关闭连接";
                UpdateShortCode(active.DiscoveryAvailable ? active.ShortCode : null);
                SetStatus("等待连接。两台设备需处在同一局域网。", 0);
            } catch (Exception e) { StopServer(); Warn("无法开启连接：" + e.Message); }
        }
        private void Post(TransferServer owner, Action work) {
            if (IsDisposed || !IsHandleCreated) return;
            try { BeginInvoke((Action)(() => { if (!IsDisposed && server == owner) work(); })); } catch (InvalidOperationException) {}
        }
        private void ShowCode(string code) {
            var old = qr.Image; qr.Image = null; if (old != null) old.Dispose();
            if (code == null) { pairingCode.Text = ""; pairingCode.Visible = false; }
            qr.Visible = code != null; codeHint.Visible = code == null;
            codeHint.Text = "配对二维码\n\n开启连接后显示";
            if (code != null) {
                var writer = new BarcodeWriter { Format = BarcodeFormat.QR_CODE, Options = new QrCodeEncodingOptions { Width = 330, Height = 330, Margin = 4 } };
                qr.Image = writer.Write(code);
            }
        }
        private void UpdateShortCode(string code) {
            pairingCode.Text = code ?? ""; pairingCode.Visible = code != null;
            connection.Text = code != null ? "在对方设备输入下面的 6 位配对码" : "配对码不可用，请关闭后重新开启连接，或用手机扫码。";
        }
        private void StopServer() {
            var old = server; server = null; if (old != null) old.Dispose();
            if (IsDisposed || Disposing) return;
            ShowCode(null); UpdateMode(); toggle.Text = "开启连接"; connection.Text = NotHosting;
        }
        private void ChooseFolder() {
            if (busy) return;
            if (server != null) { Warn("请先关闭连接，再修改接收目录。"); return; }
            using (var picker = new FolderBrowserDialog { Description = "选择接收文件的保存目录", SelectedPath = Directory.Exists(folder) ? folder : "" }) {
                if (picker.ShowDialog(this) == DialogResult.OK) { folder = picker.SelectedPath; ShowFolder(); }
            }
        }
        private void OpenFolder() {
            try { Directory.CreateDirectory(folder); Process.Start(new ProcessStartInfo { FileName = folder, UseShellExecute = true }); }
            catch (Exception e) { Warn("无法打开接收目录：" + e.Message); }
        }
        private void AddFiles() {
            if (busy) return;
            using (var picker = new OpenFileDialog { Multiselect = true, Title = "选择要共享或发送的文件" }) if (picker.ShowDialog(this) == DialogResult.OK) { if (client == null) AddPaths(picker.FileNames); else SendRemote(picker.FileNames); }
        }
        private void AddPaths(string[] paths) {
            int count = 0; var errors = new List<string>();
            foreach (string path in paths) {
                try {
                    if (Directory.Exists(path)) throw new ProtocolError("暂不支持直接发送文件夹，请先压缩文件夹。");
                    if (list.Items.Count >= TransferServer.MaxShared) throw new ProtocolError("共享列表最多添加 200 个文件。");
                    var file = new SharedFile(path);
                    if (list.Items.Cast<Row>().Any(x => String.Equals(x.File.PathName, file.PathName, StringComparison.OrdinalIgnoreCase))) continue;
                    if (server != null) server.Add(file); list.Items.Add(new Row { File = file }); count++;
                } catch (Exception e) { if (!errors.Contains(e.Message)) errors.Add(e.Message); }
            }
            UpdateFiles();
            if (count > 0) SetStatus("已添加 " + count + " 个文件。" +
                (server != null && server.IsPaired ? "请让加入方在「对方共享」区刷新列表。" : "对方加入后即可查看。"), 0);
            if (errors.Count > 0) Warn(String.Join("\n", errors.Take(3)));
        }
        private void RemoveFiles() {
            foreach (Row row in list.SelectedItems.Cast<Row>().ToArray()) { if (server != null) server.Remove(row.File); list.Items.Remove(row); }
            UpdateFiles();
            SetStatus("已移除所选文件。", 0);
        }
        private Row[] savedShares = new Row[0];
        private void UpdateMode() {
            bool joined = client != null;
            join.Enabled = !busy && server == null; join.Text = joined ? "断开连接" : "加入对方设备";
            toggle.Primary = !joined && server == null; add.Primary = joined || server != null;
            toggle.Enabled = !busy && !joined; networks.Enabled = scanNetworks.Enabled = !busy && !joined && server == null;
            add.Enabled = !busy; add.Text = joined ? "发送文件" : "添加文件";
            remove.Visible = !joined; refresh.Visible = download.Visible = joined;
            refresh.Enabled = !busy;
            section.Text = joined ? "对方共享" : "本机共享";
            UpdateConnectionState();
            if (joined) codeHint.Text = "已加入对方设备";
            else if (server == null) codeHint.Text = "配对二维码\n\n开启连接后显示";
            UpdateFiles();
        }
        private async void Join() {
            if (busy || server != null) return;
            if (client != null) {
                client.Dispose(); client = null; list.Items.Clear(); list.Items.AddRange(savedShares); savedShares = new Row[0];
                connection.Text = NotHosting; UpdateMode(); SetStatus("连接已断开。", 0); return;
            }
            string code;
            using (var dialog = new Form { Text = "加入对方设备", StartPosition = FormStartPosition.CenterParent, ClientSize = new Size(410, 145),
                    FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false, Font = Font, BackColor = back, ForeColor = ink }) {
                var hint = new Label { Text = "输入开启方当前显示的 6 位配对码", Left = 14, Top = 14, Width = 382 };
                var input = new TextBox { Left = 14, Top = 42, Width = 382, MaxLength = 6, BackColor = DashboardTheme.Surface, ForeColor = ink, AccessibleName = "6 位配对码" };
                var ok = new DashboardButton { Text = "连接", Left = 194, Top = 90, Width = 96, Height = 32, BackColor = back, DialogResult = DialogResult.OK };
                var cancel = new DashboardButton { Text = "取消", Left = 300, Top = 90, Width = 96, Height = 32, BackColor = back, DialogResult = DialogResult.Cancel };
                ApplyButton(ok, ok.Text, null, 96, true); ApplyButton(cancel, cancel.Text, null, 96, false);
                dialog.Controls.AddRange(new Control[] { hint, input, ok, cancel });
                dialog.AcceptButton = ok; dialog.CancelButton = cancel; dialog.ActiveControl = input;
                input.TextChanged += (s, e) => ok.Enabled = System.Text.RegularExpressions.Regex.IsMatch(input.Text, @"\A[0-9]{6}\z");
                ok.Enabled = false;
                if (dialog.ShowDialog(this) != DialogResult.OK) return;
                code = input.Text;
            }
            await RunRemote("正在配对…", async () => {
                var next = await Task.Run(() => TransferClient.Pair(code));
                if (IsDisposed) { next.Dispose(); return; }
                savedShares = list.Items.Cast<Row>().ToArray(); list.Items.Clear(); client = next;
                connection.Text = "已连接 · " + next.Address;
                UpdateMode();
                SetStatus("配对成功，可以发送文件。", 0);
                try {
                    var entries = await Task.Run(() => next.List());
                    if (!IsDisposed) { list.Items.AddRange(entries.ToArray()); ShowRemoteCount(entries.Count); }
                } catch (Exception) {
                    if (!IsDisposed) SetStatus("配对成功，但未读到共享列表。请点击「刷新列表」重试。", 0);
                }
            }, () => "配对失败");
        }
        private void ShowRemoteCount(int count) {
            UpdateFiles(); SetStatus(count == 0 ? "对方暂无共享文件。对方添加后，点击「刷新列表」。" : "对方共享了 " + count + " 个文件。", 0);
        }
        private async void RefreshRemote() {
            var current = client; if (current == null) return;
            await RunRemote("正在刷新…", async () => {
                var entries = await Task.Run(() => current.List());
                if (!IsDisposed) { list.Items.Clear(); list.Items.AddRange(entries.ToArray()); ShowRemoteCount(entries.Count); }
            });
        }
        private async void SendRemote(string[] paths) {
            var current = client; if (current == null) return;
            int sent = 0;
            await RunRemote("正在发送…", async () => {
                foreach (string path in paths) {
                    if (IsDisposed) return;
                    if (Directory.Exists(path)) throw new ProtocolError("暂不支持直接发送文件夹，请先压缩文件夹。");
                    string name = Path.GetFileName(path);
                    SetStatus("正在发送 · " + name, 0);
                    string saved = await Task.Run(() => current.Upload(path, (n,t) => RemoteProgress(current, "正在发送 · " + name, n, t)));
                    sent++; if (!IsDisposed) SetStatus("已发送 · " + saved + "（" + sent + "/" + paths.Length + "）", 100);
                }
            }, () => sent == 0 ? "发送失败" : "已发送 " + sent + " 个，其余未完成");
        }
        private async void DownloadRemote() {
            var current = client; if (current == null) return;
            var entries = list.SelectedItems.Cast<TransferClient.Entry>().ToArray(); string destination = folder; int received = 0;
            await RunRemote("正在下载…", async () => {
                foreach (var entry in entries) {
                    if (IsDisposed) return;
                    SetStatus("正在下载 · " + entry.Name, 0);
                    string saved = await Task.Run(() => current.Download(entry, destination, (n,t) => RemoteProgress(current, "正在下载 · " + entry.Name, n, t)));
                    received++; if (!IsDisposed) SetStatus("已保存 · " + saved + "（" + received + "/" + entries.Length + "）", 100);
                }
            }, () => received == 0 ? "下载失败" : "已下载 " + received + " 个，其余未完成");
        }
        private void RemoteProgress(TransferClient current, string text, long done, long total) {
            try { BeginInvoke((Action)(() => { if (!IsDisposed && client == current && busy) SetStatus(text, (int)(100 * done / Math.Max(1, total))); })); }
            catch (InvalidOperationException) {}
        }
        private async Task RunRemote(string start, Func<Task> work, Func<string> failure = null) {
            if (busy) return;
            busy = true; UpdateMode(); SetStatus(start, 0);
            try { await work(); }
            catch (Exception e) {
                if (!IsDisposed) SetStatus((failure == null ? "操作失败" : failure()) + "：" +
                    (e is ProtocolError ? e.Message : e is AuthenticationException ? "无法验证对方设备，请重新配对。" :
                    "请检查对方是否仍开启连接、网络和接收目录。"), 0);
            } finally { busy = false; if (!IsDisposed) UpdateMode(); }
        }
        private void SetStatus(string text, int value) {
            status.Text = text; tips.SetToolTip(status, text);
            int transferPercent = Math.Max(0, Math.Min(100, value)); progress.Value = transferPercent;
            percent.Text = transferPercent.ToString() + "%";
        }
        private void Warn(string text) { MessageBox.Show(this, text, "网渡", MessageBoxButtons.OK, MessageBoxIcon.Information); }
    }
}


