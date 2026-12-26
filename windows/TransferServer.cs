using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Wangdu {
    internal static class Wire {
        public static readonly Encoding Utf8 = new UTF8Encoding(false, true);
        public const int BufferSize = 128 * 1024;
        public const long MaxFile = 20L * 1024 * 1024 * 1024;
        public static byte[] Bytes(Stream s, int n) {
            var b = new byte[n]; ReadFull(s, b, n); return b;
        }
        public static void ReadFull(Stream s, byte[] b, int n) {
            int off = 0; while (off < n) { int read = s.Read(b, off, n - off); if (read <= 0) throw new EndOfStreamException(); off += read; }
        }
        public static int Int(Stream s) { return IPAddress.NetworkToHostOrder(BitConverter.ToInt32(Bytes(s, 4), 0)); }
        public static long Long(Stream s) { return IPAddress.NetworkToHostOrder(BitConverter.ToInt64(Bytes(s, 8), 0)); }
        public static void Int(Stream s, int v) { byte[] b = BitConverter.GetBytes(IPAddress.HostToNetworkOrder(v)); s.Write(b, 0, b.Length); }
        public static void Long(Stream s, long v) { byte[] b = BitConverter.GetBytes(IPAddress.HostToNetworkOrder(v)); s.Write(b, 0, b.Length); }
        public static string Text(Stream s, int max) { int n = Int(s); if (n < 0 || n > max) throw new InvalidDataException(); return Utf8.GetString(Bytes(s, n)); }
        public static void Text(Stream s, string v) { byte[] b = Utf8.GetBytes(v); Int(s, b.Length); s.Write(b, 0, b.Length); }
        public static void Copy(Stream src, Stream dst, long size, Action<long> progress) {
            byte[] b = new byte[BufferSize]; long total = 0; var clock = System.Diagnostics.Stopwatch.StartNew();
            while (total < size) {
                int n = src.Read(b, 0, (int)Math.Min(b.Length, size - total)); if (n <= 0) throw new EndOfStreamException();
                dst.Write(b, 0, n); total += n;
                if (progress != null && clock.ElapsedMilliseconds >= 220 && total < size) { progress(total); clock.Restart(); }
            }
        }
        public static string Hex(byte[] b) { return BitConverter.ToString(b).Replace("-", "").ToLowerInvariant(); }
        public static byte[] Secret() { byte[] b = new byte[16]; using (var r = RandomNumberGenerator.Create()) r.GetBytes(b); return b; }
        public static bool Same(byte[] a, byte[] b) {
            if (a == null || b == null || a.Length != b.Length) return false;
            int diff = 0; for (int i = 0; i < a.Length; i++) diff |= a[i] ^ b[i]; return diff == 0;
        }
        public static string SafeName(string name) {
            if (String.IsNullOrWhiteSpace(name) || name.Length > 200 || name != name.Trim() || name.EndsWith(".") ||
                name.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0 || name.Any(c => Char.IsControl(c) || Char.GetUnicodeCategory(c) == System.Globalization.UnicodeCategory.Format) ||
                Regex.IsMatch(name.Split('.')[0].TrimEnd(), @"^(CON|PRN|AUX|NUL|COM[0-9¹²³]|LPT[0-9¹²³]|CONIN\$|CONOUT\$)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
                throw new ProtocolError("文件名不适合在 Windows 保存，请先重命名。");
            return name;
        }
        public static string SaveUnique(string temporary, string directory, string name) {
            string stem = Path.GetFileNameWithoutExtension(name), ext = Path.GetExtension(name);
            for (int i = 0; i < 10000; i++) {
                string candidate = i == 0 ? name : stem + " (" + i + ")" + ext; string destination = Path.Combine(directory, candidate);
                if (File.Exists(destination) || Directory.Exists(destination)) continue;
                try { File.Move(temporary, destination); return candidate; }
                catch (IOException) { if (!File.Exists(destination) && !Directory.Exists(destination)) throw; }
            }
            throw new IOException();
        }
        public static string Size(long bytes) {
            if (bytes < 1024) return bytes + " B";
            if (bytes < 1024 * 1024) return (bytes / 1024d).ToString("0.#") + " KB";
            if (bytes < 1024L * 1024 * 1024) return (bytes / (1024d * 1024)).ToString("0.#") + " MB";
            return (bytes / (1024d * 1024 * 1024)).ToString("0.##") + " GB";
        }
    }
    internal sealed class ProtocolError : Exception { public ProtocolError(string message) : base(message) {} }
    internal sealed class SharedFile {
        public readonly string Id, PathName, Name;
        public readonly long Length;
        public SharedFile(string path) {
            var file = new FileInfo(path); PathName = file.FullName; Name = Wire.SafeName(file.Name); Length = file.Length; Id = Guid.NewGuid().ToString("N");
            if (Length > Wire.MaxFile) throw new ProtocolError("单个文件不能超过 20 GB。");
        }
    }
    internal sealed class TransferServer : IDisposable {
        public const int MaxShared = 200;
        private readonly object gate = new object();
        private readonly List<SharedFile> files = new List<SharedFile>();
        private readonly HashSet<TcpClient> clients = new HashSet<TcpClient>();
        private readonly TcpListener listener;
        private readonly string directory, host, fingerprint;
        private readonly X509Certificate2 certificate;
        private byte[] invitation, session;
        private readonly UdpClient discovery;
        private readonly string shortCode = ShortPairing.NewCode();
        private int shortAttempts;
        public string ShortCode { get { lock (gate) return !stopped && invitation != null && shortAttempts < ShortPairing.MaxAttempts ? shortCode : null; } }
        public bool DiscoveryAvailable { get { return discovery != null; } }
        public event Action ShortCodeDisabled;
        private bool stopped, acceptDone;
        public event Action Paired;
        public event Action<string, int> Transfer;
        public event Action Faulted;
        public int Port { get; private set; }
        public string Address { get { return host + ":" + Port; } }
        public bool IsPaired { get { lock (gate) return session != null; } }
        public TransferServer(IPAddress address, int port, string folder) {
            host = address.ToString(); directory = Path.GetFullPath(folder); Directory.CreateDirectory(directory);
            certificate = CreateCertificate();
            using (var sha = SHA256.Create()) fingerprint = Wire.Hex(sha.ComputeHash(certificate.RawData));
            invitation = Wire.Secret();
            listener = new TcpListener(address, port);
            try {
                listener.ExclusiveAddressUse = true; listener.Start(16);
                Port = ((IPEndPoint)listener.LocalEndpoint).Port;
            } catch { listener.Stop(); certificate.Dispose(); throw; }
            discovery = ShortPairing.Listen(Port, () => ShortCode != null);
            Task.Run((Action)Accept);
        }
        private static X509Certificate2 CreateCertificate() {
            using (var key = RSA.Create(2048)) {
                var req = new CertificateRequest("CN=Wangdu Local Transfer", key, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment, true));
                using (var temp = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(1))) {
                    string password = Wire.Hex(Wire.Secret());
                    return new X509Certificate2(temp.Export(X509ContentType.Pfx, password), password, X509KeyStorageFlags.UserKeySet);
                }
            }
        }
        public string InvitationCode {
            get { lock (gate) { return invitation == null ? null : "LT1:" + Address + ":" + fingerprint + ":" + Wire.Hex(invitation); } }
        }
        public void Add(SharedFile file) {
            lock (gate) {
                if (files.Any(f => String.Equals(f.PathName, file.PathName, StringComparison.OrdinalIgnoreCase))) return;
                if (files.Count >= MaxShared) throw new ProtocolError("共享列表最多添加 200 个文件。");
                files.Add(file);
            }
        }
        public void Remove(SharedFile file) { lock (gate) files.RemoveAll(f => f.Id == file.Id); }
        private void Accept() {
            try {
                while (true) {
                    TcpClient client = listener.AcceptTcpClient();
                    lock (gate) {
                        if (stopped || clients.Count >= 8) { client.Close(); continue; }
                        clients.Add(client);
                    }
                    Task.Run(() => Handle(client));
                }
            } catch (SocketException) { NotifyFault(); }
              catch (ObjectDisposedException) { NotifyFault(); }
            finally { lock (gate) { acceptDone = true; ReleaseCertificate(); } }
        }
        private void NotifyFault() { lock (gate) { if (!stopped) { var handler = Faulted; if (handler != null) handler(); } } }
        private void Handle(TcpClient client) {
            try {
                using (client) {
                    client.ReceiveTimeout = 30000; client.SendTimeout = 30000; client.NoDelay = true;
                    using (var tls = new SslStream(client.GetStream())) {
                        tls.AuthenticateAsServer(certificate, false, SslProtocols.Tls12, false);
                        Request(tls);
                    }
                }
            } catch (IOException) {} catch (SocketException) {} catch (AuthenticationException) {} catch (ObjectDisposedException) {} catch (CryptographicException) {} catch (DecoderFallbackException) {}
            finally { lock (gate) { clients.Remove(client); ReleaseCertificate(); } }
        }
        private void Request(Stream tls) {
            if (Wire.Text(tls, 8) != "LT1") return;
            int op = tls.ReadByte(); if (op == 5) { PairShort(tls); return; }
            if (op < 1 || op > 4) return;
            byte[] presented = Wire.Bytes(tls, 16);
            if (op == 1) {
                CompletePair(tls, presented); return;
            }
            bool authorized; lock (gate) authorized = !stopped && Wire.Same(session, presented);
            if (!authorized) { Error(tls, "配对已失效，请重新配对。"); return; }
            if (op == 2) {
                SharedFile[] snapshot; lock (gate) snapshot = files.ToArray();
                tls.WriteByte(0); Wire.Int(tls, snapshot.Length);
                foreach (var entry in snapshot) { Wire.Text(tls, entry.Id); Wire.Text(tls, entry.Name); Wire.Long(tls, entry.Length); }
                tls.Flush();
            } else if (op == 3) Upload(tls); else Download(tls);
        }
        private void PairShort(Stream s) {
            bool allowed, last;
            lock (gate) {
                allowed = !stopped && invitation != null && shortAttempts < ShortPairing.MaxAttempts;
                last = allowed && ++shortAttempts == ShortPairing.MaxAttempts;
            }
            if (!allowed) { Error(s, ShortPairing.Unavailable); return; }
            if (last) { var disabled = ShortCodeDisabled; if (disabled != null) disabled(); }
            s.ReadTimeout = s.WriteTimeout = ShortPairing.TimeLimit;
            s.WriteByte(0); s.Flush();
            // Bind proof of the short code to the certificate on this TLS connection.
            try { ShortPairing.Confirm(s, shortCode, fingerprint, true); }
            catch (Org.BouncyCastle.Crypto.CryptoException) { return; }
            CompletePair(s, null);
        }
        private void CompletePair(Stream s, byte[] presented) {
            byte[] newSession = null;
            lock (gate) {
                if (!stopped && invitation != null && (presented == null || Wire.Same(invitation, presented))) {
                    invitation = null; session = newSession = Wire.Secret();
                }
            }
            if (newSession == null) { Error(s, ShortPairing.Unavailable); return; }
            var paired = Paired; if (paired != null) paired();
            s.WriteByte(0); s.Write(newSession, 0, newSession.Length); s.Flush();
        }
        private static void Error(Stream s, string msg) { s.WriteByte(1); Wire.Text(s, msg); s.Flush(); }
        private void Upload(Stream s) {
            string name = null, temporary = null, savedName = null;
            bool ready = false;
            try {
                name = Wire.SafeName(Wire.Text(s, 1024)); long length = Wire.Long(s);
                if (length < 0 || length > Wire.MaxFile) throw new ProtocolError("单个文件不能超过 20 GB。");
                temporary = Path.Combine(directory, ".wangdu-" + Guid.NewGuid().ToString("N") + ".part");
                using (var f = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
                    ready = true; Report("正在接收 · " + name, 0); s.WriteByte(0); s.Flush();
                    Wire.Copy(s, f, length, n => Report("正在接收 · " + name, Percent(n, length)));
                }
                lock (gate) {
                    if (stopped) throw new IOException();
                    savedName = Wire.SaveUnique(temporary, directory, name); temporary = null;
                }
                Report("已接收 · " + savedName, 100);
            } catch (ProtocolError e) { Error(s, e.Message); return; }
              catch (DecoderFallbackException) { Error(s, "文件名编码无效。"); return; }
              catch (IOException) { Error(s, "接收未完成，请检查连接和本机剩余空间。"); return; }
              catch (UnauthorizedAccessException) { Error(s, "本机无权写入接收目录。"); return; }
            finally {
                if (temporary != null) try { File.Delete(temporary); } catch (IOException) {} catch (UnauthorizedAccessException) {}
                if (ready && savedName == null) Report("接收未完成 · " + name, -1);
            }
            s.WriteByte(0); Wire.Text(s, savedName); s.Flush();
        }
        private void Download(Stream s) {
            string id = Wire.Text(s, 32); SharedFile file;
            lock (gate) file = files.FirstOrDefault(f => f.Id == id);
            if (file == null) { Error(s, "此文件已从共享列表移除。"); return; }
            FileStream fstream;
            try { fstream = new FileStream(file.PathName, FileMode.Open, FileAccess.Read, FileShare.Read); }
            catch (IOException) { Error(s, "无法读取源文件，请在对方设备上重新添加。"); return; }
            catch (UnauthorizedAccessException) { Error(s, "本机无权读取该源文件。"); return; }
            using (fstream) {
                if (fstream.Length != file.Length) { Error(s, "源文件大小已变化，请在对方设备上重新添加。"); return; }
                Report("正在发送 · " + file.Name, 0);
                try {
                    s.WriteByte(0); Wire.Long(s, file.Length);
                    Wire.Copy(fstream, s, file.Length, n => Report("正在发送 · " + file.Name, Percent(n, file.Length))); s.Flush();
                    if (s.ReadByte() != 0) throw new EndOfStreamException();
                    Report("对方已接收 · " + file.Name, 100);
                } catch (IOException) { Report("发送未完成 · " + file.Name, -1); }
            }
        }
        private static int Percent(long n, long total) { return (int)(n * 100 / Math.Max(1, total)); }
        private void Report(string text, int value) { var handler = Transfer; if (handler != null) handler(text, value); }
        private void ReleaseCertificate() { if (stopped && acceptDone && clients.Count == 0) certificate.Dispose(); }
        public void Dispose() {
            lock (gate) {
                if (stopped) return;
                stopped = true; invitation = null; session = null; listener.Stop(); if (discovery != null) discovery.Close();
                foreach (var client in clients) client.Close(); ReleaseCertificate();
            }
        }
    }
}


