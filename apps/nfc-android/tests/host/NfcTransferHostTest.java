package cn.edcbook.nfc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/** 独立解析手机发出的 v4 帧，模拟已收到首片、末片丢 ACK、保存忙和校验失败。 */
public final class NfcTransferHostTest {
    private static final long ID = 0x1020304050607080L;
    private static final String NAME = "回归样本.txt";
    private static final int CHUNK = 24;
    private static final byte[] DATA = "0123456789".repeat(10).getBytes(StandardCharsets.UTF_8);

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static ByteBuffer packet(int size, int type, int status) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).put((byte) type).put((byte) status);
    }

    private static final class Receiver implements NfcContentProtocol.Exchange {
        final byte[] received = Arrays.copyOf(DATA, DATA.length);
        int offset = CHUNK, next = 1, probes, commits;
        boolean corruptOffset, rejectCommit;

        Receiver() {
            Arrays.fill(received, CHUNK, DATA.length, (byte) 0);
        }

        @Override public byte[] transceive(byte[] frame, int timeout) throws IOException {
            ByteBuffer in = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
            switch (in.get() & 255) {
                case 0xb0:
                    check(timeout == 1000 && !in.hasRemaining());
                    return packet(4, 0xc0, 4).putShort((short) 96).array();
                case 0xb1:
                    CRC32 crc = new CRC32();
                    crc.update(DATA);
                    check(in.get() == 4 && in.get() == 3 && in.getInt() == DATA.length);
                    check(in.getInt() == (int) crc.getValue() && in.getInt() == 0 && in.getLong() == ID);
                    int nameSize = in.get() & 255;
                    check(in.get() == 0 && nameSize == in.remaining());
                    check(StandardCharsets.UTF_8.decode(in).toString().equals(NAME));
                    return packet(12, 0xc1, 0).putShort((short) CHUNK).putInt(offset).putInt(next).array();
                case 0xb2:
                    int seq = in.getInt();
                    check(timeout == 100 && seq == next && in.getInt() == offset);
                    int length = in.get() & 255;
                    check(length == Math.min(CHUNK, DATA.length - offset));
                    in.get(received, offset, length);
                    check(in.getLong() == ID && !in.hasRemaining());
                    offset += length;
                    ++next;
                    if (offset == DATA.length) throw new IOException("lost ACK");
                    return packet(14, 0xc2, 0).putInt(seq)
                            .putInt(corruptOffset ? offset + 1 : offset).putInt(next).array();
                case 0xb5:
                    check(in.getLong() == ID && ++probes == 1 && offset == DATA.length);
                    return packet(10, 0xc5, 0).putInt(offset).putInt(next).array();
                case 0xb3:
                    check(in.getLong() == ID && probes == 1 && Arrays.equals(received, DATA));
                    check(++commits <= 2);
                    return packet(2, 0xc3, rejectCommit ? 6 : commits == 1 ? 7 : 0).array();
                default:
                    throw new AssertionError("unexpected command");
            }
        }
    }

    private static void transfer(Receiver receiver, String name, List<Long> progress) throws IOException {
        NfcContentProtocol.Content book = new NfcContentProtocol.Content(3, 0, 0, DATA, name, 0, ID);
        NfcContentProtocol.sendFrames(receiver, book, null, null, (offset, total) -> {
            check(total == DATA.length);
            progress.add(offset);
        }, CHUNK + 20);
    }

    private static void lostConnection(boolean useF, boolean closed) throws IOException {
        byte[] id = useF ? new byte[]{2, -2, -19, -53, 0, 1, 2, 3} : new byte[]{8, 1, 2, 3};
        android.nfc.Tag tag = new android.nfc.Tag(id);
        NfcContentProtocol.Content book = new NfcContentProtocol.Content(3, 0, 0, DATA, NAME, 0, ID);
        try (NfcLink link = NfcLink.from(tag)) {
            check(link != null && link.usesF() == useF);
            link.connect();
            if (closed) link.close();  // 上传页退到后台，系统连接先于工作线程关闭。
            NfcContentProtocol.send(link, book, () -> false, null, null, null);
            throw new AssertionError("missing disconnect");
        } catch (NfcContentProtocol.LinkLostException lost) {
            check(tag.calls == 1);
            check(closed ? lost.getCause() instanceof IllegalStateException
                         : lost.getCause() instanceof android.nfc.TagLostException);
        }
    }

    public static void main(String[] args) throws IOException {
        for (boolean useF : new boolean[]{false, true}) {
            lostConnection(useF, false);
            lostConnection(useF, true);
        }
        Receiver receiver = new Receiver();
        List<Long> progress = new ArrayList<>();
        transfer(receiver, NAME, progress);
        check(progress.equals(List.of(24L, 48L, 72L, 96L, 100L, 100L)) && receiver.commits == 2);
        for (int scenario = 0; scenario < 4; ++scenario) {
            Receiver bad = new Receiver();
            bad.corruptOffset = scenario == 0;
            bad.rejectCommit = scenario == 1;
            String name = scenario == 2 ? "../test.txt" : scenario == 3 ? "书".repeat(31) + ".txt" : NAME;
            try {
                transfer(bad, name, new ArrayList<>());
                throw new AssertionError("invalid transfer passed");
            } catch (NfcContentProtocol.ProtocolException expected) {
                check(bad.commits == (scenario == 1 ? 1 : 0));
                check(bad.offset == (scenario == 0 ? 48 : scenario == 1 ? DATA.length : CHUNK));
            }
        }
        System.out.println("PASS Android NFC v4: resume, data, CRC, STATUS, COMMIT, invalid offsets and names");
    }
}
