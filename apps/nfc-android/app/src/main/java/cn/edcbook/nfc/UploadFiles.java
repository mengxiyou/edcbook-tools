package cn.edcbook.nfc;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.IOException;
import java.io.InputStream;
import java.util.zip.CRC32;

final class UploadFiles {
    private UploadFiles() {}

    static String displayName(ContentResolver resolver, Uri uri) {
        String name = null;
        try (Cursor cursor = resolver.query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) {
        }
        if (name == null || name.isEmpty()) name = uri.getLastPathSegment();
        return name == null ? "file" : name;
    }

    static String imageName(String original) {
        String name = original == null ? "image.png" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        if (name.isEmpty()) name = "image";
        return name + ".png";
    }

    static String fileName(ContentResolver resolver, Uri uri, int kind)
            throws NfcContentProtocol.ProtocolException {
        String name = kind == NfcContentProtocol.KIND_IMAGE_FILE
                ? imageName(displayName(resolver, uri)) : displayName(resolver, uri);
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        if (!NfcContentProtocol.validName(kind, name)) {
            throw new NfcContentProtocol.ProtocolException("文件名或格式不支持");
        }
        return name;
    }

    static NfcContentProtocol.Content open(ContentResolver resolver, Uri uri, int kind)
            throws IOException {
        return open(resolver, uri, kind, NfcContentProtocol.newContentId());
    }

    static NfcContentProtocol.Content open(ContentResolver resolver, Uri uri, int kind, long id)
            throws IOException {
        String name = fileName(resolver, uri, kind);
        final long started = System.nanoTime();
        SessionLog.d("流式预扫开始 kind=" + kind + " name=" + name + " uri=" + uri);
        int limit = kind == NfcContentProtocol.KIND_BOOK
                ? NfcContentProtocol.MAX_BOOK_BYTES : NfcContentProtocol.MAX_FONT_BYTES;
        CRC32 crc = new CRC32();
        long size = 0;
        byte[] buffer = new byte[16384];
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("无法读取文件");
            while (true) {
                int count = input.read(buffer);
                if (count < 0) break;
                if (size + count > limit) throw new IOException("文件超过大小限制");
                crc.update(buffer, 0, count);
                size += count;
            }
        }
        if (size == 0) throw new IOException("不能上传空文件");
        SessionLog.d("流式预扫完成 bytes=" + size
                + " elapsedMs=" + (System.nanoTime() - started) / 1000000);
        return new NfcContentProtocol.Content(kind, 0, 0, new UploadSource(resolver, uri),
                (int) size, crc.getValue(), name, 0, id);
    }
}
