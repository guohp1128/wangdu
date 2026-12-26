using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Threading.Tasks;
using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Math;

namespace Wangdu {
    internal static class ShortPairing {
        private const int DiscoveryPort = 47742;
        private const int DiscoveryMillis = 1500, MaxDevices = 8;
        public const int TimeLimit = 12000, MaxAttempts = 8;
        private static readonly byte[] Probe = Encoding.ASCII.GetBytes("WANGDU-PIN1?");
        private static readonly byte[] Reply = Encoding.ASCII.GetBytes("WANGDU-PIN1!");
        public const string Unavailable = "配对码不可用，请关闭并重新开启连接，或使用二维码。";

        public static string NewCode() {
            byte[] b = new byte[4]; uint value;
            using (var rng = RandomNumberGenerator.Create()) {
                do { rng.GetBytes(b); value = BitConverter.ToUInt32(b, 0); } while (value >= 4294000000u);
            }
            return (value % 1000000u).ToString("D6", CultureInfo.InvariantCulture);
        }
        public static UdpClient Listen(int port, Func<bool> available) {
            UdpClient udp = null;
            try {
                udp = new UdpClient(AddressFamily.InterNetwork); udp.ExclusiveAddressUse = true;
                udp.Client.Bind(new IPEndPoint(IPAddress.Any, DiscoveryPort));
            } catch (SocketException) { if (udp != null) udp.Close(); return null; }
            var response = new byte[Reply.Length + 2]; Reply.CopyTo(response, 0);
            response[Reply.Length] = (byte)(port >> 8); response[Reply.Length + 1] = (byte)port;
            Task.Run(() => {
                try {
                    while (true) {
                        IPEndPoint sender = null;
                        if (Wire.Same(udp.Receive(ref sender), Probe) && available()) {
                            try { udp.Send(response, response.Length, sender); }
                            catch (SocketException) { /* A reply route can disappear when Wi-Fi changes. */ }
                        }
                    }
                } catch (SocketException) {} catch (ObjectDisposedException) {}
                finally { udp.Close(); }
            });
            return udp;
        }
        public static List<IPEndPoint> Discover() {
            var devices = new List<IPEndPoint>();
            var broadcasts = new HashSet<IPAddress> { IPAddress.Broadcast };
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces()) {
                if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (var binding in nic.GetIPProperties().UnicastAddresses) {
                    if (binding.Address.AddressFamily != AddressFamily.InterNetwork || binding.IPv4Mask == null) continue;
                    byte[] ip = binding.Address.GetAddressBytes(), mask = binding.IPv4Mask.GetAddressBytes();
                    if (mask[3] >= 254) continue;
                    for (int i = 0; i < ip.Length; i++) ip[i] |= (byte)~mask[i];
                    broadcasts.Add(new IPAddress(ip));
                }
            }
            using (var udp = new UdpClient(AddressFamily.InterNetwork)) {
                udp.EnableBroadcast = true; udp.Client.Bind(new IPEndPoint(IPAddress.Any, 0));
                var clock = Stopwatch.StartNew();
                SendProbes(udp, broadcasts);
                bool retried = false;
                while (clock.ElapsedMilliseconds < DiscoveryMillis && devices.Count < MaxDevices) {
                    if (!retried && clock.ElapsedMilliseconds >= 400) { SendProbes(udp, broadcasts); retried = true; }
                    int remaining = (retried ? DiscoveryMillis : 400) - (int)clock.ElapsedMilliseconds;
                    udp.Client.ReceiveTimeout = Math.Max(1, remaining);
                    IPEndPoint sender = null; byte[] packet;
                    try { packet = udp.Receive(ref sender); }
                    catch (SocketException e) { if (e.SocketErrorCode == SocketError.TimedOut) continue; throw; }
                    if (sender.Port != DiscoveryPort || packet.Length != Reply.Length + 2 ||
                        IPAddress.IsLoopback(sender.Address) || sender.Address.GetAddressBytes()[0] == 0 || sender.Address.GetAddressBytes()[0] >= 224) continue;
                    bool valid = true;
                    for (int i = 0; i < Reply.Length; i++) if (packet[i] != Reply[i]) valid = false;
                    int port = (packet[Reply.Length] << 8) | packet[Reply.Length + 1];
                    var target = new IPEndPoint(sender.Address, port);
                    if (valid && port > 0 && !devices.Contains(target)) devices.Add(target);
                }
            }
            return devices;
        }
        private static void SendProbes(UdpClient udp, IEnumerable<IPAddress> broadcasts) {
            foreach (var address in broadcasts) {
                try { udp.Send(Probe, Probe.Length, new IPEndPoint(address, DiscoveryPort)); }
                catch (SocketException) { /* Other interfaces may still be reachable. */ }
            }
        }
        public static void Confirm(Stream stream, string code, string fingerprint, bool host) {
            const string clientId = "wangdu-pin1-client";
            string serverId = "wangdu-pin1-host:" + fingerprint;
            string remoteId = host ? clientId : serverId;
            var participant = new JPakeParticipant(host ? serverId : clientId, code.ToCharArray(), JPakePrimeOrderGroups.NIST_3072);
            var first = participant.CreateRound1PayloadToSend();
            Write(stream, first.Gx1, first.Gx2, first.KnowledgeProofForX1[0], first.KnowledgeProofForX1[1],
                first.KnowledgeProofForX2[0], first.KnowledgeProofForX2[1]);
            participant.ValidateRound1PayloadReceived(new JPakeRound1Payload(remoteId, Read(stream), Read(stream), Proof(stream), Proof(stream)));
            var second = participant.CreateRound2PayloadToSend();
            Write(stream, second.A, second.KnowledgeProofForX2s[0], second.KnowledgeProofForX2s[1]);
            participant.ValidateRound2PayloadReceived(new JPakeRound2Payload(remoteId, Read(stream), Proof(stream)));
            var key = participant.CalculateKeyingMaterial();
            Write(stream, participant.CreateRound3PayloadToSend(key).MacTag);
            participant.ValidateRound3PayloadReceived(new JPakeRound3Payload(remoteId, Read(stream, true)), key);
        }
        private static BigInteger[] Proof(Stream s) { return new[] { Read(s), Read(s) }; }
        private static BigInteger Read(Stream s, bool tag = false) {
            int size = Wire.Int(s); if (size < 1 || size > (tag ? 32 : 385)) throw new InvalidDataException();
            var value = new BigInteger(Wire.Bytes(s, size));
            if (!tag && value.SignValue < 0) throw new InvalidDataException();
            return value;
        }
        private static void Write(Stream s, params BigInteger[] values) {
            foreach (var value in values) { byte[] b = value.ToByteArray(); Wire.Int(s, b.Length); s.Write(b, 0, b.Length); }
            s.Flush();
        }
    }
}
