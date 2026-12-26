package cn.wangdu.transfer;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;

/** Exercises the same listener and TLS identity implementation used by the APK. */
public final class HostFixture {
    public static void main(String[] args) throws Exception {
        Path work = Paths.get(args[0]), inbox = Files.createDirectories(work.resolve("recv"));
        byte[] payload = new byte[1024 * 1024 + 7]; new SecureRandom().nextBytes(payload);
        Path source = Files.write(work.resolve("电脑 sample.bin"), payload);
        Path empty = Files.write(work.resolve("empty.bin"), new byte[0]);
        Files.write(inbox.resolve("same.txt"), "keep".getBytes(StandardCharsets.UTF_8));
        AndroidIdentity identity = args.length > 2 ? new AndroidIdentity(System.currentTimeMillis() + 3L * 86400000L) : new AndroidIdentity();
        identity.certificate.verify(identity.certificate.getPublicKey());
        try (Host host = new Host((Inet4Address)InetAddress.getByName(args[1]), identity.context, identity.certificate,
                inbox.toFile(), new Host.Events() {
                    @Override public void paired() {}
                    @Override public void status(String text, int percent) {}
                    @Override public void received() {}
                    @Override public void fault() { System.err.println("Listener fault"); }
                })) {
            host.add(source.getFileName().toString(), Files.copy(source, work.resolve("share.bin")).toFile());
            host.add(empty.getFileName().toString(), Files.copy(empty, work.resolve("share-empty.bin")).toFile());
            if (!host.discoveryAvailable() || host.shortCode() == null) throw new IllegalStateException("Short code unavailable");
            Files.write(work.resolve("pin"), host.shortCode().getBytes(StandardCharsets.UTF_8));
            Files.write(work.resolve("invite.tmp"), host.invitation().getBytes(StandardCharsets.UTF_8));
            Files.move(work.resolve("invite.tmp"), work.resolve("invite"));
            for (int i = 0; i < 800 && !Files.exists(work.resolve("done")); i++) Thread.sleep(100);
        }
    }
}
