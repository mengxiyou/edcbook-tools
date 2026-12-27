package cn.edc.flash;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** A combined M5Burner binary, with all addresses relative to flash offset zero. */
final class FirmwareImage {
    static final int MIB = 1024 * 1024;
    static final int MAX_SIZE = 128 * MIB;
    final File file;
    final int chip, length, requiredCapacity;
    final boolean edcBook;
    final String project, version;

    int writeLength() { return (length + 3) & ~3; }
    int eraseLength() { return (length + 4095) & ~4095; }

    private FirmwareImage(File file, int chip, int length, int requiredCapacity, boolean edcBook,
                          String project, String version) {
        this.file = file;
        this.chip = chip;
        this.length = length;
        this.requiredCapacity = requiredCapacity;
        this.edcBook = edcBook;
        this.project = project;
        this.version = version;
    }

    static String chipName(int chip) throws IOException {
        switch (chip) {
            case 0: return "ESP32";
            case 2: return "ESP32-S2";
            case 5: return "ESP32-C3";
            case 9: return "ESP32-S3";
            case 13: return "ESP32-C6";
            case 16: return "ESP32-H2";
            default: throw new IOException("暂不支持此固件的芯片编号 " + chip);
        }
    }

    static FirmwareImage inspect(File file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            require(in.length() > 0x8000 && in.length() <= MAX_SIZE, "需要 M5Burner 的合并 BIN 镜像");
            int size = (int) in.length();
            int boot = bytes(in, 0, 1)[0] == (byte) 0xE9 ? 0 : 0x1000;
            byte[] header = bytes(in, boot, 24);
            require(u8(header[0]) == 0xE9, "没有找到 ESP 引导镜像");
            int chip = le16(header, 12);
            chipName(chip);
            require(boot == ((chip == 0 || chip == 2) ? 0x1000 : 0),
                    "镜像的引导地址与目标芯片不匹配");
            int capacityBits = u8(header[3]) >>> 4;
            require(capacityBits <= 7, "镜像头的 Flash 容量无效");
            int declared = MIB << capacityBits;
            int table = findTable(in, size);
            validateSegmentImage(in, boot, table, chip, false);

            MessageDigest tableMd5 = digest("MD5");
            List<long[]> partitions = new ArrayList<>();
            int maxEnd = Math.max(declared, size);
            boolean hasApp = false, edc = false;
            String appName = "", appVersion = "";
            boolean ended = false;
            for (int i = 0; i < 0x1000; i += 32) {
                byte[] entry = bytes(in, table + i, 32);
                int magic = le16(entry, 0);
                if (magic == 0xEBEB) {
                    require(MessageDigest.isEqual(tableMd5.digest(), Arrays.copyOfRange(entry, 16, 32)),
                            "分区表 MD5 不匹配");
                    ended = true;
                    break;
                }
                if (magic == 0xFFFF) { ended = true; break; }
                require(magic == 0x50AA, "分区表条目损坏");
                tableMd5.update(entry);
                long start = le32(entry, 4), count = le32(entry, 8), end = start + count;
                int type = u8(entry[2]);
                require(count > 0 && end <= MAX_SIZE, "分区超出可支持的 Flash 范围");
                if (type == 2 || type == 3) continue; // ESP-IDF bootloader/partition-table descriptors
                require(start >= table + 0x1000 && (start & 4095) == 0, "分区起点无效");
                for (long[] previous : partitions)
                    require(start >= previous[1] || end <= previous[0], "固件的分区相互重叠");
                partitions.add(new long[]{start, end});
                maxEnd = Math.max(maxEnd, (int) end);
                if (type == 0 && start < size) {
                    int first = u8(bytes(in, start, 1)[0]);
                    if (first == 0xFF) continue; // unpopulated OTA partition
                    require(first == 0xE9, "应用分区的 ESP 镜像头无效");
                    String project = validateSegmentImage(in, (int) start, Math.min(end, size), chip, true);
                    hasApp = true;
                    if (!project.isEmpty() && appName.isEmpty()) {
                        appName = project;
                        appVersion = stringAt(in, start + 0x30);
                    }
                    if (project.toLowerCase(Locale.ROOT).replace("_", "").replace(" ", "").startsWith("edcbook")) {
                        require(start == 0x10000 && table == 0x8000 && chip == 9 && boot == 0,
                                "EDCBook 完整包的引导、分区表或应用地址不符");
                        edc = true;
                    }
                }
            }
            require(ended && hasApp, "镜像中没有完整可用的应用分区");
            if (edc) require(size == 16 * MIB && maxEnd <= size,
                    "EDCBook 需要完整的 16 MiB 镜像，包含字库和文件系统");
            return new FirmwareImage(file, chip, size, maxEnd, edc, appName, appVersion);
        }
    }

    private static int findTable(RandomAccessFile in, int size) throws IOException {
        for (int offset = 0x8000; offset + 4096 <= size && offset < 0x100000; offset += 4096)
            if (le16(bytes(in, offset, 2), 0) == 0x50AA) return offset;
        throw new IOException("未找到 ESP 分区表，请使用完整烧录包");
    }

    private static String validateSegmentImage(RandomAccessFile in, int start, long limit,
                                              int chip, boolean app) throws IOException {
        byte[] header = bytes(in, start, 24);
        int segments = u8(header[1]);
        require(u8(header[0]) == 0xE9 && segments >= 1 && segments <= 16 && le16(header, 12) == chip
                && (header[23] == 0 || header[23] == 1), "ESP 镜像头或芯片编号无效");
        MessageDigest sha = digest("SHA-256");
        sha.update(header);
        long pos = start + 24L;
        int checksum = 0xEF;
        String project = "";
        byte[] buffer = new byte[16384];
        for (int i = 0; i < segments; i++) {
            require(pos + 8 <= limit, "ESP 段头被截断");
            byte[] segment = bytes(in, pos, 8);
            sha.update(segment);
            long length = le32(segment, 4);
            pos += 8;
            require((length & 3) == 0 && pos + length <= limit, "ESP 镜像段长度越界");
            if (app && i == 0 && length >= 256 && le32(bytes(in, pos, 4), 0) == 0xABCD5432L) {
                project = stringAt(in, pos + 48);
            }
            in.seek(pos);
            for (long left = length; left > 0;) {
                int n = (int) Math.min(left, buffer.length);
                in.readFully(buffer, 0, n);
                sha.update(buffer, 0, n);
                for (int b = 0; b < n; b++) checksum ^= u8(buffer[b]);
                left -= n;
            }
            pos += length;
        }
        int tail = 16 - (int) ((pos - start) % 16);
        require(pos + tail + (header[23] == 1 ? 32 : 0) <= limit, "ESP 校验字段被截断");
        byte[] padding = bytes(in, pos, tail);
        require(u8(padding[tail - 1]) == checksum, "ESP 镜像段校验失败");
        if (header[23] == 1) {
            sha.update(padding);
            require(MessageDigest.isEqual(sha.digest(), bytes(in, pos + tail, 32)), "ESP 镜像 SHA-256 不匹配");
        }
        return project;
    }

    static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new IOException(reason);
    }

    static int u8(byte b) { return b & 255; }
    static int le16(byte[] b, int i) { return u8(b[i]) | (u8(b[i + 1]) << 8); }
    static long le32(byte[] b, int i) { return le16(b, i) | ((long) le16(b, i + 2) << 16); }

    static MessageDigest digest(String algorithm) {
        try { return MessageDigest.getInstance(algorithm); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static String stringAt(RandomAccessFile in, long offset) throws IOException {
        byte[] data = bytes(in, offset, 32);
        int end = 0;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, 0, end, StandardCharsets.UTF_8).trim();
    }

    private static byte[] bytes(RandomAccessFile in, long pos, int n) throws IOException {
        in.seek(pos);
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }
}
