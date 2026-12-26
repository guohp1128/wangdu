package cn.wangdu.transfer;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import javax.net.ssl.*;

final class Peer implements Closeable {
    static final int BUFFER = 128 * 1024;
    static final long MAX_FILE = 20L * 1024 * 1024 * 1024;
    private final String host;
    private final int port;
    private final SSLContext context;
    private final byte[] credential;
    private Socket active;
    private boolean closed;

    interface Progress { void update(long done, long total); }
    static final class RemoteException extends IOException { RemoteException(String message) { super(message); } }
    static final class Entry {
        final String id, name;
        final long size;
        Entry(String id, String name, long size) { this.id = id; this.name = name; this.size = size; }
    }
    private Peer(String host, int port, SSLContext context, byte[] credential) {
        this.host = host; this.port = port; this.context = context; this.credential = credential;
    }
    static Peer pair(String code) throws IOException, GeneralSecurityException {
        code = code.trim();
        if (code.matches("[0-9]{6}")) return discoverAndPair(code);
        String[] parts = code.split(":", -1);
        if (parts.length != 5 || !"LT1".equals(parts[0]) || !ipv4(parts[1]) || !parts[2].matches("[0-9]{1,5}") ||
                !parts[3].matches("[0-9a-fA-F]{64}") || !parts[4].matches("[0-9a-fA-F]{32}")) {
            throw new RemoteException("二维码格式不正确，请扫描对方网渡显示的二维码。");
        }
        int port = Integer.parseInt(parts[2]);
        if (port < 1 || port > 65535) throw new RemoteException("二维码中的端口无效。");
        final byte[] fingerprint = unhex(parts[3]);
        SSLContext context = pinnedContext(fingerprint);
        try (Peer pairing = new Peer(parts[1], port, context, unhex(parts[4])); Connection conn = pairing.connect(1)) {
            conn.out.flush(); check(conn.in);
            byte[] session = new byte[16]; conn.in.readFully(session);
            return new Peer(parts[1], port, context, session);
        }
    }
    private enum PairStage { TCP, TLS, REQUEST, VERIFY, FINISH }
    private static final class PairFailure extends IOException {
        final PairStage stage;
        PairFailure(PairStage stage, Exception cause) { super(cause); this.stage = stage; }
    }
    private static Peer discoverAndPair(String code) throws IOException, GeneralSecurityException {
        List<InetSocketAddress> targets;
        try { targets = ShortPairing.discover(); }
        catch (IOException e) { throw new RemoteException("［发现］无法搜索同网设备，请检查本机网络。"); }
        if (targets.isEmpty()) throw new RemoteException("［发现］没有找到等待配对的设备。请确认两端都已更新、在同一网络，并且对方仍显示配对码。");
        PairFailure furthest = null;
        for (InetSocketAddress target : targets) {
            try { return pairShort(code, target); }
            catch (PairFailure e) { if (furthest == null || e.stage.compareTo(furthest.stage) > 0) furthest = e; }
        }
        throw describePairFailure(furthest);
    }
    private static RemoteException describePairFailure(PairFailure failure) {
        switch (failure.stage) {
            case TCP: return new RemoteException("［TCP］找到了设备，但连不上文件服务。请确认网卡选对，并检查防火墙或访客网络隔离。");
            case TLS: return new RemoteException("［TLS］找到了设备，但安全握手失败。请检查两端系统时间，并确认两端都已更新。");
            case REQUEST: return new RemoteException("［配对请求］安全连接已建立，但对方未接受配对。请重新开启连接，并确认两端都已更新。");
            case VERIFY: return new RemoteException(failure.getCause() instanceof IOException ?
                    "［验码］校验过程中连接中断或超时。请保持对方开启，并使用当前的 6 位码重试。" :
                    "［验码］6 位配对码未通过验证。请核对开启方当前显示的数字。");
            default: return new RemoteException("［确认］验码已通过，但未收到配对确认。请在开启方关闭后重新开启连接。");
        }
    }
    private static Peer pairShort(String code, InetSocketAddress target) throws PairFailure, GeneralSecurityException {
        byte[][] pin = new byte[1][];
        SSLContext tentative = pairingContext(null, pin);
        String ip = target.getAddress().getHostAddress();
        PairStage stage = PairStage.TCP;
        try (Socket tcp = new Socket()) {
            tcp.connect(target, 3500); tcp.setSoTimeout(ShortPairing.TIME_LIMIT); tcp.setTcpNoDelay(true);
            stage = PairStage.TLS;
            try (SSLSocket tls = (SSLSocket)tentative.getSocketFactory().createSocket(tcp, ip, target.getPort(), true)) {
                tls.setEnabledProtocols(new String[]{"TLSv1.2"}); tls.startHandshake();
                stage = PairStage.REQUEST;
                DataInputStream in = new DataInputStream(new BufferedInputStream(tls.getInputStream()));
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(tls.getOutputStream()));
                text(out, "LT1"); out.writeByte(5); out.flush(); check(in);
                stage = PairStage.VERIFY;
                StringBuilder fingerprint = new StringBuilder(64);
                for (byte b : pin[0]) fingerprint.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
                ShortPairing.confirm(in, out, code, fingerprint.toString(), false);
                stage = PairStage.FINISH;
                check(in); byte[] session = new byte[16]; in.readFully(session);
                return new Peer(ip, target.getPort(), pinnedContext(pin[0]), session);
            }
        } catch (IOException | org.bouncycastle.crypto.CryptoException e) { throw new PairFailure(stage, e); }
    }
    private static SSLContext pinnedContext(byte[] fingerprint) throws GeneralSecurityException {
        return pairingContext(fingerprint, null);
    }
    private static SSLContext pairingContext(byte[] fingerprint, byte[][] observed) throws GeneralSecurityException {

        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException { throw new CertificateException("Client certificate not expected"); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Missing server certificate");
                try {
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (fingerprint != null && !MessageDigest.isEqual(actual, fingerprint)) throw new CertificateException("Pairing certificate does not match");
                    if (observed != null) observed[0] = actual;
                } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
                chain[0].checkValidity();
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, null);
        return context;
    }
    String address() { return host + ":" + port; }
    private static boolean ipv4(String s) {
        String[] bytes = s.split("\\.", -1);
        if (bytes.length != 4) return false;
        for (String b : bytes) if (!b.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(b) > 255) return false;
        int first = Integer.parseInt(bytes[0]); return first > 0 && first < 224 && first != 127;
    }
    private static byte[] unhex(String s) {
        byte[] bytes = new byte[s.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
    private final class Connection implements Closeable {
        final Socket tcp;
        final SSLSocket tls;
        final DataInputStream in;
        final DataOutputStream out;
        Connection(Socket tcp, SSLSocket tls) throws IOException {
            this.tcp = tcp; this.tls = tls;
            in = new DataInputStream(new BufferedInputStream(tls.getInputStream(), BUFFER));
            out = new DataOutputStream(new BufferedOutputStream(tls.getOutputStream(), BUFFER));
        }
        @Override public void close() { clear(tcp); try { tls.close(); } catch (IOException ignored) {} }
    }
    private Connection connect(int operation) throws IOException {
        Socket tcp = new Socket();
        try {
            synchronized (this) {
                if (closed || active != null) throw new IOException("Connection closed or busy");
                active = tcp;
            }
            tcp.connect(new InetSocketAddress(host, port), 6500);
            tcp.setSoTimeout(30000); tcp.setTcpNoDelay(true);
            SSLSocket tls = (SSLSocket)context.getSocketFactory().createSocket(tcp, host, port, true);
            tls.setEnabledProtocols(new String[]{"TLSv1.2"}); tls.startHandshake();
            Connection connection = new Connection(tcp, tls);
            text(connection.out, "LT1"); connection.out.writeByte(operation);
            synchronized (this) { connection.out.write(credential); }
            return connection;
        } catch (IOException | RuntimeException e) { clear(tcp); throw e; }
    }
    private void clear(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
        synchronized (this) { if (active == socket) active = null; }
    }
    @Override public void close() {
        Socket socket;
        synchronized (this) { closed = true; socket = active; Arrays.fill(credential, (byte)0); }
        if (socket != null) clear(socket);
    }
    List<Entry> list() throws IOException {
        try (Connection c = connect(2)) {
            c.out.flush(); check(c.in);
            int count = c.in.readInt(); if (count < 0 || count > 200) throw new IOException("Invalid file count");
            List<Entry> items = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String id = text(c.in, 32), name = text(c.in, 1024); long size = c.in.readLong();
                if (!id.matches("[0-9a-f]{32}") || name.isEmpty() || size < 0 || size > MAX_FILE) throw new IOException("Invalid file metadata");
                items.add(new Entry(id, name, size));
            }
            return items;
        }
    }
    String upload(String name, long size, InputStream source, Progress progress) throws IOException {
        if (size < 0 || size > MAX_FILE) throw new RemoteException("单个文件不能超过 20 GB。");
        if (name.getBytes(StandardCharsets.UTF_8).length > 1024) throw new RemoteException("文件名过长，请先重命名。");
        try (Connection c = connect(3)) {
            text(c.out, name); c.out.writeLong(size); c.out.flush(); check(c.in);
            copy(source, c.out, size, progress, true); c.out.flush();
            check(c.in); return text(c.in, 1024);
        }
    }
    void download(Entry entry, OutputStream destination, Progress progress) throws IOException {
        Connection c = null;
        try {
            try (OutputStream owned = destination) {
                c = connect(4);
                text(c.out, entry.id); c.out.flush(); check(c.in);
                long size = c.in.readLong(); if (size != entry.size) throw new IOException("Unexpected file size");
                copy(c.in, owned, size, progress, false); owned.flush();
            }
            try { c.out.writeByte(0); c.out.flush(); } catch (IOException ignored) { /* File is already saved. */ }
        } finally { if (c != null) c.close(); }
    }
    private static void check(DataInputStream stream) throws IOException {
        int status = stream.readUnsignedByte();
        if (status == 1) throw new RemoteException(text(stream, 1024));
        if (status != 0) throw new IOException("Invalid response");
    }
    static void text(DataOutputStream stream, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8); stream.writeInt(bytes.length); stream.write(bytes);
    }
    static String text(DataInputStream stream, int max) throws IOException {
        int n = stream.readInt(); if (n < 0 || n > max) throw new IOException("Invalid message length");
        byte[] data = new byte[n]; stream.readFully(data);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
    }
    static void copy(InputStream source, OutputStream destination, long size, Progress progress, boolean checkEnd) throws IOException {
        byte[] buffer = new byte[BUFFER]; long done = 0, last = System.nanoTime();
        if (size == 0 && checkEnd && source.read() != -1) throw new RemoteException("文件大小已变化，请重新选择文件。");
        while (done < size) {
            int count = source.read(buffer, 0, (int)Math.min(buffer.length, size - done));
            if (count < 0) throw new EOFException();
            if (count == 0) throw new IOException("File read made no progress");
            if (checkEnd && done + count == size && source.read() != -1) throw new RemoteException("文件大小已变化，请重新选择文件。");
            destination.write(buffer, 0, count); done += count;
            long now = System.nanoTime();
            if (progress != null && now - last > 220_000_000 && done < size) { progress.update(done, size); last = now; }
        }
    }
}
