package cn.edc.flash;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.InflaterInputStream;

public final class FlashRegression {
    static final int MB = 1024 * 1024;
    static final Path STUBS = Paths.get("app/src/main/assets/stubs");
    static void check(boolean ok, String detail) {
        if (!ok)
            throw new AssertionError(detail);
    }
    static void put32(byte[] bytes, int at, int n) {
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(at, n);
    }
    static int num(byte[] b, int at) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(at);
    }
    static byte[] digest(String name, byte[] bytes) throws Exception {
        return MessageDigest.getInstance(name).digest(bytes);
    }

    static void imageAt(byte[] bytes, int offset, int chip, boolean app) throws Exception {
        int len = app ? 4096 : 128;
        byte[] payload = new byte[len];
        new Random(107).nextBytes(payload);
        if (app) {
            Arrays.fill(payload, 16, 80, (byte) 0);
            put32(payload, 0, 0xABCD5432);
            System.arraycopy("regression".getBytes(StandardCharsets.US_ASCII), 0, payload, 16, 10);
            String project = chip == 9 ? "EDC_Book_3.x" : "Cardputer";
            System.arraycopy(project.getBytes(StandardCharsets.US_ASCII), 0, payload, 48, project.length());
        }
        Arrays.fill(bytes, offset, offset + 32, (byte) 0);
        bytes[offset] = (byte) 0xE9;
        bytes[offset + 1] = 1;
        bytes[offset + 3] = (byte) (chip == 9 ? 0x40 : 0x20);
        bytes[offset + 12] = (byte) chip;
        bytes[offset + 23] = 1;
        put32(bytes, offset + 28, payload.length);
        System.arraycopy(payload, 0, bytes, offset + 32, len);
        int checkPos = offset + 32 + len + 15;
        int xor = 0xEF;
        for (byte p : payload)
            xor ^= p & 255;
        bytes[checkPos] = (byte) xor;
        System.arraycopy(digest("SHA-256", Arrays.copyOfRange(bytes, offset, checkPos + 1)), 0, bytes,
                checkPos + 1, 32);
    }

    static byte[] fixture(int chip) throws Exception {
        byte[] bytes = new byte[chip == 9 ? 16 * MB : 256 * 1024 - 7];
        Arrays.fill(bytes, (byte) 0xFF);
        imageAt(bytes, chip == 0 || chip == 2 ? 0x1000 : 0, chip, false);
        imageAt(bytes, 0x10000, chip, true);
        byte[] partition = new byte[32];
        partition[0] = (byte) 0xAA;
        partition[1] = 0x50;
        put32(partition, 4, 0x10000);
        put32(partition, 8, 2 * MB);
        System.arraycopy(partition, 0, bytes, 0x8000, 32);
        bytes[0x8020] = (byte) 0xEB;
        bytes[0x8021] = (byte) 0xEB;
        System.arraycopy(digest("MD5", partition), 0, bytes, 0x8030, 16);
        // The partition allocation may be larger than a generic merged download.
        bytes[bytes.length - 1] = 0x35;
        return bytes;
    }

    // A serial peer, independent of the client's SLIP encoder and command reader.
    // It inflates the actual wire payload into a 32 MiB flash and computes MD5 there.
    static final class Peer implements EspFlasher.Port {
        final int chip;
        final boolean jtag;
        final byte[] flash = new byte[32 * MB];
        final Map<Integer, Integer> regs = new HashMap<>();
        final List<String> lines = new ArrayList<>();
        final ArrayDeque<Byte> rx = new ArrayDeque<>();
        int capacityCode = 0x19, partSize, blockCount, blockSize, seq, ramSeq, starts, baudRate, ramStarts;
        boolean wrongMd5, detached, rejectFast, rejectedFast, stub, resident, hashRequested,
                resetAfterVerify, verified;
        ByteArrayOutputStream compressed;

        Peer(int chip, boolean jtag) {
            this.chip = chip;
            this.jtag = jtag;
            Arrays.fill(flash, (byte) 0x6A);
        }
        public boolean usbJtag() {
            return jtag;
        }
        public void baud(int rate) throws IOException {
            if (rejectFast && rate == 921600) {
                rejectedFast = true;
                throw new IOException("fast link failed");
            }
            baudRate = rate;
        }
        public void dtr(boolean b) {
            lines.add("D" + (b ? '1' : '0'));
        }
        public void rts(boolean b) {
            lines.add("R" + (b ? '1' : '0'));
            if (hashRequested && !b)
                resetAfterVerify = true;
        }
        public int read(byte[] buf, int timeout) {
            int n = Math.min(7, rx.size());
            for (int i = 0; i < n; i++)
                buf[i] = rx.remove();
            return n;
        }
        void frame(byte[] body) {
            rx.add((byte) 0xC0);
            for (byte b : body) {
                if (b == (byte) 0xC0 || b == (byte) 0xDB) {
                    rx.add((byte) 0xDB);
                    rx.add(b == (byte) 0xC0 ? (byte) 0xDC : (byte) 0xDD);
                } else
                    rx.add(b);
            }
            rx.add((byte) 0xC0);
        }
        void reply(int op, int val, byte[] result, int status) {
            int tail = stub ? 2 : 4;
            ByteBuffer resp = ByteBuffer.allocate(8 + result.length + tail).order(ByteOrder.LITTLE_ENDIAN);
            resp.put((byte) 1)
                    .put((byte) op)
                    .putShort((short) (result.length + tail))
                    .putInt(val)
                    .put(result)
                    .put((byte) status);
            frame(resp.array());
        }
        public void write(byte[] wire, int time) throws IOException {
            check(wire[0] == (byte) 0xC0 && wire[wire.length - 1] == (byte) 0xC0, "SLIP delimiters");
            ByteArrayOutputStream decoded = new ByteArrayOutputStream();
            for (int i = 1; i < wire.length - 1; i++) {
                int c = wire[i] & 255;
                if (c == 219) {
                    int esc = wire[++i] & 255;
                    check(esc == 220 || esc == 221, "SLIP escape");
                    c = esc == 220 ? 192 : 219;
                }
                decoded.write(c);
            }
            byte[] packet = decoded.toByteArray(), p = Arrays.copyOfRange(packet, 8, packet.length),
                   result = {};
            int op = packet[1] & 255, val = 0, status = 0;
            check(packet[0] == 0 && ((packet[2] & 255) | (packet[3] & 255) << 8) == p.length,
                    "command layout");
            switch (op) {
                case 8:
                    check(baudRate == 115200 && p.length == 36 && p[0] == 7 && p[3] == 32, "ROM sync");
                    stub = resident;
                    val = resident ? 0 : 0x20120707;
                    for (int i = 0; i < 7; i++)
                        reply(8, val, new byte[0], 0);
                    break;
                case 0x14:
                    if (chip == 0) {
                        frame(new byte[] {1, 0, 4, 0, 0, 0, 0, 0, 1, 5, 0, 0});
                        return;
                    } else if (chip == 2)
                        result = new byte[12];
                    else {
                        result = new byte[20];
                        put32(result, 12, chip);
                    }
                    break;
                case 5:
                    ramSeq = 0;
                    ramStarts++;
                    break;
                case 7:
                    check(num(p, 4) == ramSeq++, "RAM sequence");
                    checkPayload(p, packet);
                    break;
                case 6:
                    check(num(p, 0) == 0 && ramStarts >= 2, "stub entry");
                    reply(op, 0, result, 0);
                    stub = true;
                    frame(new byte[] {'O', 'H', 'A', 'I'});
                    return;
                case 0x0F:
                    check(stub && num(p, 0) == 921600 && num(p, 4) == 115200, "baud change");
                    break;
                case 9: {
                    int addr = num(p, 0);
                    check(num(p, 8) == -1, "register mask");
                    regs.put(addr, num(p, 4));
                    int base = chip == 0               ? 0x3FF42000
                            : chip == 2                ? 0x3F402000
                            : chip == 13 || chip == 16 ? 0x60003000
                                                       : 0x60002000;
                    if (addr == base && num(p, 4) == 1 << 18) {
                        int user = base + (chip == 0 ? 0x1C : 0x18);
                        check(regs.get(user) == 0x90000000 && regs.get(user + 8) == 0x7000009F
                                        && regs.get(user + 16) == 23,
                                "JEDEC RDID setup");
                        regs.put(addr, 0);
                        regs.put(base + (chip == 0 ? 0x80 : 0x58), (capacityCode << 16) | 0x40EF);
                    }
                    break;
                }
                case 10:
                    val = num(p, 0) == 0x40001000 ? (chip == 0 ? 0x00F01D83 : 0x7C6)
                                                  : regs.getOrDefault(num(p, 0), 0);
                    break;
                case 0x0B:
                    check(num(p, 4) == (1 << capacityCode), "physical SPI capacity");
                    break;
                case 0x10:
                    check(stub && num(p, 12) == 0 && num(p, 16) == 0, "merged offset / plain flash");
                    starts++;
                    partSize = num(p, 0);
                    blockCount = num(p, 4);
                    blockSize = num(p, 8);
                    seq = 0;
                    check((partSize & 3) == 0, "flash word alignment");
                    Arrays.fill(flash, 0, (partSize + 4095) & ~4095, (byte) 0xff);
                    compressed = new ByteArrayOutputStream();
                    break;
                case 0x11:
                    if (detached)
                        throw new IOException("USB disconnected");
                    checkPayload(p, packet);
                    check(num(p, 4) == seq++ && num(p, 0) <= blockSize, "flash sequence");
                    compressed.write(p, 16, p.length - 16);
                    break;
                case 0x12:
                    check(num(p, 0) == 1 && seq == blockCount, "end without reboot");
                    try (InflaterInputStream stream = new InflaterInputStream(
                                 new ByteArrayInputStream(compressed.toByteArray()))) {
                        int off = 0, n;
                        byte[] buf = new byte[32768];
                        while ((n = stream.read(buf)) != -1) {
                            System.arraycopy(buf, 0, flash, off, n);
                            off += n;
                        }
                        check(off == partSize, "inflated length");
                    }
                    break;
                case 0x13:
                    hashRequested = true;
                    check(num(p, 0) == 0 && num(p, 4) == partSize && seq == blockCount, "MD5 region");
                    MessageDigest md5 = FirmwareImage.digest("MD5");
                    md5.update(flash, 0, partSize);
                    result = md5.digest();
                    if (wrongMd5)
                        result[0] ^= 1;
                    else
                        verified = true;
                    break;
                default:
                    throw new AssertionError("unexpected opcode " + op);
            }
            reply(op, val, result, status);
        }
        void checkPayload(byte[] p, byte[] pkt) {
            int xor = 0xEF;
            for (int i = 16; i < p.length; i++)
                xor ^= p[i] & 255;
            check(num(p, 0) == p.length - 16 && num(pkt, 4) == xor, "data checksum or length");
        }
    }

    static void flash(FirmwareImage img, Peer peer, File tmp) throws IOException {
        new EspFlasher(peer, n -> Files.newInputStream(STUBS.resolve(n + ".stub")), (s, p) -> {})
                .flash(img, tmp);
    }
    interface Action {
        void run() throws Exception;
    }
    static void rejects(Action a, String expected) throws Exception {
        try {
            a.run();
        } catch (IOException error) {
            check(error.getMessage().contains(expected), "unexpected: " + error);
            return;
        }
        throw new AssertionError("accepted " + expected);
    }
    static void success(Path dir, byte[] bytes, int chip, boolean jtag, boolean fallback) throws Exception {
        File file = dir.resolve("full.bin").toFile();
        Files.write(file.toPath(), bytes);
        FirmwareImage image = FirmwareImage.inspect(file);
        Peer peer = new Peer(chip, jtag);
        peer.rejectFast = fallback;
        flash(image, peer, dir.toFile());
        check(peer.starts == 1 && peer.resetAfterVerify && peer.rejectedFast == fallback, "completion");
        check(Arrays.equals(bytes, 0, bytes.length, peer.flash, 0, bytes.length), "flash readback");
        for (int i = bytes.length; i < image.eraseLength(); i++)
            check(peer.flash[i] == (byte) 0xff, "last sector padding");
        for (int i = image.eraseLength(); i < peer.flash.length; i++)
            check(peer.flash[i] == 0x6a, "outside image modified");
        String prefix = jtag ? "R0 D0 D1 R0 R1 D0 R1 D0 R0" : "D0 R1 D1 R0 D0";
        check(String.join(" ", peer.lines).startsWith(prefix), "reset order");
    }
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        byte[] bytes = fixture(9);
        File f = dir.resolve("full.bin").toFile();
        success(dir, bytes, 9, false, false);
        success(dir, fixture(0), 0, false, true);
        success(dir, fixture(5), 5, true, false);
        success(dir, fixture(2), 2, false, false);
        success(dir, fixture(13), 13, true, false);
        success(dir, fixture(16), 16, true, false);
        System.out.println(
                "PASS CH343/Sticky 16 MiB in 32 MiB, ESP32 at 0x1000, USB-JTAG, slow-baud reconnect");
        Files.write(f.toPath(), bytes);
        FirmwareImage img = FirmwareImage.inspect(f);
        check(img.edcBook && img.requiredCapacity == 16 * MB && img.version.equals("regression"),
                "EDCBook plan");
        Peer resident = new Peer(9, false);
        resident.resident = true;
        flash(img, resident, dir.toFile());
        check(resident.ramStarts == 0 && resident.verified, "resident stub overwritten");
        Peer wrong = new Peer(5, false);
        rejects(() -> flash(img, wrong, dir.toFile()), "固件适用于");
        check(wrong.starts == 0, "wrong-chip write");
        Peer small = new Peer(9, false);
        small.capacityCode = 0x17;
        rejects(() -> flash(img, small, dir.toFile()), "容量不足");
        check(small.starts == 0, "too-large write");
        Peer disconnected = new Peer(9, false);
        disconnected.detached = true;
        rejects(() -> flash(img, disconnected, dir.toFile()), "disconnected");
        check(!disconnected.verified, "disconnect accepted");
        Peer badMd5 = new Peer(9, false);
        badMd5.wrongMd5 = true;
        rejects(() -> flash(img, badMd5, dir.toFile()), "MD5");
        check(!badMd5.resetAfterVerify, "MD5 failure reset");
        for (int index : new int[] {0x30, 0x10020 + 103, 0x8030}) {
            bytes[index] ^= 1;
            Files.write(f.toPath(), bytes);
            rejects(() -> FirmwareImage.inspect(f), index == 0x8030 ? "MD5" : "校验");
            bytes[index] ^= 1;
        }
        Files.write(f.toPath(), Arrays.copyOf(bytes, bytes.length - 1));
        rejects(() -> FirmwareImage.inspect(f), "16 MiB");
        System.out.println("PASS wrong chip, insufficient capacity, disconnect, MD5 mismatch, damaged "
                           + "sections/table, truncated EDCBook");
        for (int i = 1; i < args.length; i++) {
            File candidate = new File(args[i]);
            FirmwareImage real = FirmwareImage.inspect(candidate);
            if (i == 1) {
                Peer peer = new Peer(real.chip, false);
                flash(real, peer, dir.toFile());
                check(peer.verified, "release verification");
            }
            System.out.println(
                    "PASS release image " + candidate.getName() + " (" + real.length + " bytes)");
        }
    }
}
