package cn.wangdu.transfer;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;

/** Read-only system Files view of the existing inbox, not a second copy. */
public final class InboxDocuments extends DocumentsProvider {
    static final String AUTHORITY = "cn.wangdu.transfer.inbox";
    private static final String INBOX = "received";
    private static final Uri CHILDREN = DocumentsContract.buildChildDocumentsUri(AUTHORITY, INBOX);
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE,
            Root.COLUMN_ICON, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_MIME_TYPES};
    private static final String[] DOCUMENT_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_FLAGS, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};

    static File folder(Context context) { return new File(context.getFilesDir(), INBOX); }
    static Uri rootUri() { return DocumentsContract.buildRootUri(AUTHORITY, INBOX); }
    static void changed(Context context) { context.getContentResolver().notifyChange(CHILDREN, null, false); }
    static Uri fileUri(File file) throws FileNotFoundException {
        return DocumentsContract.buildDocumentUri(AUTHORITY, fileId(file, stat(file)));
    }
    static String mimeType(String name) {
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor result = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        result.newRow().add(Root.COLUMN_ROOT_ID, INBOX).add(Root.COLUMN_DOCUMENT_ID, INBOX)
                .add(Root.COLUMN_TITLE, "网渡接收箱").add(Root.COLUMN_FLAGS, 0)
                .add(Root.COLUMN_ICON, getContext().getApplicationInfo().icon).add(Root.COLUMN_MIME_TYPES, "*/*");
        return result;
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor result = documentCursor(projection);
        if (INBOX.equals(id)) {
            result.newRow().add(Document.COLUMN_DOCUMENT_ID, INBOX).add(Document.COLUMN_DISPLAY_NAME, "网渡接收箱")
                    .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR).add(Document.COLUMN_FLAGS, Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE);
        } else {
            File file = fileFor(id);
            StructStat info = stat(file);
            requireId(file, info, id);
            addFile(result, file, info);
        }
        return result;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sortOrder) throws FileNotFoundException {
        if (!INBOX.equals(parent)) throw missing(null);
        MatrixCursor result = documentCursor(projection);
        result.setNotificationUri(getContext().getContentResolver(), CHILDREN);
        File[] files = folder(getContext()).listFiles();
        if (files != null) for (File file : files) {
            if (!allowedName(file.getName())) continue;
            try { addFile(result, file, stat(file)); }
            catch (FileNotFoundException ignored) { /* Directory or removed while listing. */ }
        }
        return result;
    }

    @Override public DocumentsContract.Path findDocumentPath(String parent, String id) throws FileNotFoundException {
        if (parent != null && !INBOX.equals(parent)) throw missing(null);
        if (INBOX.equals(id)) return new DocumentsContract.Path(parent == null ? INBOX : null, Collections.singletonList(INBOX));
        File file = fileFor(id);
        requireId(file, stat(file), id);
        return new DocumentsContract.Path(parent == null ? INBOX : null, Arrays.asList(INBOX, id));
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        if (!"r".equals(mode)) throw missing(null);
        if (signal != null) signal.throwIfCanceled();
        File file = fileFor(id);
        try {
            FileDescriptor fd = Os.open(file.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
            try {
                requireId(file, Os.fstat(fd), id);
                return ParcelFileDescriptor.dup(fd);
            } finally { Os.close(fd); }
        } catch (ErrnoException | IOException e) { throw missing(e); }
    }

    private static MatrixCursor documentCursor(String[] projection) {
        return new MatrixCursor(projection == null ? DOCUMENT_COLUMNS : projection);
    }
    private static void addFile(MatrixCursor out, File file, StructStat info) {
        out.newRow().add(Document.COLUMN_DOCUMENT_ID, fileId(file, info)).add(Document.COLUMN_DISPLAY_NAME, file.getName())
                .add(Document.COLUMN_MIME_TYPE, mimeType(file.getName())).add(Document.COLUMN_FLAGS, 0)
                .add(Document.COLUMN_SIZE, info.st_size).add(Document.COLUMN_LAST_MODIFIED, info.st_mtime * 1000L);
    }
    private static boolean allowedName(String name) {
        return !name.isEmpty() && !".".equals(name) && !"..".equals(name) && !".partials".equals(name)
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0;
    }
    private File fileFor(String id) throws FileNotFoundException {
        int sep = id.indexOf(':');
        if (sep <= 0 || !allowedName(id.substring(sep + 1))) throw missing(null);
        return new File(folder(getContext()), id.substring(sep + 1));
    }
    private static StructStat stat(File file) throws FileNotFoundException {
        try {
            StructStat info = Os.lstat(file.getPath());
            if (OsConstants.S_ISREG(info.st_mode)) return info;
            throw missing(null);
        } catch (ErrnoException e) { throw missing(e); }
    }
    private static String fileId(File file, StructStat info) {
        // Do not let a grant for a deleted file follow a new file with the same name.
        long nanos = Build.VERSION.SDK_INT >= 27 ? info.st_ctim.tv_nsec : 0;
        return info.st_ino + "." + info.st_ctime + "." + nanos + "." + info.st_mtime + "." + info.st_size + ":" + file.getName();
    }
    private static void requireId(File file, StructStat info, String id) throws FileNotFoundException {
        if (!OsConstants.S_ISREG(info.st_mode) || !fileId(file, info).equals(id)) throw missing(null);
    }
    private static FileNotFoundException missing(Exception cause) {
        FileNotFoundException error = new FileNotFoundException("Inbox document unavailable");
        if (cause != null) error.initCause(cause);
        return error;
    }
}
