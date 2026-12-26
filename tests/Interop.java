package cn.wangdu.transfer;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLException;

public final class Interop {
    private static void verify(boolean result, String description) {
        if (!result) throw new AssertionError(description);
        System.out.println("PASS " + description);
    }
    interface Call { void run() throws Exception; }
    private static void rejected(Class<? extends Exception> type, Call call, String description) throws Exception {
        try { call.run(); } catch (Exception e) { if (!type.isInstance(e)) throw e; verify(true, description); return; }
        throw new AssertionError(description);
    }
    public static void main(String[] args) throws Exception {
        Path work = Paths.get(args[0]);
        String invitation = new String(Files.readAllBytes(work.resolve("invite")), StandardCharsets.UTF_8).trim();
        String[] parts = invitation.split(":");
        String original = parts[3]; parts[3] = (original.startsWith("a") ? "b" : "a") + original.substring(1);
        rejected(SSLException.class, () -> Peer.pair(String.join(":", parts)), "wrong certificate fingerprint rejected");
        parts[3] = original; original = parts[4]; parts[4] = (original.startsWith("a") ? "b" : "a") + original.substring(1);
        rejected(Peer.RemoteException.class, () -> Peer.pair(String.join(":", parts)), "wrong invitation rejected");
        String pin = new String(Files.readAllBytes(work.resolve("pin")), StandardCharsets.UTF_8).trim();
        verify(pin.matches("[0-9]{6}"), "six-digit PIN");
        String wrong = (pin.startsWith("0") ? "1" : "0") + pin.substring(1);
        try (Peer ignored = Peer.pair(wrong)) { throw new AssertionError("Wrong PIN paired"); }
        catch (Peer.RemoteException e) { verify(e.getMessage().startsWith("［验码］"), "wrong short code rejected at verification"); }
        boolean link = Files.exists(work.resolve("use-link"));
        try (Peer peer = link ? Peer.pair(invitation) : Peer.pair(pin)) {
            verify(true, link ? "pairing link succeeded" : "UDP discovery and short code pairing succeeded");
            InetSocketAddress endpoint = new InetSocketAddress(parts[1], Integer.parseInt(parts[2]));
            verify(!ShortPairing.discover().contains(endpoint), "paired host stops advertising short codes");
            rejected(Peer.RemoteException.class, () -> Peer.pair(invitation), "invitation cannot be reused");
            List<Peer.Entry> list = peer.list(); verify(list.size() == 2, "file list");
            Path inbox = Files.createDirectories(work.resolve("client-inbox"));
            byte[] keep = "keep".getBytes(StandardCharsets.UTF_8);
            for (Peer.Entry entry : list) {
                Path existing = Files.write(inbox.resolve(entry.name), keep);
                String saved = InboxStorage.download(peer, entry, inbox.toFile(), null);
                int dot = entry.name.lastIndexOf('.');
                verify(saved.equals(entry.name.substring(0, dot) + " (1)" + entry.name.substring(dot)) &&
                    Arrays.equals(keep, Files.readAllBytes(existing)) &&
                    Arrays.equals(Files.readAllBytes(work.resolve(entry.name)), Files.readAllBytes(inbox.resolve(saved))),
                    "download saved to inbox without overwrite: " + entry.size + " bytes");
            }
            Peer.Entry shared = list.stream().filter(entry -> entry.size == 0).findFirst().get();
            Peer.Entry changed = new Peer.Entry(shared.id, "changed.bin", shared.size + 1);
            rejected(IOException.class, () -> InboxStorage.download(peer, changed, inbox.toFile(), null), "changed file size prevents download");
            try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(inbox.resolve(".partials"))) {
                verify(!Files.exists(inbox.resolve(changed.name)) && !leftovers.iterator().hasNext(), "failed download leaves no partial or final file");
            }
            byte[] payload = Files.readAllBytes(work.resolve("电脑 sample.bin"));
            String saved = peer.upload("手机 sample.bin", payload.length, new ByteArrayInputStream(payload), null);
            verify(Arrays.equals(payload, Files.readAllBytes(work.resolve("recv").resolve(saved))), "upload content matches (UTF-8 filename)");
            saved = peer.upload("same.txt", 0, new ByteArrayInputStream(new byte[0]), null);
            verify(saved.equals("same (1).txt") && Files.size(work.resolve("recv").resolve(saved)) == 0 &&
                new String(Files.readAllBytes(work.resolve("recv/same.txt")), StandardCharsets.UTF_8).equals("keep"), "duplicate not overwritten and empty file transferred");
            rejected(Peer.RemoteException.class, () -> peer.upload("../escape.txt", 0, new ByteArrayInputStream(new byte[0]), null), "unsafe filename refused");
            rejected(Peer.RemoteException.class, () -> peer.upload("CON.txt", 0, new ByteArrayInputStream(new byte[0]), null), "Windows reserved filename refused");
            rejected(EOFException.class, () -> peer.upload("abort.bin", 100, new ByteArrayInputStream(new byte[3]), null), "truncated upload reported");
            boolean clean = false;
            for (int i = 0; i < 60 && !clean; i++) {
                Path tmp = work.resolve("recv/.partials"); if (!Files.isDirectory(tmp)) tmp = work.resolve("recv");
                try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(tmp, "*.part")) { clean = !leftovers.iterator().hasNext(); }
                if (!clean) Thread.sleep(50);
            }
            verify(clean && !Files.exists(work.resolve("recv/abort.bin")), "truncated upload leaves no partial file");
        }
    }
}
