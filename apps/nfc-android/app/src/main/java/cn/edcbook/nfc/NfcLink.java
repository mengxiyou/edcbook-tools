package cn.edcbook.nfc;

import android.nfc.Tag;
import android.nfc.TagLostException;
import android.nfc.tech.NfcA;
import android.nfc.tech.NfcF;
import android.nfc.tech.TagTechnology;
import android.os.SystemClock;

import java.io.Closeable;
import java.io.IOException;

/** 一个系统标签只使用一种技术。门禁的 Classic 身份不参与推送。 */
final class NfcLink implements Closeable, NfcContentProtocol.Channel {
    private final NfcA a;
    private final NfcF f;
    private final TagTechnology radio;
    private final byte[] id;

    static NfcLink from(Tag tag) {
        if (tag == null) return null;
        byte[] id = tag.getId();
        NfcF f = NfcF.get(tag);
        if (f != null && NfcFFrame.isMono(id)) return new NfcLink(null, f, id);
        NfcA a = NfcA.get(tag);
        if (a != null && id != null && id.length == 4 && id[0] == 8 && a.getSak() == 0)
            return new NfcLink(a, null, id);
        return null;
    }

    private NfcLink(NfcA a, NfcF f, byte[] id) {
        this.a = a;
        this.f = f;
        this.radio = f != null ? f : a;
        this.id = id.clone();
    }

    boolean usesF() { return f != null; }
    boolean isConnected() { return radio.isConnected(); }

    void connect() throws IOException {
        radio.connect();
        // 给双协议接收端留出从自动选卡切换到数据接收的时间。
        if (usesF()) SystemClock.sleep(45);
    }

    @Override public void setTimeout(int timeoutMs) {
        if (usesF()) f.setTimeout(timeoutMs);
        else a.setTimeout(timeoutMs);
    }

    @Override public int getMaxTransceiveLength() {
        return usesF() ? Math.min(NfcFFrame.MAX_PAYLOAD, f.getMaxTransceiveLength() - NfcFFrame.HEADER)
                : a.getMaxTransceiveLength();
    }

    @Override public byte[] transceive(byte[] payload) throws IOException {
        if (payload.length > getMaxTransceiveLength())
            throw new NfcContentProtocol.ProtocolException("超过手机 NFC 单帧上限");
        try {
            if (!usesF()) return a.transceive(payload);
            return NfcFFrame.response(id, f.transceive(NfcFFrame.request(id, payload)));
        } catch (TagLostException | IllegalStateException error) {
            // onPause 会并发关闭连接。Android 在检查连接和实际收发之间也可能丢卡，
            // 旧 Tag 上不能继续重试，由上传页按原设备标识重新发现。
            throw new NfcContentProtocol.LinkLostException(error);
        }
    }

    @Override public void close() throws IOException { radio.close(); }
}
