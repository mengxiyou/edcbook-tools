package cn.edc.flash;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import static cn.edc.flash.FirmwareImage.*;

/** Espressif serial download protocol. All calls run on one worker per USB port. */
final class EspFlasher {
    interface Port {
        void write(byte[] bytes, int timeoutMs) throws IOException;
        int read(byte[] buffer, int timeoutMs) throws IOException;
        void baud(int rate) throws IOException;
        void dtr(boolean asserted) throws IOException;
        void rts(boolean asserted) throws IOException;
        boolean usbJtag();
    }
    interface Stubs { InputStream open(String name) throws IOException; }
    interface Progress { void update(String stage, int percent); }
    private final Port port;
    private final Stubs stubs;
    private final Progress progress;
    private final byte[] rx = new byte[4096];
    private int pos, count;

    EspFlasher(Port port, Stubs stubs, Progress progress) {
        this.port = port;
        this.stubs = stubs;
        this.progress = progress;
    }

    String flash(FirmwareImage image, File workDir) throws IOException {
        File compressed = File.createTempFile("encoded-", ".z", workDir);
        try {
            progress.update("准备烧录", -1);
            byte[] expected = compress(image, compressed);
            progress.update("连接设备", -1);
            connect(image.chip);
            int capacity;
            try {
                command(0x0F, words(921600, 115200));
                port.baud(921600);
                pause(80);
                capacity = capacity(image.chip);
            } catch (IOException fastLinkFailed) {
                progress.update("降速重连 · 115200", -1);
                connect(image.chip);
                capacity = capacity(image.chip);
            }
            require(image.requiredCapacity <= capacity,
                    "设备 Flash 容量不足，镜像及其分区需要 " + image.requiredCapacity / MIB + " MiB");
            command(0x0B, words(0, capacity, 65536, 4096, 256, 65535));
            writeCompressed(image, compressed);
            progress.update("写后 MD5 校验", -1);
            byte[] reply = exchange(0x13, words(0, image.writeLength(), 0, 0), 0,
                    Math.max(30000, (image.length / MIB + 1) * 9000));
            checkStatus(reply, 16);
            require(MessageDigest.isEqual(expected, Arrays.copyOfRange(reply, 8, 24)),
                    "写后 MD5 不匹配，请重新烧录");
            try {
                port.dtr(false);
                port.rts(true);
                pause(port.usbJtag() ? 200 : 100);
                port.rts(false);
                return "设备已复位";
            } catch (IOException | UnsupportedOperationException e) {
                return "请手动复位设备";
            }
        } finally {
            compressed.delete();
        }
    }

    private static byte[] compress(FirmwareImage image, File destination) throws IOException {
        MessageDigest md5 = digest("MD5");
        Deflater codec = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try (InputStream in = new FileInputStream(image.file);
             OutputStream out = new DeflaterOutputStream(new FileOutputStream(destination), codec, 16384)) {
            byte[] block = new byte[32768];
            int total = 0;
            for (int n; (n = in.read(block)) >= 0;) {
                interrupted();
                md5.update(block, 0, n);
                out.write(block, 0, n);
                total += n;
            }
            require(total == image.length, "固件缓存不完整，请重新读取分享码");
            for (int i = total; i < image.writeLength(); i++) {
                out.write(0xFF);
                md5.update((byte) 0xFF);
            }
        } finally {
            codec.end();
        }
        return md5.digest();
    }

    private void writeCompressed(FirmwareImage image, File compressed) throws IOException {
        // This packet size also fits ESP32-S2/S3 USB-OTG and limits the amount of
        // flash a single highly compressible packet can ask the stub to erase.
        final int blockSize = 2048;
        int length = (int) compressed.length();
        int blocks = (length + blockSize - 1) / blockSize;
        progress.update("写入固件", 0);
        command(0x10, words(image.writeLength(), blocks, blockSize, 0, 0));
        try (DataInputStream stream = new DataInputStream(new BufferedInputStream(new FileInputStream(compressed)))) {
            int oldPercent = 0;
            for (int i = 0; i < blocks; i++) {
                byte[] block = new byte[Math.min(blockSize, length - i * blockSize)];
                stream.readFully(block);
                dataCommand(0x11, i, block);
                int percent = (i + 1) * 100 / blocks;
                if (percent != oldPercent) progress.update("写入固件", percent);
                oldPercent = percent;
            }
        }
        // The stub can ACK the last block before its SPI write has completed.
        command(0x12, words(1));
    }

    private void connect(int expectedChip) throws IOException {
        port.baud(115200);
        byte[] sync = new byte[36];
        Arrays.fill(sync, (byte) 0x55);
        System.arraycopy(new byte[]{7, 7, 18, 32}, 0, sync, 0, 4);
        boolean synced = false, residentStub = false;
        // The final attempt leaves the lines alone for devices already in ROM download mode.
        for (int attempt = 0; attempt < 3 && !synced; attempt++) {
            pos = count = 0;
            if (attempt < 2) {
                try { enterBoot(attempt == 0 ? 60 : 350); }
                catch (IOException | UnsupportedOperationException noControlLines) {
                    // A device placed in download mode by hand can already answer SYNC.
                    interrupted();
                }
            }
            for (int i = 0; i < 4 && !synced; i++) {
                try {
                    byte[] reply = exchange(0x08, sync, 0, 450);
                    checkStatus(reply, 0);
                    residentStub = le32(reply, 4) == 0;
                    if (residentStub) {
                        long end = deadline(600);
                        for (int ack = 1; ack < 8; ack++) {
                            reply = receive(0x08, end);
                            checkStatus(reply, 0);
                            residentStub &= le32(reply, 4) == 0;
                        }
                    }
                    synced = true;
                } catch (java.net.SocketTimeoutException ignored) { }
            }
        }
        require(synced, "未收到下载模式应答，请检查 OTG 数据线，或将设备手动置于下载模式后重试");
        int chip = detectChip();
        require(chip == expectedChip, "固件适用于 " + chipName(expectedChip) + "，连接的是 " + chipName(chip));
        if (!residentStub) {
            if (port.usbJtag()) prepareUsbWatchdogs(chip);
            uploadStub(chip);
        }
    }

    private void prepareUsbWatchdogs(int chip) throws IOException {
        // A USB Serial/JTAG reset can leave the RTC and super watchdogs running.
        int config, protect, swdConfig, swdProtect, swdKey, autoFeed;
        if (chip == 9 || chip == 5) {
            config = chip == 9 ? 0x60008098 : 0x60008090;
            protect = config + 0x18;
            swdConfig = protect + 4;
            swdProtect = protect + 8;
            swdKey = 0x8F1D312A;
            autoFeed = 1 << 31;
        } else if (chip == 13 || chip == 16) {
            config = 0x600B1C00;
            protect = config + (chip == 13 ? 0x18 : 0x1C);
            swdConfig = protect + 4;
            swdProtect = protect + 8;
            swdKey = 0x50D83AA1;
            autoFeed = 1 << 18;
        } else return;
        writeReg(protect, 0x50D83AA1);
        writeReg(config, 0);
        writeReg(protect, 0);
        writeReg(swdProtect, swdKey);
        writeReg(swdConfig, readReg(swdConfig) | autoFeed);
        writeReg(swdProtect, 0);
    }

    private void enterBoot(int holdMs) throws IOException {
        if (port.usbJtag()) {
            port.rts(false); port.dtr(false); pause(100);
            port.dtr(true); port.rts(false); pause(100);
            port.rts(true); port.dtr(false); port.rts(true); pause(100);
            port.dtr(false); port.rts(false);
        } else {
            // The Sticky CH343P is wired to GPIO0 and EN through the auto-reset circuit.
            port.dtr(false); port.rts(true); pause(100);
            port.dtr(true); port.rts(false); pause(holdMs);
            port.dtr(false);
        }
        pause(50);
    }

    private int detectChip() throws IOException {
        byte[] info = exchange(0x14, new byte[0], 0, 3000);
        int n = info.length - 8;
        if (n == 22 || n == 24 || n == 14 || n == 16) {
            int body = n >= 22 ? 20 : 12;
            checkStatus(info, body);
            require((le32(info, 8) & 5) == 0 && (Integer.bitCount(u8(info[12])) & 1) == 0,
                    "设备启用了安全下载、安全启动或 Flash 加密，无法写入普通分享固件");
            if (body == 20) return (int) le32(info, 20);
            require(readReg(0x40001000) == 0x7C6, "无法确认 ESP32-S2 芯片");
            return 2;
        }
        // Original ESP32 has no GET_SECURITY_INFO command.
        require((n == 2 || n == 4) && info[8] != 0 && readReg(0x40001000) == 0x00F01D83,
                "无法识别设备芯片");
        int cryptCount = (readReg(0x3FF5A000) >>> 20) & 0x7F;
        require((Integer.bitCount(cryptCount) & 1) == 0 && (readReg(0x3FF5A018) & 0x30) == 0,
                "ESP32 启用了 Flash 加密或安全启动");
        return 0;
    }

    private void uploadStub(int chip) throws IOException {
        String name = chipName(chip).toLowerCase(Locale.ROOT).replace("-", "");
        int entry;
        try (DataInputStream in = new DataInputStream(stubs.open(name))) {
            entry = in.readInt();
            for (int seg = 0; seg < 2; seg++) {
                int address = in.readInt(), length = in.readInt();
                require(length > 0 && length < 65536, "烧录组件损坏");
                int block = 1024;
                command(0x05, words(length, (length + block - 1) / block, block, address));
                for (int off = 0; off < length; off += block) {
                    byte[] data = new byte[Math.min(block, length - off)];
                    in.readFully(data);
                    dataCommand(0x07, off / block, data);
                }
            }
        }
        // On USB, ROM's MEM_END reply can be lost as the stub takes over.
        send(0x06, words(0, entry), 0);
        long deadline = deadline(4000);
        while (true) {
            byte[] frame = frame(deadline);
            if (Arrays.equals(frame, new byte[]{'O','H','A','I'})) break;
            if (isReply(frame, 0x06)) checkStatus(frame, 0);
        }
    }

    private int capacity(int chip) throws IOException {
        int base = chip == 0 ? 0x3FF42000 : chip == 2 ? 0x3F402000 :
                chip == 13 || chip == 16 ? 0x60003000 : 0x60002000;
        int usr = base + (chip == 0 ? 0x1C : 0x18);
        int usr2 = usr + 8, miso = usr + 16;
        int w0 = base + (chip == 0 ? 0x80 : 0x58);
        int oldUsr = readReg(usr), oldUsr2 = readReg(usr2), oldMiso = readReg(miso);
        int id;
        try {
            writeReg(miso, 23);
            writeReg(usr, 0x90000000);
            writeReg(usr2, 0x7000009F); // 8-bit JEDEC RDID, followed by 24 read bits
            writeReg(w0, 0);
            writeReg(base, 1 << 18);
            long end = deadline(2000);
            while ((readReg(base) & (1 << 18)) != 0) remaining(end);
            id = readReg(w0) & 0xFFFFFF;
        } finally {
            writeReg(usr, oldUsr);
            writeReg(usr2, oldUsr2);
            writeReg(miso, oldMiso);
        }
        int code = id >>> 16;
        if ((id & 255) == 0x1F) code = 15 + ((id >>> 8) & 31);
        else if (code >= 0x32 && code <= 0x3A) code -= 0x20;
        else if (code >= 0x20 && code <= 0x22) code -= 6;
        require(code >= 18 && code <= 28 && (id & 255) != 0 && (id & 255) != 255,
                "无法读取 Flash 的 JEDEC 容量，已停止烧录");
        return 1 << code;
    }

    private int readReg(int address) throws IOException {
        return (int) le32(command(0x0A, words(address)), 4);
    }
    private void writeReg(int address, int value) throws IOException {
        command(0x09, words(address, value, -1, 0));
    }
    private void dataCommand(int op, int sequence, byte[] data) throws IOException {
        byte[] payload = Arrays.copyOf(words(data.length, sequence, 0, 0), 16 + data.length);
        System.arraycopy(data, 0, payload, 16, data.length);
        int sum = 0xEF;
        for (byte b : data) sum ^= u8(b);
        checkStatus(exchange(op, payload, sum, 30000), 0);
    }
    private byte[] command(int op, byte[] payload) throws IOException {
        byte[] response = exchange(op, payload, 0, 30000);
        checkStatus(response, 0);
        return response;
    }
    private static void checkStatus(byte[] response, int body) throws IOException {
        int i = 8 + body;
        // ROMs append two or four status bytes; the RAM stub appends two.
        require((response.length == i + 2 || response.length == i + 4) && response[i] == 0,
                String.format(Locale.ROOT, "设备拒绝烧录命令 0x%02X（%02X）",
                        response[1], response.length > i + 1 ?
                                (response[i + 1] != 0 ? u8(response[i + 1]) : u8(response[i])) : 0));
    }
    private static boolean isReply(byte[] p, int op) {
        return p.length >= 10 && p[0] == 1 && u8(p[1]) == op && le16(p, 2) == p.length - 8;
    }
    private byte[] exchange(int op, byte[] body, int checksum, int timeout) throws IOException {
        send(op, body, checksum);
        return receive(op, deadline(timeout));
    }
    private byte[] receive(int op, long end) throws IOException {
        while (true) {
            byte[] p = frame(end);
            if (isReply(p, op)) return p;
            // Early ESP32 ROMs can reply to unsupported commands with another opcode.
            if (op == 0x14 && p.length >= 10 && isReply(p, u8(p[1])) && p[8] != 0 && p[9] == 5) return p;
        }
    }
    private void send(int op, byte[] payload, int checksum) throws IOException {
        interrupted();
        ByteBuffer raw = ByteBuffer.allocate(8 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        raw.put((byte) 0).put((byte) op).putShort((short) payload.length).putInt(checksum).put(payload);
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.capacity() + 16);
        out.write(0xC0);
        for (byte value : raw.array()) {
            int b = u8(value);
            if (b == 0xC0 || b == 0xDB) { out.write(0xDB); out.write(b == 0xC0 ? 0xDC : 0xDD); }
            else out.write(b);
        }
        out.write(0xC0);
        port.write(out.toByteArray(), 3000);
    }
    private byte[] frame(long end) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(48);
        boolean started = false, escaped = false;
        while (true) {
            int time = remaining(end);
            if (pos >= count) {
                interrupted();
                count = port.read(rx, Math.min(time, 250));
                pos = 0;
                if (count <= 0) continue;
            }
            int b = u8(rx[pos++]);
            if (b == 0xC0) {
                if (started && !escaped && out.size() > 0) return out.toByteArray();
                out.reset(); started = true; escaped = false;
            } else if (started) {
                if (escaped) {
                    if (b == 0xDC || b == 0xDD) out.write(b == 0xDC ? 0xC0 : 0xDB);
                    else { started = false; out.reset(); }
                    escaped = false;
                } else if (b == 0xDB) escaped = true;
                else out.write(b);
                if (out.size() > 4096) { started = false; escaped = false; out.reset(); }
            }
        }
    }

    static byte[] words(int... values) {
        ByteBuffer b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : values) b.putInt(v);
        return b.array();
    }
    private static long deadline(int ms) { return System.nanoTime() + ms * 1000000L; }
    private static int remaining(long end) throws IOException {
        long nanos = end - System.nanoTime();
        if (nanos <= 0) throw new java.net.SocketTimeoutException("等待设备应答超时");
        return (int) ((nanos + 999999) / 1000000);
    }
    static void interrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("操作已中止");
    }
    private static void pause(int ms) throws IOException {
        try { Thread.sleep(ms); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); interrupted(); }
    }
}
