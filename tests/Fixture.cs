using System;
using System.IO;
using System.Linq;
using System.Security.Authentication;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Threading;
using Wangdu;

internal static class Fixture {
    private static int Main(string[] args) {
        if (args.Length == 2 && args[1] == "--join") { Join(args[0]); return 0; }
        if (args.Length == 2 && args[1] == "--future-tls") {
            string pin = File.ReadAllText(Path.Combine(args[0], "pin")).Trim();
            try { using (TransferClient.Pair(pin)) { throw new InvalidOperationException("Future certificate accepted"); } }
            catch (ProtocolError e) { Verify(e.Message.StartsWith("［TLS］对方证书尚未生效", StringComparison.Ordinal), "future certificate diagnosed before PIN exchange"); }
            return 0;
        }
        string work = args[0]; string inbox = Path.Combine(work, "recv"); Directory.CreateDirectory(inbox);
        File.WriteAllText(Path.Combine(inbox, "same.txt"), "keep");
        string source = Path.Combine(work, "电脑 sample.bin"); var payload = new byte[1024 * 1024 + 7];
        using (var random = RandomNumberGenerator.Create()) random.GetBytes(payload);
        File.WriteAllBytes(source, payload);
        string empty = Path.Combine(work, "empty.bin"); File.WriteAllBytes(empty, new byte[0]);
        var best = IPAddress.Parse(args[1]);
        if (IPAddress.IsLoopback(best)) { Console.Error.WriteLine("Expected a network interface IPv4"); return 2; }
        using (var server = new TransferServer(best, 0, inbox)) {
            server.Add(new SharedFile(source)); server.Add(new SharedFile(empty));
            if (!server.DiscoveryAvailable || server.ShortCode == null) throw new InvalidOperationException("Short code unavailable");
            File.WriteAllText(Path.Combine(work, "pin"), server.ShortCode);
            File.WriteAllText(Path.Combine(work, "invite.tmp"), server.InvitationCode);
            File.Move(Path.Combine(work, "invite.tmp"), Path.Combine(work, "invite"));
            for (int i = 0; i < 800 && !File.Exists(Path.Combine(work, "done")); i++) Thread.Sleep(100);
        }
        return 0;
    }
    private static void Verify(bool condition, string label) {
        if (!condition) throw new InvalidOperationException(label);
        Console.WriteLine("PASS C# client: " + label);
    }
    private static void Rejected<T>(Action operation, string label) where T : Exception {
        try { operation(); } catch (T) { Verify(true, label); return; }
        throw new InvalidOperationException(label);
    }
    private static void Join(string work) {
        string code = File.ReadAllText(Path.Combine(work, "invite")).Trim();
        string[] parts = code.Split(':'); string pin = parts[3];
        parts[3] = (pin.StartsWith("a") ? "b" : "a") + pin.Substring(1);
        Rejected<AuthenticationException>(() => TransferClient.Pair(String.Join(":", parts)), "wrong certificate fingerprint rejected");
        parts[3] = pin; string invite = parts[4]; parts[4] = (invite.StartsWith("a") ? "b" : "a") + invite.Substring(1);
        Rejected<ProtocolError>(() => TransferClient.Pair(String.Join(":", parts)), "wrong invitation rejected");
        string destination = Path.Combine(work, "download"); Directory.CreateDirectory(destination);
        string digits = File.ReadAllText(Path.Combine(work, "pin")).Trim();
        Verify(System.Text.RegularExpressions.Regex.IsMatch(digits, @"\A[0-9]{6}\z"), "six-digit PIN");
        string wrong = (digits.StartsWith("0") ? "1" : "0") + digits.Substring(1);
        try {
            using (TransferClient.Pair(wrong)) { throw new InvalidOperationException("Wrong PIN paired"); }
        } catch (ProtocolError e) { Verify(e.Message.StartsWith("［验码］", StringComparison.Ordinal), "wrong short code rejected at verification"); }
        bool link = File.Exists(Path.Combine(work, "use-link"));
        using (var client = link ? TransferClient.Pair(code) : TransferClient.Pair(digits)) {
            Verify(true, link ? "pairing link succeeded" : "UDP discovery and short code pairing succeeded");
            var endpoint = new IPEndPoint(IPAddress.Parse(parts[1]), Int32.Parse(parts[2]));
            Verify(!ShortPairing.Discover().Contains(endpoint), "paired host stops advertising short codes");
            Rejected<ProtocolError>(() => TransferClient.Pair(code), "invitation cannot be reused");
            var entries = client.List(); Verify(entries.Count == 2, "file list");
            foreach (var entry in entries) {
                string existing = Path.Combine(destination, entry.Name); File.WriteAllText(existing, "keep");
                string saved = client.Download(entry, destination, null);
                Verify(saved != entry.Name && File.ReadAllText(existing) == "keep" &&
                    File.ReadAllBytes(Path.Combine(destination, saved)).SequenceEqual(File.ReadAllBytes(Path.Combine(work, entry.Name))),
                    "download matches and does not overwrite (" + entry.Length + " bytes)");
            }
            string upload = Path.Combine(destination, "电脑发送.bin"); byte[] payload = File.ReadAllBytes(Path.Combine(work, entries.First(e => e.Length > 0).Name));
            File.WriteAllBytes(upload, payload); string uploaded = client.Upload(upload, null);
            Verify(File.ReadAllBytes(Path.Combine(work, "recv", uploaded)).SequenceEqual(payload), "upload matches (UTF-8 filename)");
            string empty = Path.Combine(destination, "same.txt"); File.WriteAllBytes(empty, new byte[0]);
            Verify(client.Upload(empty, null) == "same (1).txt" && new FileInfo(Path.Combine(work, "recv", "same (1).txt")).Length == 0,
                "duplicate upload without overwrite and empty file");
        }
    }
}

