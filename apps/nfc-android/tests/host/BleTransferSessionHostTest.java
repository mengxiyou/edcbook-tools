package cn.edcbook.nfc;

import android.nfc.Tag;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class BleTransferSessionHostTest {
    private static final class Exchange implements BleTransferSession.Exchange {
        final byte[] expected;
        final ByteArrayOutputStream stored = new ByteArrayOutputStream();
        final List<Integer> offsets = new ArrayList<>();
        int received;
        int commits;
        boolean hold;

        Exchange(byte[] expected, int resume) {
            this.expected = expected;
            received = resume;
        }

        @Override public int begin(NfcContentProtocol.Content content) {
            stored.write(expected, 0, received);
            return received;
        }

        @Override public int write(NfcContentProtocol.Content content, int offset, byte[] data, int length) {
            offsets.add(offset);
            if (offset != received) return received;
            if (hold) return offset;
            stored.write(data, 0, length);
            received += length;
            return received;
        }

        @Override public void commit(NfcContentProtocol.Content content) { ++commits; }
    }

    private static NfcContentProtocol.Content content(byte[] data) {
        return new NfcContentProtocol.Content(NfcContentProtocol.KIND_BOOK, 0, 0,
                data, "book.txt", 0, 99);
    }

    private static void chunksAndResume() throws Exception {
        byte[] data = new byte[200000];
        for (int index = 0; index < data.length; ++index) data[index] = (byte) (index * 31 + 7);
        Exchange exchange = new Exchange(data, 50000);
        BleTransferSession.send(content(data), exchange, null, null);
        check(exchange.offsets.size() == 19 && exchange.offsets.get(0) == 50000
                && exchange.offsets.get(18) == 197456, "8KiB chunk offsets");
        check(exchange.received == data.length && exchange.commits == 1, "commit after final chunk");
        check(Arrays.equals(data, exchange.stored.toByteArray()), "content preserved");
    }

    private static void completedResume() throws Exception {
        Exchange exchange = new Exchange(new byte[70000], 70000);
        BleTransferSession.send(content(new byte[70000]), exchange, null, null);
        check(exchange.offsets.isEmpty() && exchange.commits == 1, "completed resume rewrites data");
    }

    private static void stalledWritesStop() throws Exception {
        Exchange exchange = new Exchange(new byte[200000], 0);
        exchange.hold = true;
        boolean failed = false;
        try {
            BleTransferSession.send(content(new byte[200000]), exchange, null, null);
        } catch (IOException expected) {
            failed = true;
        }
        check(failed && exchange.offsets.size() == 4, "stalled writes are not bounded");
    }

    private static void bootstrap() throws Exception {
        final int[] calls = {0};
        final boolean[] busy = {false};
        NfcContentProtocol.Channel nfc = new NfcContentProtocol.Channel() {
            @Override public void setTimeout(int timeoutMs) {}
            @Override public int getMaxTransceiveLength() { return 253; }
            @Override public byte[] transceive(byte[] frame) {
                if ((frame[0] & 0xff) == NfcContentProtocol.CMD_HELLO) {
                    return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                            NfcContentProtocol.VERSION, 96, 0, NfcContentProtocol.FEATURE_BLE};
                }
                if (++calls[0] == 1 || busy[0]) return new byte[] {(byte) NfcContentProtocol.RSP_BLE_BEGIN, 7};
                byte[] response = new byte[33];
                response[0] = (byte) NfcContentProtocol.RSP_BLE_BEGIN;
                byte[] address = {0x02, (byte) 0xa1, (byte) 0xb2, 0x43, 0x5e, (byte) 0xc6};
                System.arraycopy(address, 0, response, 2, address.length);
                response[8] = 1;
                for (int index = 0; index < 16; ++index) response[9 + index] = (byte) (index + 1);
                NfcContentProtocol.put64(response, 25, 99);
                return response;
            }
        };
        NfcContentProtocol.BleInfo info = NfcContentProtocol.bleBootstrap(nfc, content(new byte[40000]), null);
        check(info.address.equals("02:A1:B2:43:5E:C6") && info.addressType == 1, "address order");
        check(info.token.length == 16 && info.token[0] == 1 && info.token[15] == 16, "token");
        check(info.id == 99 && calls[0] == 2, "BUSY retry and upload ID");
        byte[] begin = NfcContentProtocol.buildBleBegin(content(new byte[40000]), info.token);
        check(begin.length == 49 && begin[0] == 1 && begin[23] == 8, "GATT BEGIN shape");
        check(Arrays.equals(Arrays.copyOfRange(begin, 25, 41), info.token), "BEGIN token placement");
        check(new String(begin, 41, 8).equals("book.txt"), "BEGIN filename placement");
        busy[0] = true;
        try {
            NfcContentProtocol.bleBootstrap(nfc, content(new byte[40000]), null, 60);
            throw new AssertionError("持续 BUSY 应触发引导超时");
        } catch (NfcContentProtocol.BleUnavailableException expected) {
            check(calls[0] == 3, "超过期限不得继续发送 BLE_BEGIN");
        }
    }

    private static void oldDeviceFallsBack() throws Exception {
        NfcContentProtocol.Channel nfc = new NfcContentProtocol.Channel() {
            @Override public void setTimeout(int timeoutMs) {}
            @Override public int getMaxTransceiveLength() { return 253; }
            @Override public byte[] transceive(byte[] frame) {
                return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                        NfcContentProtocol.VERSION, 96, 0};
            }
        };
        boolean rejected = false;
        try {
            NfcContentProtocol.bleBootstrap(nfc, content(new byte[40000]), null);
        } catch (NfcContentProtocol.BleUnavailableException expected) {
            rejected = true;
        }
        check(rejected, "old devices must fall back to NFC");
    }

    private static void lostTargetRequiresDiscovery() throws Exception {
        for (int lostAt : new int[]{0xb0, 0xb1, 0xb2, 0xb3}) {
            int[] lost = {0};
            try {
                NfcContentProtocol.sendFrames((frame, timeout) -> {
                    int command = frame[0] & 0xff;
                    check(lost[0] == 0, "选卡失效后仍在使用旧标签");
                    if (command == lostAt) {
                        ++lost[0];
                        throw new NfcContentProtocol.LinkLostException(new IOException("失场"));
                    }
                    if (command == 0xb0) return new byte[]{(byte) 0xc0, 4, 96, 0, 2};
                    if (command == 0xb1) return new byte[]{(byte) 0xc1, 0, 96, 0, 0, 0, 0, 0, 0, 0, 0, 0};
                    if (command == 0xb2) return new byte[]{(byte) 0xc2, 0, 0, 0, 0, 0, 5, 0, 0, 0, 1, 0, 0, 0};
                    throw new AssertionError("额外的收发命令");
                }, content(new byte[5]), null, null, null);
                throw new AssertionError("失场误报成功");
            } catch (NfcContentProtocol.LinkLostException expected) {
                check(lost[0] == 1, "没有向上传页报告失场");
            }
        }
    }

    private static void deviceCancelled() throws Exception {
        for (final int cancelAt : new int[]{0xb1, 0xb2, 0xb3}) {
            try {
                NfcContentProtocol.sendFrames((request, timeout) -> {
                    final int command = request[0] & 0xff;
                    if (command == 0xb0) return new byte[]{(byte) 0xc0, 4, 96, 0, 2};
                    if (command == cancelAt) {
                        byte[] result = new byte[command == 0xb2 ? 14 : 2];
                        result[0] = (byte) (command + 0x10);
                        result[1] = 9;
                        return result;
                    }
                    if (command == 0xb1) return new byte[]{(byte) 0xc1, 0, 96, 0, 0, 0, 0, 0, 0, 0, 0, 0};
                    if (command == 0xb2) return new byte[]{(byte) 0xc2, 0, 0, 0, 0, 0, 5, 0, 0, 0, 1, 0, 0, 0};
                    throw new AssertionError("取消后多余的请求");
                }, content(new byte[5]), null, null, null);
                throw new AssertionError("NFC 取消误报成功");
            } catch (NfcContentProtocol.DeviceCancelledException expected) {
                check(expected.getMessage().contains("取消"), "缺少取消提示");
            }
        }
        NfcContentProtocol.Channel nfc = new NfcContentProtocol.Channel() {
            @Override public void setTimeout(int timeoutMs) {}
            @Override public int getMaxTransceiveLength() { return 253; }
            @Override public byte[] transceive(byte[] request) {
                return (request[0] & 0xff) == 0xb0 ? new byte[]{(byte) 0xc0, 4, 96, 0, 2}
                        : new byte[]{(byte) 0xc7, 9};
            }
        };
        try {
            NfcContentProtocol.bleBootstrap(nfc, content(new byte[40000]), null);
            throw new AssertionError("蓝牙引导未中止");
        } catch (NfcContentProtocol.DeviceCancelledException expected) {
            check(expected.getMessage().contains("取消"), "取消被当成蓝牙不可用");
        }
    }

    private static void fFrames() throws IOException {
        byte[] id = {2, -2, -19, -53, 0, 4, 5, 6};
        byte[] hello = NfcFFrame.request(id, new byte[]{(byte) 0xb0});
        check(Arrays.equals(hello, new byte[]{11, (byte) 0xca, 2, -2, -19, -53, 0, 4, 5, 6,
                (byte) 0xb0}), "F HELLO");
        check(!NfcFFrame.isMono(new byte[]{8, 4, 5, 6}), "A UID");
        byte[] reply = {15, (byte) 0xcb, 2, -2, -19, -53, 0, 4, 5, 6, (byte) 0xc0, 4, 96, 0, 2};
        check(Arrays.equals(NfcFFrame.response(id, reply), new byte[]{(byte) 0xc0, 4, 96, 0, 2}), "F v4");
        for (int i = 0; i < NfcFFrame.HEADER; ++i) {
            byte[] bad = reply.clone();
            bad[i] ^= 1;
            try {
                NfcFFrame.response(id, bad);
                throw new AssertionError("接受错误帧头 " + i);
            } catch (IOException expected) {}
        }
        check(NfcFFrame.request(id, new byte[245]).length == 255, "F maximum");
        try {
            NfcFFrame.request(id, new byte[246]);
            throw new AssertionError("接受超长 NFC-F 帧");
        } catch (IOException expected) {}
    }

    private static void discoveryDuringWakeAndBle() throws InterruptedException {
        ConnectionBudget budget = new ConnectionBudget();
        budget.startHandshake(1000);
        check(budget.readerRestartDelayMs(1000, false) == 6500, "关机唤醒期间不立即重启读卡");
        check(!budget.failed(false, false, 2000), "首次断开仍可等待");
        check(budget.readerRestartDelayMs(2000, false) == 5500, "自然发现窗口未扣除握手耗时");
        budget.startHandshake(5000);
        check(budget.readerRestartDelayMs(6500, false) == 1000, "重复握手延长了唤醒窗口");
        check(budget.readerRestartDelayMs(7500, false) == 350, "唤醒超时后应快速恢复");
        check(budget.readerRestartDelayMs(2000, true) == 350, "传输阶段不等待设备开机");
        check(budget.handshakeExpired(31000, false), "总时限仍应为 30 秒");

        for (byte[] uid : new byte[][]{{8, 1, 2, 3}, {2, -2, -19, -53, 0, 4, 5, 6}}) {
            TagDiscovery tags = new TagDiscovery();
            long session = tags.resume();
            Tag first = new Tag(uid);
            Tag second = new Tag(uid.clone());
            check(tags.found(session, first), "首次发现");
            check(tags.found(session, second), "自然重选");
            tags.discard(first);
            check(tags.await(session, uid, 0) == second, "丢弃旧连接时不能清掉新的回调");
            check(tags.beginBle(session) && tags.current() == null, "蓝牙接管应清掉已用标签");
            check(!tags.found(session, first) && tags.current() == null, "蓝牙传输时重复标签被缓存");
            tags.resumeNfc(session);
            check(tags.await(session, uid, 0) == null, "掉线后不应复用旧标签");
            check(tags.found(session, second) && tags.await(session, uid, 0) == second, "掉线后未恢复收卡");
            check(tags.beginBle(session), "蓝牙再次连接");
            tags.pause();
            long next = tags.resume();
            check(!tags.usingBle() && !tags.beginBle(session), "旧会话抢占新上传");
            check(tags.beginBle(next), "新任务无法交给蓝牙");
            tags.resumeNfc(session);
            check(tags.usingBle(), "迟到的掉线事件解除新任务的去重");
        }
    }

    public static void main(String[] args) throws Exception {
        discoveryDuringWakeAndBle();
        fFrames();
        lostTargetRequiresDiscovery();
        deviceCancelled();
        chunksAndResume();
        completedResume();
        stalledWritesStop();
        bootstrap();
        oldDeviceFallsBack();
        BleTransferManagerHostTest.run();
        System.out.println("PASS Android BLE: bootstrap, address/token, chunks, resume and bounded stalls");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
