package cn.edcbook.nfc;

import java.io.IOException;

final class BleTransferSession {
    static final int CHUNK_BYTES = 8192;
    private static final int MAX_STALLED_CHUNKS = 4;

    interface Exchange {
        int begin(NfcContentProtocol.Content content) throws IOException;
        int write(NfcContentProtocol.Content content, int offset, byte[] data, int length) throws IOException;
        void commit(NfcContentProtocol.Content content) throws IOException;
    }

    private BleTransferSession() {}

    static void send(NfcContentProtocol.Content content, Exchange exchange,
                     NfcContentProtocol.Progress progress, NfcContentProtocol.Trace trace) throws IOException {
        int offset = exchange.begin(content);
        if (offset < 0 || offset > content.length) throw new IOException("BLE 续传位置无效");
        if (progress != null) progress.update(offset, content.length);
        int stalled = 0;
        int chunks = 0;
        while (offset < content.length) {
            final int previous = offset;
            final int length = Math.min(CHUNK_BYTES, content.length - offset);
            byte[] data = new byte[length];
            content.read(offset, data, 0, length);
            final int next = exchange.write(content, offset, data, length);
            if (next < 0 || next > content.length) throw new IOException("BLE 返回的写入位置无效");
            if (next <= previous) {
                if (++stalled >= MAX_STALLED_CHUNKS) throw new IOException("BLE 写入连续无进展");
            } else {
                stalled = 0;
            }
            offset = next;
            ++chunks;
            if (progress != null) progress.update(offset, content.length);
            if ((chunks & 15) == 0 || offset == content.length) {
                if (trace != null) trace.log("BLE 写入进度 offset=" + offset + "/" + content.length);
            }
        }
        exchange.commit(content);
        if (progress != null) progress.update(content.length, content.length);
    }
}
