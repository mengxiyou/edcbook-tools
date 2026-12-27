package cn.edcbook.nfc;

import android.content.ContentResolver;
import android.net.Uri;

import java.io.IOException;
import java.io.InputStream;

final class UploadSource implements NfcContentProtocol.DataSource {
    private final ContentResolver resolver;
    private final Uri uri;
    private InputStream input;
    private int position;

    UploadSource(ContentResolver resolver, Uri uri) {
        this.resolver = resolver;
        this.uri = uri;
    }

    @Override
    public void read(int offset, byte[] output, int outputOffset, int length) throws IOException {
        try {
            if (input == null || position != offset) openAt(offset);
            int completed = 0;
            while (completed < length) {
                int count = input.read(output, outputOffset + completed, length - completed);
                if (count < 0) throw new IOException("文件在分片读取时提前结束");
                if (count == 0) {
                    int value = input.read();
                    if (value < 0) throw new IOException("文件在分片读取时提前结束");
                    output[outputOffset + completed] = (byte) value;
                    count = 1;
                }
                completed += count;
            }
            position = offset + completed;
        } catch (IOException error) {
            close();
            throw error;
        }
    }

    @Override
    public void close() {
        if (input == null) return;
        try { input.close(); }
        catch (IOException error) { SessionLog.e("关闭文件流失败", error); }
        input = null;
    }

    private void openAt(int offset) throws IOException {
        close();
        input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("无法重新打开上传文件");
        SessionLog.d("文件流定位 uri=" + uri + " offset=" + offset);
        position = 0;
        while (position < offset) {
            long skipped = input.skip(offset - position);
            if (skipped > 0) {
                position += (int) skipped;
            } else {
                if (input.read() < 0) throw new IOException("无法在文件中定位续传位置");
                ++position;
            }
        }
    }
}
