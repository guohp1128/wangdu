package cn.wangdu.transfer;

import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;

/** LT1 listener shared by the Android UI and the JVM integration tests. */
final class Host implements Closeable {
    static final int MAX_SHARED = 200;
    interface Events {
        void paired();
        default void shortCodeDisabled() {}
        default void tlsFailed(String reason) {}
        void status(String message, int percent);
        void received();
        void fault();
    }
    private static final class Shared {
        final Peer.Entry entry;
        final File file;
        Shared(Peer.Entry entry, File file) { this.entry = entry; this.file = file; }
    }
    private final DatagramSocket discovery;
    private final SSLServerSocket listener;
    private final String address, fingerprint;
    private final File inbox;
    private final Events events;
    private final ExecutorService workers = Executors.newFixedThreadPool(8);
    private final Set<SSLSocket> clients = new HashSet<>();
    private final Map<String, Shared> shares = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private byte[] invitation = secret(), session;
    private final String shortCode = ShortPairing.newCode(random);
    private int shortAttempts;
    private boolean closed;

    Host(Inet4Address ip, SSLContext context, X509Certificate certificate, File inbox, Events events)
            throws IOException, GeneralSecurityException {
        this.inbox = inbox; this.events = events;
        InboxStorage.ensureFolder(inbox);
        fingerprint = hex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        listener = (SSLServerSocket)context.getServerSocketFactory().createServerSocket();
        try {
            listener.setEnabledProtocols(new String[]{"TLSv1.2"});
            // Use TLS 1.2 with ephemeral ECDHE key exchange and authenticated encryption only.
            List<String> supported = Arrays.asList(listener.getSupportedCipherSuites());
            List<String> suites = new ArrayList<>();
            for (String name : new String[]{"TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256", "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384"})
                if (supported.contains(name)) suites.add(name);
            if (suites.isEmpty()) throw new SSLException("No supported TLS 1.2 signing cipher suite");
            listener.setEnabledCipherSuites(suites.toArray(new String[0]));
            listener.bind(new InetSocketAddress(ip, 0), 16);
        } catch (IOException | RuntimeException e) { listener.close(); throw e; }
        address = ip.getHostAddress() + ":" + listener.getLocalPort();
        discovery = ShortPairing.listen(listener.getLocalPort(), this::canUseShortCode);
        new Thread(this::accept, "wangdu-accept").start();
    }
    boolean discoveryAvailable() { return discovery != null; }
    String address() { return address; }
    synchronized String invitation() { return invitation == null ? null : "LT1:" + address + ":" + fingerprint + ":" + hex(invitation); }
    synchronized boolean paired() { return session != null; }
    private synchronized boolean canUseShortCode() { return !closed && invitation != null && shortAttempts < ShortPairing.MAX_ATTEMPTS; }
    synchronized String shortCode() { return canUseShortCode() ? shortCode : null; }
    private byte[] secret() { byte[] value = new byte[16]; random.nextBytes(value); return value; }
    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }
    synchronized List<Peer.Entry> files() {
        List<Peer.Entry> result = new ArrayList<>();
        for (Shared share : shares.values()) result.add(share.entry);
        return result;
    }
    synchronized void add(String name, File staged) throws IOException {
        if (closed) throw new IOException("Host closed");
        if (shares.size() >= MAX_SHARED) throw new Peer.RemoteException("共享列表最多添加 200 个文件。");
        InboxStorage.safeName(name);
        long size = staged.length(); if (size > Peer.MAX_FILE) throw new IOException("File too large");
        String id = UUID.randomUUID().toString().replace("-", "");
        shares.put(id, new Shared(new Peer.Entry(id, name, size), staged));
    }
    synchronized void remove(String id) { Shared item = shares.remove(id); if (item != null) item.file.delete(); }
    private void accept() {
        try {
            while (true) {
                SSLSocket socket = (SSLSocket)listener.accept();
                synchronized (this) {
                    if (closed || clients.size() >= 8) { quiet(socket); continue; }
                    clients.add(socket); workers.execute(() -> handle(socket));
                }
            }
        } catch (IOException e) { synchronized (this) { if (!closed) events.fault(); } }
    }
    private void handle(SSLSocket socket) {
        try {
            socket.setSoTimeout(30000); socket.setTcpNoDelay(true);
            try { socket.startHandshake(); }
            catch (SSLException e) { events.tlsFailed(tlsFailureReason(e)); return; }
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), Peer.BUFFER));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), Peer.BUFFER));
            request(socket, in, out);
        } catch (IOException ignored) {
        } finally { quiet(socket); synchronized (this) { clients.remove(socket); } }
    }
    private static String tlsFailureReason(SSLException error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof InvalidKeyException || cause instanceof SignatureException) return "本机证书签名失败";
            String detail = cause.getMessage();
            if (detail == null) continue;
            detail = detail.toLowerCase(Locale.ROOT);
            if (detail.contains("no shared cipher") || detail.contains("no cipher suites in common")) return "两端没有共同的加密套件";
            if (detail.contains("no suitable signature") || detail.contains("no common signature") || detail.contains("signing failed")) return "无法完成证书签名";
        }
        return "安全握手未完成";
    }
    private void request(SSLSocket socket, DataInputStream in, DataOutputStream out) throws IOException {
        if (!"LT1".equals(Peer.text(in, 8))) return;
        int op = in.readUnsignedByte(); if (op == 5) { pairShort(socket, in, out); return; }
        if (op < 1 || op > 4) return;
        byte[] credential = new byte[16]; in.readFully(credential);
        if (op == 1) {
            completePair(out, credential); return;
        }
        boolean authorized;
        synchronized (this) { authorized = !closed && session != null && MessageDigest.isEqual(session, credential); }
        if (!authorized) { error(out, "配对已失效，请重新配对。"); return; }
        if (op == 2) {
            List<Peer.Entry> files = files(); ok(out); out.writeInt(files.size());
            for (Peer.Entry e : files) { Peer.text(out, e.id); Peer.text(out, e.name); out.writeLong(e.size); }
            out.flush();
        } else if (op == 3) upload(in, out);
        else download(in, out);
    }
    private void pairShort(SSLSocket socket, DataInputStream in, DataOutputStream out) throws IOException {
        boolean allowed, last;
        synchronized (this) {
            allowed = canUseShortCode();
            last = allowed && ++shortAttempts == ShortPairing.MAX_ATTEMPTS;
        }
        if (!allowed) { error(out, ShortPairing.UNAVAILABLE); return; }
        if (last) events.shortCodeDisabled();
        socket.setSoTimeout(ShortPairing.TIME_LIMIT);
        ok(out); out.flush();
        // Bind proof of the short code to the certificate on this TLS connection.
        try { ShortPairing.confirm(in, out, shortCode, fingerprint, true); }
        catch (org.bouncycastle.crypto.CryptoException ignored) { return; }
        completePair(out, null);
    }
    private void completePair(DataOutputStream out, byte[] presented) throws IOException {
        byte[] issued = null;
        synchronized (this) {
            if (!closed && invitation != null && (presented == null || MessageDigest.isEqual(invitation, presented))) {
                Arrays.fill(invitation, (byte)0); invitation = null; issued = session = secret();
            }
        }
        if (issued == null) { error(out, ShortPairing.UNAVAILABLE); return; }
        events.paired(); ok(out); out.write(issued); out.flush();
    }
    private void upload(DataInputStream in, DataOutputStream out) throws IOException {
        File temporary = null; boolean started = false; String saved;
        try {
            String name = InboxStorage.safeName(Peer.text(in, 1024)); long size = in.readLong();
            if (size < 0 || size > Peer.MAX_FILE) throw new Peer.RemoteException("单个文件不能超过 20 GB。");
            temporary = InboxStorage.stage(inbox);
            try (OutputStream destination = new BufferedOutputStream(new FileOutputStream(temporary), Peer.BUFFER)) {
                ok(out); out.flush(); started = true; events.status("正在接收 · " + name, 0);
                Peer.copy(in, destination, size, (n,t) -> events.status("正在接收 · " + name, percent(n,t)), false);
            }
            saved = saveUnique(temporary, name); temporary = null;
        } catch (IOException e) {
            if (started) events.status("接收未完成。", 0);
            error(out, e instanceof Peer.RemoteException ? e.getMessage() : "接收未完成，请检查网络及本机剩余空间。" ); return;
        } finally { if (temporary != null) temporary.delete(); }
        events.received(); events.status("已接收 · " + saved, 100);
        ok(out); Peer.text(out, saved); out.flush();
    }
    private synchronized String saveUnique(File partial, String name) throws IOException {
        if (closed) throw new IOException("Host closed");
        return InboxStorage.commit(inbox, partial, name);
    }
    private void download(DataInputStream in, DataOutputStream out) throws IOException {
        String id = Peer.text(in, 32); Shared item; InputStream source = null;
        synchronized (this) {
            item = shares.get(id);
            if (item != null) try { source = new BufferedInputStream(new FileInputStream(item.file), Peer.BUFFER); } catch (IOException ignored) {}
        }
        if (source == null) { error(out, "共享文件不存在，请刷新列表。"); return; }
        String name = item.entry.name;
        try (InputStream owned = source) {
            events.status("正在发送 · " + name, 0);
            ok(out); out.writeLong(item.entry.size);
            Peer.copy(owned, out, item.entry.size, (n,t) -> events.status("正在发送 · " + name, percent(n,t)), false);
            out.flush(); if (in.read() != 0) throw new EOFException();
            events.status("对方已接收 · " + name, 100);
        } catch (IOException e) { events.status("发送未完成 · " + name, 0); }
    }
    private static int percent(long done, long total) { return (int)(done * 100 / Math.max(1, total)); }
    private static void ok(DataOutputStream out) throws IOException { out.writeByte(0); }
    private static void error(DataOutputStream out, String text) throws IOException { out.writeByte(1); Peer.text(out, text); out.flush(); }
    private static void quiet(Closeable stream) { try { stream.close(); } catch (IOException ignored) {} }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true; invitation = null; session = null;
        quiet(listener); if (discovery != null) discovery.close(); for (SSLSocket socket : clients) quiet(socket);
        workers.shutdown(); for (Shared shared : shares.values()) shared.file.delete(); shares.clear();
    }
}
