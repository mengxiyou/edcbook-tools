package cn.edcbook.nfc;

import java.io.IOException;
import java.util.Arrays;

/** 在 NFC-F 的 LEN、命令和 IDm 之后，原样传输 NFC-A 使用的 v4 应用帧。 */
final class NfcFFrame {
    static final int HEADER = 10;
    static final int MAX_PAYLOAD = 255 - HEADER;

    static boolean isMono(byte[] idm) {
        return idm != null && idm.length == 8 && idm[0] == 2 && idm[1] == (byte) 0xfe
                && idm[2] == (byte) 0xed && idm[3] == (byte) 0xcb && idm[4] == 0;
    }

    static byte[] request(byte[] idm, byte[] payload) throws IOException {
        if (!isMono(idm) || payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD)
            throw new IOException("NFC-F 请求无效");
        byte[] frame = new byte[HEADER + payload.length];
        frame[0] = (byte) frame.length;
        frame[1] = (byte) 0xca;
        System.arraycopy(idm, 0, frame, 2, 8);
        System.arraycopy(payload, 0, frame, HEADER, payload.length);
        return frame;
    }

    static byte[] response(byte[] idm, byte[] frame) throws IOException {
        if (!isMono(idm) || frame == null || frame.length <= HEADER
                || (frame[0] & 255) != frame.length || frame[1] != (byte) 0xcb)
            throw new IOException("NFC-F 应答格式错误");
        for (int i = 0; i < idm.length; ++i) {
            if (frame[2 + i] != idm[i]) throw new IOException("NFC-F 设备不匹配");
        }
        return Arrays.copyOfRange(frame, HEADER, frame.length);
    }

    private NfcFFrame() {}
}
