using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.RegularExpressions;

namespace Wangdu {
    internal sealed class TransferClient : IDisposable {
        internal sealed class Entry {
            public readonly string Id, Name;
            public readonly long Length;
            public Entry(string id, string name, long length) { Id = id; Name = name; Length = length; }
            public override string ToString() { return Name + "   ·   " + Wire.Size(Length); }
        }
        private readonly IPAddress host;
        private readonly int port;
        private readonly byte[] pin, credential;
        private readonly object gate = new object();
        private TcpClient active;
        private bool closed;
        private TransferClient(IPAddress address, int port, byte[] pin, byte[] credential) {
            host = address; this.port = port; this.pin = pin; this.credential = credential;
        }
        public string Address { get { return host + ":" + port; } }
        private static byte[] Unhex(string value) {
            var result = new byte[value.Length / 2];
            for (int i = 0; i < result.Length; i++) result[i] = Convert.ToByte(value.Substring(i * 2, 2), 16);
            return result;
        }
        public static TransferClient Pair(string code) {
            code = code.Trim();
            if (Regex.IsMatch(code, @"\A[0-9]{6}\z")) return DiscoverAndPair(code);
            var match = Regex.Match(code, @"\ALT1:((?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}):([0-9]{1,5}):([a-fA-F0-9]{64}):([a-fA-F0-9]{32})\z");
            IPAddress address; int port;
            if (!match.Success || !IPAddress.TryParse(match.Groups[1].Value, out address) || address.ToString() != match.Groups[1].Value ||
                address.GetAddressBytes()[0] == 0 || address.GetAddressBytes()[0] >= 224 || IPAddress.IsLoopback(address) ||
                !Int32.TryParse(match.Groups[2].Value, out port) || port < 1 || port > 65535)
                throw new ProtocolError("配对码无效。请填写开启方当前显示的 6 位数字。");
            byte[] pin = Unhex(match.Groups[3].Value);
            using (var client = new TransferClient(address, port, pin, Unhex(match.Groups[4].Value))) {
                return client.Request(1, s => { s.Flush(); Check(s); return new TransferClient(address, port, pin, Wire.Bytes(s, 16)); });
            }
        }
        private enum PairStage { Tcp, Tls, Protocol, Verify, Finish }
        private sealed class PairFailure : Exception {
            public readonly PairStage Stage;
            public PairFailure(PairStage stage, Exception cause) : base(cause.Message, cause) { Stage = stage; }
        }
        private static TransferClient DiscoverAndPair(string code) {
            List<IPEndPoint> targets;
            try { targets = ShortPairing.Discover(); }
            catch (SocketException) { throw new ProtocolError("［发现］无法搜索同网设备，请检查本机网络和防火墙。"); }
            catch (System.Net.NetworkInformation.NetworkInformationException) { throw new ProtocolError("［发现］无法读取本机网络，请检查 Wi-Fi 或网线。"); }
            if (targets.Count == 0) throw new ProtocolError("［发现］没有找到等待配对的设备。请确认两端都已更新、在同一网络，并且对方仍显示配对码。");
            PairFailure furthest = null;
            foreach (var target in targets) {
                try { return PairShort(code, target); }
                catch (PairFailure e) { if (furthest == null || e.Stage.CompareTo(furthest.Stage) > 0) furthest = e; }
            }
            throw DescribePairFailure(furthest);
        }
        private static ProtocolError DescribePairFailure(PairFailure failure) {
            switch (failure.Stage) {
                case PairStage.Tcp: return new ProtocolError("［TCP］找到了设备，但连不上文件服务。请确认网卡选对，并检查防火墙或访客网络隔离。");
                case PairStage.Tls: return new ProtocolError(DescribeTlsFailure(failure.InnerException));
                case PairStage.Protocol: return new ProtocolError("［配对请求］安全连接已建立，但对方未接受配对。请重新开启连接，并确认两端都已更新。");
                case PairStage.Verify: return new ProtocolError(failure.InnerException is IOException ?
                    "［验码］校验过程中连接中断或超时。请保持对方开启，并使用当前的 6 位码重试。" :
                    "［验码］6 位配对码未通过验证。请核对开启方当前显示的数字。");
                default: return new ProtocolError("［确认］验码已通过，但未收到配对确认。请在开启方关闭后重新开启连接。");
            }
        }
        private enum CertificateTime { Valid, NotYetValid, Expired }
        private static CertificateTime CheckCertificateTime(X509Certificate2 cert) {
            DateTime now = DateTime.UtcNow;
            if (now < cert.NotBefore.ToUniversalTime()) return CertificateTime.NotYetValid;
            if (now > cert.NotAfter.ToUniversalTime()) return CertificateTime.Expired;
            return CertificateTime.Valid;
        }
        private static string DescribeTlsFailure(Exception error) {
            for (Exception cause = error; cause != null; cause = cause.InnerException) {
                var validation = cause as ProtocolError;
                if (validation != null) return "［TLS］" + validation.Message;
                var timedOut = cause as SocketException;
                if (cause is TimeoutException || (timedOut != null && timedOut.SocketErrorCode == SocketError.TimedOut))
                    return "［TLS］安全握手超时。请让对方保持开启后重试。";
            }
            for (Exception cause = error; cause != null; cause = cause.InnerException) {
                var native = cause as Win32Exception;
                if (native == null) continue;
                uint code = unchecked((uint)native.NativeErrorCode);
                string reason = code == 0x80090331u ? "两端未能协商共同的加密算法" : "安全握手失败";
                return "［TLS］" + reason + "（错误码 0x" + code.ToString("X8") + "）。";
            }
            string detail = error is IOException ? "安全握手期间连接中断" : "安全握手失败";
            return "［TLS］" + detail + "（错误码 0x" + unchecked((uint)error.HResult).ToString("X8") + "）。";
        }
        private static TransferClient PairShort(string code, IPEndPoint endpoint) {
            byte[] pin = null;
            CertificateTime certTime = CertificateTime.Valid;
            PairStage stage = PairStage.Tcp;
            try {
                using (var tcp = new TcpClient(AddressFamily.InterNetwork)) {
                    var pending = tcp.BeginConnect(endpoint.Address, endpoint.Port, null, null);
                    using (var wait = pending.AsyncWaitHandle) { if (!wait.WaitOne(3500)) throw new TimeoutException(); tcp.EndConnect(pending); }
                    tcp.ReceiveTimeout = tcp.SendTimeout = ShortPairing.TimeLimit; tcp.NoDelay = true;
                    stage = PairStage.Tls;
                    // The certificate is tentative until the authenticated short-code exchange succeeds.
                    using (var tls = new SslStream(tcp.GetStream(), false, (sender, cert, chain, errors) => {
                        if (cert == null) return false;
                        using (var x = new X509Certificate2(cert)) using (var sha = SHA256.Create()) {
                            certTime = CheckCertificateTime(x);
                            if (certTime != CertificateTime.Valid) return false;
                            pin = sha.ComputeHash(x.RawData); return true;
                        }
                    })) {
                        tls.AuthenticateAsClient(endpoint.Address.ToString(), null, SslProtocols.Tls12, false);
                        stage = PairStage.Protocol;
                        Wire.Text(tls, "LT1"); tls.WriteByte(5); tls.Flush(); Check(tls);
                        stage = PairStage.Verify;
                        ShortPairing.Confirm(tls, code, Wire.Hex(pin), false);
                        stage = PairStage.Finish;
                        Check(tls); return new TransferClient(endpoint.Address, endpoint.Port, pin, Wire.Bytes(tls, 16));
                    }
                }
            } catch (AuthenticationException e) {
                if (stage == PairStage.Tls && certTime != CertificateTime.Valid) {
                    string reason = certTime == CertificateTime.NotYetValid ? "对方证书尚未生效" : "对方证书已过期";
                    throw new PairFailure(stage, new ProtocolError(reason + "。请开启两端的自动日期和时间，再重新开启连接。"));
                }
                throw new PairFailure(stage, e);
            }
            catch (SocketException e) { throw new PairFailure(stage, e); }
            catch (TimeoutException e) { throw new PairFailure(stage, e); }
            catch (InvalidDataException e) { throw new PairFailure(stage, e); }
            catch (IOException e) { throw new PairFailure(stage, e); }
            catch (Org.BouncyCastle.Crypto.CryptoException e) { throw new PairFailure(stage, e); }
            catch (CryptographicException e) { throw new PairFailure(stage, e); }
            catch (ProtocolError e) { throw new PairFailure(stage, e); }
        }
        private bool Validate(object sender, X509Certificate cert, X509Chain chain, SslPolicyErrors errors) {
            if (cert == null) return false;
            using (var x = new X509Certificate2(cert)) using (var sha = SHA256.Create()) {
                return CheckCertificateTime(x) == CertificateTime.Valid && Wire.Same(pin, sha.ComputeHash(x.RawData));
            }
        }
        private T Request<T>(int operation, Func<Stream, T> work) {
            using (var tcp = new TcpClient(AddressFamily.InterNetwork)) {
                lock (gate) { if (closed || active != null) throw new IOException(); active = tcp; }
                try {
                    var pending = tcp.BeginConnect(host, port, null, null);
                    using (var wait = pending.AsyncWaitHandle) { if (!wait.WaitOne(6500)) throw new TimeoutException(); tcp.EndConnect(pending); }
                    tcp.ReceiveTimeout = tcp.SendTimeout = 30000; tcp.NoDelay = true;
                    using (var tls = new SslStream(tcp.GetStream(), false, Validate)) {
                        tls.AuthenticateAsClient(host.ToString(), null, SslProtocols.Tls12, false);
                        Wire.Text(tls, "LT1"); tls.WriteByte((byte)operation);
                        lock (gate) { if (closed) throw new IOException(); tls.Write(credential, 0, credential.Length); }
                        return work(tls);
                    }
                } finally { lock (gate) { if (active == tcp) active = null; } }
            }
        }
        private static void Check(Stream s) {
            int status = s.ReadByte();
            if (status == 1) throw new ProtocolError(Wire.Text(s, 1024));
            if (status != 0) throw new InvalidDataException();
        }
        public List<Entry> List() {
            return Request(2, s => {
                s.Flush(); Check(s);
                int count = Wire.Int(s); if (count < 0 || count > TransferServer.MaxShared) throw new InvalidDataException();
                var entries = new List<Entry>(count);
                for (int i = 0; i < count; i++) {
                    string id = Wire.Text(s, 32), name = Wire.SafeName(Wire.Text(s, 1024)); long len = Wire.Long(s);
                    if (!Regex.IsMatch(id, @"\A[0-9a-f]{32}\z") || len < 0 || len > Wire.MaxFile) throw new InvalidDataException();
                    entries.Add(new Entry(id, name, len));
                }
                return entries;
            });
        }
        public string Upload(string path, Action<long, long> progress) {
            using (var f = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read)) {
                long len = f.Length; string name = Wire.SafeName(Path.GetFileName(path));
                if (len > Wire.MaxFile) throw new ProtocolError("单个文件不能超过 20 GB。");
                return Request(3, s => {
                    Wire.Text(s, name); Wire.Long(s, len); s.Flush(); Check(s);
                    Wire.Copy(f, s, len, n => { if (progress != null) progress(n, len); }); s.Flush(); Check(s);
                    return Wire.Text(s, 1024);
                });
            }
        }
        public string Download(Entry entry, string folder, Action<long, long> progress) {
            Directory.CreateDirectory(folder);
            string partial = Path.Combine(folder, ".wangdu-" + Guid.NewGuid().ToString("N") + ".part");
            try {
                return Request(4, s => {
                    Wire.Text(s, entry.Id); s.Flush(); Check(s);
                    long size = Wire.Long(s); if (size != entry.Length) throw new InvalidDataException();
                    using (var f = new FileStream(partial, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                        Wire.Copy(s, f, size, n => { if (progress != null) progress(n, size); });
                    string saved = Wire.SaveUnique(partial, folder, Wire.SafeName(entry.Name));
                    try { s.WriteByte(0); s.Flush(); } catch (IOException) {} catch (ObjectDisposedException) {}
                    return saved;
                });
            } finally { try { File.Delete(partial); } catch (IOException) {} catch (UnauthorizedAccessException) {} }
        }
        public void Dispose() {
            lock (gate) { closed = true; Array.Clear(credential, 0, credential.Length); if (active != null) active.Close(); }
        }
    }
}
