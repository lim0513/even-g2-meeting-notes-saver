package tech.limeng.meetingnotes.saver;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 存到 Download/MeetingNotes。走 MediaStore：Android 10 起往 Download 里写自己建的文件不需要任何存储权限，
 * 用户在「我的文件」「下载」里都看得到。
 */
final class FileSaver {
    static final String FOLDER = Environment.DIRECTORY_DOWNLOADS + "/MeetingNotes";

    private final Context context;

    FileSaver(Context context) {
        this.context = context.getApplicationContext();
    }

    String save(String name, long length, InputStream body) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        Uri uri = insert(resolver, name);
        boolean done = false;
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("cannot open the new file");
                byte[] buf = new byte[64 * 1024];
                long left = length;
                while (left > 0) {
                    int n = body.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new EOFException("the file arrived incomplete");
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, ready, null, null);
            done = true;
            return displayName(resolver, uri, name);
        } finally {
            // 没写完的半个文件不留
            if (!done) {
                try {
                    resolver.delete(uri, null, null);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    /** 重名时系统自己改成「名字 (1).html」；它改不动（同名太多）时带上时分秒再来一次 */
    private Uri insert(ContentResolver resolver, String name) throws IOException {
        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        RuntimeException first = null;
        for (String candidate : new String[]{name, withStamp(name)}) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, candidate);
            v.put(MediaStore.MediaColumns.MIME_TYPE, HttpServer.mimeOf(candidate));
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            try {
                Uri uri = resolver.insert(collection, v);
                if (uri != null) return uri;
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        throw new IOException("cannot create the file in Download" + (first == null ? "" : ": " + first.getMessage()));
    }

    private static String withStamp(String name) {
        int dot = name.lastIndexOf('.');
        String stamp = new SimpleDateFormat("HHmmss", Locale.ROOT).format(new Date());
        return name.substring(0, dot) + "-" + stamp + name.substring(dot);
    }

    private static String displayName(ContentResolver resolver, Uri uri, String fallback) {
        try (Cursor c = resolver.query(uri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }
}
