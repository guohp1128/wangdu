package cn.wangdu.transfer;

import java.io.*;
import java.math.BigInteger;
import java.security.SecureRandom;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bouncycastle.crypto.CryptoException;
import org.bouncycastle.crypto.agreement.jpake.*;

final class ShortPairing {
    private static final int DISCOVERY_PORT = 47742, DISCOVERY_MILLIS = 1500, MAX_DEVICES = 8;
    static final int TIME_LIMIT = 12000, MAX_ATTEMPTS = 8;
    private static final byte[] PROBE = "WANGDU-PIN1?".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] REPLY = "WANGDU-PIN1!".getBytes(StandardCharsets.US_ASCII);
    static final String UNAVAILABLE = "配对码不可用，请关闭并重新开启连接，或使用二维码。";

    private ShortPairing() {}
    static String newCode(SecureRandom random) { return String.format(Locale.ROOT, "%06d", random.nextInt(1000000)); }
    interface Available { boolean get(); }
    static DatagramSocket listen(int port, Available available) {
        DatagramSocket socket;
        try { socket = new DatagramSocket(DISCOVERY_PORT, InetAddress.getByName("0.0.0.0")); }
        catch (IOException e) { return null; }
        byte[] response = Arrays.copyOf(REPLY, REPLY.length + 2);
        response[REPLY.length] = (byte)(port >>> 8); response[REPLY.length + 1] = (byte)port;
        new Thread(() -> {
            try {
                byte[] buffer = new byte[PROBE.length + 1];
                DatagramPacket message = new DatagramPacket(buffer, buffer.length);
                while (!socket.isClosed()) {
                    message.setLength(buffer.length); socket.receive(message);
                    if (message.getLength() == PROBE.length && Arrays.equals(PROBE, Arrays.copyOf(buffer, PROBE.length)) && available.get()) {
                        try { socket.send(new DatagramPacket(response, response.length, message.getSocketAddress())); }
                        catch (IOException ignored) { /* A reply route can disappear when Wi-Fi changes. */ }
                    }
                }
            } catch (IOException ignored) {} finally { socket.close(); }
        }, "wangdu-discovery").start();
        return socket;
    }
    static List<InetSocketAddress> discover() throws IOException {
        Set<InetAddress> broadcasts = new LinkedHashSet<>(); broadcasts.add(InetAddress.getByName("255.255.255.255"));
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface nic = interfaces.nextElement(); if (!nic.isUp() || nic.isLoopback()) continue;
            for (InterfaceAddress binding : nic.getInterfaceAddresses())
                if (binding.getBroadcast() != null) broadcasts.add(binding.getBroadcast());
        }
        List<InetSocketAddress> devices = new ArrayList<>();
        try (DatagramSocket udp = new DatagramSocket()) {
            udp.setBroadcast(true);
            long start = System.nanoTime(); sendProbes(udp, broadcasts);
            boolean retried = false;
            byte[] buffer = new byte[REPLY.length + 3]; DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            for (;;) {
                long elapsed = (System.nanoTime() - start) / 1000000L;
                if (elapsed >= DISCOVERY_MILLIS || devices.size() >= MAX_DEVICES) break;
                if (!retried && elapsed >= 400) { sendProbes(udp, broadcasts); retried = true; }
                udp.setSoTimeout((int)Math.max(1, (retried ? DISCOVERY_MILLIS : 400) - elapsed));
                packet.setLength(buffer.length);
                try { udp.receive(packet); } catch (SocketTimeoutException e) { continue; }
                InetAddress ip = packet.getAddress();
                if (packet.getPort() != DISCOVERY_PORT || !(ip instanceof Inet4Address) || ip.isLoopbackAddress() || ip.isAnyLocalAddress() ||
                        ip.isMulticastAddress() || packet.getLength() != REPLY.length + 2 ||
                        !Arrays.equals(REPLY, Arrays.copyOf(buffer, REPLY.length))) continue;
                int port = ((buffer[REPLY.length] & 255) << 8) | (buffer[REPLY.length + 1] & 255);
                InetSocketAddress target = new InetSocketAddress(ip, port);
                if (port > 0 && !devices.contains(target)) devices.add(target);
            }
        }
        return devices;
    }
    private static void sendProbes(DatagramSocket udp, Set<InetAddress> broadcasts) {
        for (InetAddress ip : broadcasts) {
            try { udp.send(new DatagramPacket(PROBE, PROBE.length, ip, DISCOVERY_PORT)); }
            catch (IOException ignored) { /* Other interfaces may still be reachable. */ }
        }
    }
    static void confirm(DataInputStream in, DataOutputStream out, String code, String fingerprint, boolean host)
            throws IOException, CryptoException {
        String clientId = "wangdu-pin1-client", hostId = "wangdu-pin1-host:" + fingerprint;
        String remoteId = host ? clientId : hostId;
        JPAKEParticipant participant = new JPAKEParticipant(host ? hostId : clientId, code.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072);
        JPAKERound1Payload first = participant.createRound1PayloadToSend();
        BigInteger[] a = first.getKnowledgeProofForX1(), b = first.getKnowledgeProofForX2();
        write(out, first.getGx1(), first.getGx2(), a[0], a[1], b[0], b[1]);
        participant.validateRound1PayloadReceived(new JPAKERound1Payload(remoteId, read(in, false), read(in, false), proof(in), proof(in)));
        JPAKERound2Payload second = participant.createRound2PayloadToSend(); a = second.getKnowledgeProofForX2s();
        write(out, second.getA(), a[0], a[1]);
        participant.validateRound2PayloadReceived(new JPAKERound2Payload(remoteId, read(in, false), proof(in)));
        BigInteger key = participant.calculateKeyingMaterial();
        write(out, participant.createRound3PayloadToSend(key).getMacTag());
        participant.validateRound3PayloadReceived(new JPAKERound3Payload(remoteId, read(in, true)), key);
    }
    private static BigInteger[] proof(DataInputStream in) throws IOException { return new BigInteger[]{read(in, false), read(in, false)}; }
    private static BigInteger read(DataInputStream in, boolean tag) throws IOException {
        int n = in.readInt(); if (n < 1 || n > (tag ? 32 : 385)) throw new IOException("Invalid pairing payload");
        byte[] b = new byte[n]; in.readFully(b); BigInteger value = new BigInteger(b);
        if (!tag && value.signum() < 0) throw new IOException("Invalid pairing payload");
        return value;
    }
    private static void write(DataOutputStream out, BigInteger... values) throws IOException {
        for (BigInteger value : values) { byte[] b = value.toByteArray(); out.writeInt(b.length); out.write(b); }
        out.flush();
    }
}
