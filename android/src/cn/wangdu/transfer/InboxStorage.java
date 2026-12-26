package cn.wangdu.transfer;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Stages and publishes complete Android inbox files for both transfer roles. */
final class InboxStorage {
    private static final String PARTIALS = ".partials";

    private InboxStorage() { }

    static void ensureFolder(File inbox) throws IOException { partials(inbox); }

    private static File partials(File inbox) throws IOException {
        File directory = new File(inbox, PARTIALS);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("Cannot create inbox");
        return directory;
    }

    static File stage(File inbox) throws IOException {
        return File.createTempFile("incoming-", ".part", partials(inbox));
    }

    static String download(Peer peer, Peer.Entry entry, File inbox, Peer.Progress progress) throws IOException {
        String name = safeName(entry.name);
        File partial = stage(inbox);
        try {
            peer.download(entry, new BufferedOutputStream(new FileOutputStream(partial), Peer.BUFFER), progress);
            String saved = commit(inbox, partial, name);
            partial = null;
            return saved;
        } finally { if (partial != null) partial.delete(); }
    }

    static String safeName(String name) throws IOException {
        int dot = name.indexOf('.');
        String stem = dot < 0 ? name : name.substring(0, dot);
        if (name.trim().isEmpty() || name.length() > 200 || !name.trim().equals(name) || name.endsWith(".") ||
                stem.trim().matches("(?i:CON|PRN|AUX|NUL|COM[0-9¹²³]|LPT[0-9¹²³]|CONIN\\$|CONOUT\\$)"))
            throw new Peer.RemoteException("文件名不适合传输，请先重命名。");
        for (int i = 0; i < name.length();) {
            int c = name.codePointAt(i); i += Character.charCount(c);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || "\\/:*?\"<>|".indexOf(c) >= 0)
                throw new Peer.RemoteException("文件名不适合传输，请先重命名。");
        }
        // Android storage also limits the encoded basename; allow space for a duplicate suffix.
        if (name.getBytes(StandardCharsets.UTF_8).length > 240 || name.equals(PARTIALS))
            throw new Peer.RemoteException("文件名过长或不可用，请先重命名。");
        return name;
    }

    static synchronized String commit(File inbox, File partial, String name) throws IOException {
        safeName(name);
        int dot = name.lastIndexOf('.');
        String stem = dot <= 0 ? name : name.substring(0, dot), ext = dot <= 0 ? "" : name.substring(dot);
        for (int i = 0; i < 10000; i++) {
            String candidate = i == 0 ? name : stem + " (" + i + ")" + ext;
            File target = new File(inbox, candidate); if (target.exists()) continue;
            if (partial.renameTo(target)) return candidate;
            throw new IOException("Cannot save file");
        }
        throw new IOException("Too many copies");
    }
}
