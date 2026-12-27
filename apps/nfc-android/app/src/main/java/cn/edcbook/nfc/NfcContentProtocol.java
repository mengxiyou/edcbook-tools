package cn.edcbook.nfc;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;


/** Wire format shared with src/NfcContentProtocol.h. */
final class NfcContentProtocol {
    static final int VERSION = 4;
    static final int KIND_TEXT_UTF8 = 1;
    static final int KIND_IMAGE_MONO = 2;
    static final int KIND_BOOK = 3;
    static final int KIND_FONT = 4;
    static final int KIND_IMAGE_FILE = 5;
    static final int OPTION_PRESENT = 1;
    static final int CMD_HELLO = 0xB0;
    static final int CMD_BEGIN = 0xB1;
    static final int CMD_WRITE = 0xB2;
    static final int CMD_COMMIT = 0xB3;
    static final int CMD_ABORT = 0xB4;
    static final int CMD_STATUS = 0xB5;
    static final int CMD_BLE_BEGIN = 0xB7;
    static final int RSP_HELLO = 0xC0;
    static final int RSP_BEGIN = 0xC1;
    static final int RSP_WRITE = 0xC2;
    static final int RSP_COMMIT = 0xC3;
    static final int RSP_STATUS = 0xC5;
    static final int RSP_BLE_BEGIN = 0xC7;
    static final int FEATURE_BLE = 0x02;
    static final int MAX_CHUNK = 96;
    static final int BLE_THRESHOLD_BYTES = 32 * 1024;
    static final int PENDING_CHUNKS = 4;
    static final int MAX_UNANSWERED_FRAMES = 4;
    static final int MAX_STALLED_CHUNKS = 4;
    private static final int FRAME_OVERHEAD_BYTES = 20;
    static final int MAX_IMAGE_WIDTH = 480;
    static final int MAX_IMAGE_HEIGHT = 800;
    static final int MAX_TEXT_BYTES = 4096;
    static final int MAX_BOOK_BYTES = 128 * 1024 * 1024;
    static final int MAX_FONT_BYTES = 32 * 1024 * 1024;
    static final int MAX_IMAGE_BYTES = 512 * 1024;
    static final int MAX_FILENAME_BYTES = 96;

    private static final int BUSY = 7;
    static final int CANCELLED = 9;
    static final int STORAGE_BUSY = 10;
    private static final int IO_ATTEMPTS = 3;
    static final int HELLO_TIMEOUT_MS = 1000;
    static final int COMMAND_TIMEOUT_MS = 2000;
    static final int WRITE_TIMEOUT_MS = 100;
    static final int STATUS_TIMEOUT_MS = 100;
    private static final long BUSY_TIMEOUT_MS = 30000;
    private static final long COMMIT_BUSY_TIMEOUT_MS = 120000;

    static final class LinkLostException extends IOException {
        LinkLostException(Throwable cause) { super(cause); }
    }

    static class ProtocolException extends IOException {
        ProtocolException(String message) { super(message); }
    }

    static final class DeviceCancelledException extends ProtocolException {
        DeviceCancelledException() { super("Mono 已取消上传"); }
    }

    static final class BleUnavailableException extends IOException {
        BleUnavailableException(String message) { super(message); }
        BleUnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    static final class BleInfo {
        String address;
        int addressType;
        byte[] token;
        long id;
    }

    interface Trace { void log(String message); }
    interface Progress { void update(long offset, long total); }
    interface Channel {
        void setTimeout(int timeoutMs);
        int getMaxTransceiveLength();
        byte[] transceive(byte[] frame) throws IOException;
    }

    interface Exchange { byte[] transceive(byte[] frame, int timeoutMs) throws IOException; }
    interface DataSource {
        void read(int offset, byte[] output, int outputOffset, int length) throws IOException;
        void close();
    }

    private NfcContentProtocol() {}

    // 实机上进程冷启动后的首个 ThreadLocalRandom 值会重复，不能用于区分新选择和续传。
    private static final SecureRandom CONTENT_IDS = new SecureRandom();

    static long newContentId() {
        return CONTENT_IDS.nextLong();
    }

    private static long crc32Bytes(byte[] data) {
        if (data == null) return 0;
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static final class MemoryDataSource implements DataSource {
        private final byte[] data;

        MemoryDataSource(byte[] data) { this.data = data == null ? new byte[0] : data; }

        @Override
        public void read(int offset, byte[] output, int outputOffset, int length) {
            System.arraycopy(data, offset, output, outputOffset, length);
        }

        @Override
        public void close() {}
    }

    static final class Content {
        final long id;
        final int kind;
        final int width;
        final int height;
        final DataSource source;
        final int length;
        final long crc;
        final boolean streaming;
        final String fileName;
        final int options;

        Content(int kind, int width, int height, byte[] data, String fileName, int options) {
            this(kind, width, height, data, fileName, options, newContentId());
        }

        Content(int kind, int width, int height, byte[] data, String fileName, int options, long id) {
            this(kind, width, height, new MemoryDataSource(data), data == null ? 0 : data.length,
                    crc32Bytes(data), fileName, options, id, false);
        }

        Content(int kind, int width, int height, DataSource source, int length, long crc,
                String fileName, int options, long id) {
            this(kind, width, height, source, length, crc, fileName, options, id, true);
        }

        private Content(int kind, int width, int height, DataSource source, int length, long crc,
                String fileName, int options, long id, boolean streaming) {
            this.kind = kind;
            this.width = width;
            this.height = height;
            this.source = source;
            this.length = length;
            this.crc = crc;
            this.fileName = fileName;
            this.options = options;
            this.id = id;
            this.streaming = streaming;
        }

        void read(int offset, byte[] output, int outputOffset, int readLength) throws IOException {
            if (source == null || output == null || offset < 0 || readLength < 0 || outputOffset < 0
                    || offset > length - readLength || outputOffset > output.length - readLength) {
                throw new IOException("读取位置无效");
            }
            source.read(offset, output, outputOffset, readLength);
        }

        void close() {
            if (source != null) source.close();
        }
    }

    static void put16(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
    }

    static void put32(byte[] out, int offset, long value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
    }

    static void put64(byte[] out, int offset, long value) {
        put32(out, offset, value);
        put32(out, offset + 4, value >>> 32);
    }

    static int u16(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
    }

    static long u32(byte[] data, int offset) {
        return (data[offset] & 0xffL)
                | ((data[offset + 1] & 0xffL) << 8)
                | ((data[offset + 2] & 0xffL) << 16)
                | ((data[offset + 3] & 0xffL) << 24);
    }

    static long u64(byte[] data, int offset) {
        return u32(data, offset) | (u32(data, offset + 4) << 32);
    }

    private static final int[] LATENCY_BINS_MS = {5, 10, 20, 50, 100, 250, 500, 1000};

    private static final class TransferMetrics {
        private final long startedNs = System.nanoTime();
        private final int[] histogram = new int[LATENCY_BINS_MS.length];
        private int chunkBytes;
        private int chunks;
        private int bytes;
        private int baseOffset;
        private int calls;
        private int retries;
        private int timeouts;
        private int requestedRetries;
        private int statusProbes;
        private long transceiveNs;
        private long maxNs;

        void startChunk(int bytes) {
            chunkBytes = bytes;
        }

        void recordCall(long elapsedNs, int attempt) {
            ++calls;
            if (attempt > 0) ++retries;
            transceiveNs += elapsedNs;
            maxNs = Math.max(maxNs, elapsedNs);
            final long elapsedMs = elapsedNs / 1000000;
            int index = 0;
            while (index < LATENCY_BINS_MS.length - 1 && elapsedMs >= LATENCY_BINS_MS[index]) {
                ++index;
            }
            ++histogram[index];
        }

        void recordChunk() {
            ++chunks;
        }

        void recordConfirmed(int offset) {
            bytes = Math.max(bytes, offset - baseOffset);
        }

        private int countAtLeast(int milliseconds) {
            int first = 0;
            while (first < LATENCY_BINS_MS.length && LATENCY_BINS_MS[first] <= milliseconds) ++first;
            int count = 0;
            for (int i = first; i < histogram.length; ++i) count += histogram[i];
            return count;
        }

        private int p95() {
            if (calls == 0) return 0;
            final int target = (calls * 95 + 99) / 100;
            int seen = 0;
            for (int i = 0; i < histogram.length; ++i) {
                seen += histogram[i];
                if (seen >= target) return LATENCY_BINS_MS[i];
            }
            return LATENCY_BINS_MS[LATENCY_BINS_MS.length - 1];
        }

        void log(boolean completed, Trace trace) {
            final long elapsedMs = (System.nanoTime() - startedNs) / 1000000;
            final long bps = elapsedMs > 0 ? bytes * 1000L / elapsedMs : 0;
            trace(trace, "NFC 速率 " + (completed ? "完成" : "中断") + " bytes=" + bytes
                    + " chunks=" + chunks + " chunkBytes=" + chunkBytes
                    + " ioCalls=" + calls + " ioRetries=" + retries
                    + " ioTimeouts=" + timeouts + " missingRetries=" + requestedRetries
                    + " statusProbes=" + statusProbes
                    + " elapsedMs=" + elapsedMs + " payloadBps=" + bps
                    + " avgMs=" + (calls == 0 ? 0 : transceiveNs / calls / 1000000)
                    + " maxMs=" + maxNs / 1000000 + " p95Ms=" + p95()
                    + " slow20=" + countAtLeast(20) + " slow50=" + countAtLeast(50));
        }
    }

    private static byte[] transceive(Exchange exchange, byte[] frame, TransferMetrics metrics) throws IOException {
        IOException failure = null;
        final int command = frame.length == 0 ? -1 : frame[0] & 0xff;
        final long offset = command == CMD_WRITE && frame.length >= 9 ? u32(frame, 5) : -1;
        final boolean guided = command == CMD_WRITE || command == CMD_STATUS;
        final int attempts = guided ? 1 : IO_ATTEMPTS;
        for (int attempt = 0; attempt < attempts; ++attempt) {
            final int timeoutMs = command == CMD_HELLO ? HELLO_TIMEOUT_MS
                    : command == CMD_WRITE ? WRITE_TIMEOUT_MS
                    : command == CMD_STATUS ? STATUS_TIMEOUT_MS : COMMAND_TIMEOUT_MS;
            final long started = System.nanoTime();
            try {
                byte[] reply = exchange.transceive(frame, timeoutMs);
                final long elapsedNs = System.nanoTime() - started;
                metrics.recordCall(elapsedNs, attempt);
                final long elapsedMs = elapsedNs / 1000000;
                final int slowLogMs = guided ? 100 : 500;
                if (elapsedMs >= slowLogMs) {
                    SessionLog.d("慢 NFC 收发 cmd=" + command + " offset=" + offset
                            + " attempt=" + (attempt + 1) + " elapsedMs=" + elapsedMs);
                }
                return reply;
            } catch (IOException error) {
                final long elapsedNs = System.nanoTime() - started;
                metrics.recordCall(elapsedNs, attempt);
                final long elapsedMs = elapsedNs / 1000000;
                SessionLog.d("NFC I/O 异常 cmd=" + command + " offset=" + offset
                        + " attempt=" + (attempt + 1) + " timeoutMs=" + timeoutMs
                        + " elapsedMs=" + elapsedMs + " error=" + error);
                if (error instanceof LinkLostException) throw error;
                failure = error;
                if (attempt + 1 < attempts) {
                    try {
                        Thread.sleep(60);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("发送已取消");
                    }
                }
            }
        }
        throw failure == null ? new IOException("NFC 发送失败") : failure;
    }

    private static byte[] response(Exchange exchange, byte[] request, int type, boolean poll,
                                   Trace trace, TransferMetrics metrics) throws IOException {
        return response(exchange, request, type, poll, trace, BUSY_TIMEOUT_MS, metrics);
    }

    private static String formatReply(int type, byte[] reply) {
        StringBuilder raw = new StringBuilder("RX type=");
        raw.append(Integer.toHexString(type)).append(" raw=");
        if (reply == null) raw.append("null");
        else for (byte value : reply) raw.append(String.format("%02X", value));
        return raw.toString();
    }

    private static byte[] response(Exchange exchange, byte[] request, int type, boolean poll,
                                   Trace trace, long busyTimeoutMs, TransferMetrics metrics) throws IOException {
        long started = System.nanoTime();
        int busyCount = 0;
        final int sequence = type == RSP_WRITE && request.length >= 5 ? (int) u32(request, 1) : -1;
        while (true) {
            byte[] reply = transceive(exchange, request, metrics);
            if (reply == null || reply.length < 2 || (reply[0] & 0xff) != type) {
                trace(trace, formatReply(type, reply));
                throw new IOException("设备应答格式错误");
            }
            int status = reply[1] & 0xff;
            if (status == CANCELLED) throw new DeviceCancelledException();
            if (status == STORAGE_BUSY) throw new ProtocolException("请先退出 U 盘或结束网页写入");
            if (type != RSP_WRITE || status != 0 || (sequence & 127) == 0) {
                trace(trace, formatReply(type, reply));
            }
            if (status == 0) {
                if (busyCount != 0) {
                    trace(trace, "BUSY 已恢复 type=" + type + " seq=" + sequence
                            + " polls=" + busyCount + " elapsedMs="
                            + (System.nanoTime() - started) / 1000000);
                }
                return reply;
            }
            if (status != BUSY || !poll) {
                if (status == 8) throw new ProtocolException("设备保存失败，原有内容已保留");
                if (status == 6) throw new ProtocolException("设备内容校验失败");
                throw new ProtocolException("设备拒绝请求，状态码 " + status);
            }
            ++busyCount;
            trace(trace, "设备 BUSY type=" + type + " seq=" + sequence + " polls=" + busyCount
                    + " elapsedMs=" + (System.nanoTime() - started) / 1000000);
            if (System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(busyTimeoutMs)) {
                throw new IOException("设备仍在处理，尚未确认保存");
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("发送已取消");
            }
        }
    }

    private static boolean fileKind(int kind) {
        return kind == KIND_BOOK || kind == KIND_FONT || kind == KIND_IMAGE_FILE;
    }

    private static boolean extension(String name, String suffix) {
        return name.toLowerCase(Locale.ROOT).endsWith(suffix);
    }

    static boolean validName(int kind, String name) {
        if (!fileKind(kind)) return name == null || name.isEmpty();
        if (name == null || name.isEmpty() || name.length() > MAX_FILENAME_BYTES
                || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_FILENAME_BYTES) {
            return false;
        }
        for (int i = 0; i < name.length(); ++i) {
            char value = name.charAt(i);
            if (value < 0x20 || value == 0x7f || value == '/' || value == '\\'
                    || value == '<' || value == '>' || value == ':' || value == '"'
                    || value == '|' || value == '?' || value == '*') return false;
        }
        if (name.charAt(0) == '.' || name.endsWith(".") || name.endsWith(" ")) return false;
        if (kind == KIND_IMAGE_FILE) return extension(name, ".png");
        if (kind == KIND_FONT) {
            return extension(name, ".ttf") || extension(name, ".otf") || extension(name, ".bin");
        }
        return extension(name, ".txt") || extension(name, ".epub") || extension(name, ".mobi")
                || extension(name, ".azw3") || extension(name, ".azw") || extension(name, ".prc")
                || extension(name, ".fb2") || extension(name, ".fb2.zip");
    }

    private static void validate(Content content) throws ProtocolException {
        if (content == null || content.source == null || content.length == 0) {
            throw new ProtocolException("内容为空");
        }
        int limit = content.kind == KIND_TEXT_UTF8 ? MAX_TEXT_BYTES
                : content.kind == KIND_BOOK ? MAX_BOOK_BYTES
                : content.kind == KIND_FONT ? MAX_FONT_BYTES : MAX_IMAGE_BYTES;
        if (content.length > limit) throw new ProtocolException("文件超过大小限制");
        if (content.kind == KIND_IMAGE_MONO
                && (content.width <= 0 || content.width > 480 || content.height <= 0
                    || content.height > 800
                    || content.length != (content.width * content.height + 7) / 8)) {
            throw new ProtocolException("图片尺寸与数据长度不符");
        }
        if (content.kind == KIND_IMAGE_FILE
                && (content.width <= 0 || content.width > 480
                    || content.height <= 0 || content.height > 800)) {
            throw new ProtocolException("图片尺寸超过限制");
        }
        if ((content.kind == KIND_TEXT_UTF8 || content.kind == KIND_BOOK || content.kind == KIND_FONT)
                && (content.width != 0 || content.height != 0)) {
            throw new ProtocolException("文件尺寸字段无效");
        }
        if (!validName(content.kind, content.fileName)) {
            throw new ProtocolException("文件名或格式不支持");
        }
    }

    private static final class GuidedTransfer {
        final Content content;
        final int chunk;
        final int initialOffset;
        final int initialSequence;
        final TransferMetrics metrics;
        int confirmedOffset;
        int frontierOffset;
        int frontierSequence;
        int nextOffset;
        int nextSequence;
        int lastOffset;
        int lastSequence;
        int lastLength;
        boolean lastRetry;
        int unanswered;
        int stalled;
        boolean useStatus;

        GuidedTransfer(Content content, byte[] begin, int chunk, TransferMetrics metrics)
                throws ProtocolException {
            this.content = content;
            this.chunk = chunk;
            this.metrics = metrics;
            initialOffset = (int) u32(begin, 4);
            initialSequence = (int) u32(begin, 8);
            if (initialOffset < 0 || initialOffset > content.length || initialSequence < 0) {
                throw new ProtocolException("设备返回无效的续传位置");
            }
            confirmedOffset = frontierOffset = nextOffset = initialOffset;
            frontierSequence = nextSequence = initialSequence;
            metrics.baseOffset = initialOffset;
        }

        byte[] writeFrame() throws IOException {
            if (nextOffset < 0 || nextOffset >= content.length) {
                throw new ProtocolException("设备请求的分片超出文件范围");
            }
            int length = Math.min(chunk, content.length - nextOffset);
            if (nextOffset > frontierOffset
                    || nextOffset < frontierOffset && nextOffset + length > frontierOffset) {
                throw new ProtocolException("设备请求的分片位置不连续");
            }
            if (nextOffset == frontierOffset) {
                if (nextSequence != frontierSequence) {
                    throw new ProtocolException("设备请求的序号不连续");
                }
                frontierOffset += length;
                ++frontierSequence;
                metrics.recordChunk();
                lastRetry = false;
            } else {
                ++metrics.requestedRetries;
                lastRetry = true;
            }
            byte[] frame = new byte[18 + length];
            frame[0] = (byte) CMD_WRITE;
            put32(frame, 1, nextSequence);
            put32(frame, 5, nextOffset);
            frame[9] = (byte) length;
            content.read(nextOffset, frame, 10, length);
            put64(frame, 10 + length, content.id);
            lastOffset = nextOffset;
            lastSequence = nextSequence;
            lastLength = length;
            return frame;
        }

        byte[] statusFrame() {
            ++metrics.statusProbes;
            byte[] request = new byte[9];
            request[0] = (byte) CMD_STATUS;
            put64(request, 1, content.id);
            return request;
        }

        void accept(int offset, int sequence, boolean retryOrStatus) throws IOException {
            if (!validNext(offset, sequence)) {
                throw new ProtocolException("设备返回无效的下一分片");
            }
            unanswered = 0;
            if (offset > confirmedOffset) {
                confirmedOffset = offset;
                stalled = 0;
                metrics.recordConfirmed(offset);
            } else if (retryOrStatus) {
                if (++stalled >= MAX_STALLED_CHUNKS) {
                    throw new IOException("同一缺片多次未推进");
                }
            } else {
                stalled = 0;
            }
            nextOffset = offset;
            nextSequence = sequence;
            useStatus = false;
        }

        void timeout() throws IOException {
            ++metrics.timeouts;
            if (++unanswered >= MAX_UNANSWERED_FRAMES) {
                throw new IOException("连续多帧无有效响应");
            }
            int candidateOffset = lastOffset + lastLength;
            int candidateSequence = lastSequence + 1;
            boolean windowFull = frontierOffset - confirmedOffset >= chunk * PENDING_CHUNKS;
            if (useStatus || candidateOffset >= content.length
                    || candidateOffset >= frontierOffset && windowFull) {
                useStatus = true;
            } else {
                nextOffset = candidateOffset;
                nextSequence = candidateSequence;
            }
        }

        private boolean validNext(int offset, int sequence) {
            if (offset < confirmedOffset || offset > frontierOffset || offset > content.length
                    || sequence < initialSequence || sequence > frontierSequence) return false;
            long delta = (long) offset - initialOffset;
            if (delta < 0 || delta % chunk != 0 && offset != content.length) return false;
            long expected = initialSequence + (delta + chunk - 1) / chunk;
            return sequence == expected;
        }
    }

    private static void checkGuidedStatus(int status) throws ProtocolException {
        if (status == CANCELLED) throw new DeviceCancelledException();
        if (status == 0 || status == BUSY || status == 4) return;
        if (status == 8) throw new ProtocolException("设备保存失败，原有内容已保留");
        if (status == 6) throw new ProtocolException("设备内容校验失败");
        throw new ProtocolException("设备拒绝请求，状态码 " + status);
    }

    private static byte[] buildBegin(Content content, int command) {
        byte[] name = content.fileName == null ? new byte[0]
                : content.fileName.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] begin = new byte[25 + name.length];
        begin[0] = (byte) command;
        begin[1] = (byte) VERSION;
        begin[2] = (byte) content.kind;
        put32(begin, 3, content.length);
        put32(begin, 7, content.crc);
        put16(begin, 11, content.width);
        put16(begin, 13, content.height);
        put64(begin, 15, content.id);
        begin[23] = (byte) name.length;
        begin[24] = (byte) content.options;
        System.arraycopy(name, 0, begin, 25, name.length);
        return begin;
    }

    static byte[] buildBleBegin(Content content, byte[] token) throws IOException {
        if (token == null || token.length != 16) throw new IOException("BLE 会话令牌无效");
        byte[] begin = buildBegin(content, 0x01);
        byte[] result = java.util.Arrays.copyOf(begin, begin.length + token.length);
        System.arraycopy(token, 0, result, 25, token.length);
        System.arraycopy(begin, 25, result, 41, begin.length - 25);
        return result;
    }

    static BleInfo bleBootstrap(Channel nfc, Content content, Trace trace) throws IOException {
        return bleBootstrap(nfc, content, trace, 15000);
    }

    static BleInfo bleBootstrap(Channel nfc, Content content, Trace trace, long timeoutMs) throws IOException {
        validate(content);
        TransferMetrics metrics = new TransferMetrics();
        Exchange exchange = (frame, limitMs) -> {
            nfc.setTimeout(limitMs);
            return nfc.transceive(frame);
        };
        byte[] hello = transceive(exchange, new byte[] {(byte) CMD_HELLO}, metrics);
        if (hello == null || hello.length < 4 || (hello[0] & 0xff) != RSP_HELLO
                || (hello[1] & 0xff) != VERSION) {
            throw new ProtocolException("设备应答格式或协议版本错误");
        }
        if (hello.length < 5 || (hello[4] & FEATURE_BLE) == 0) {
            throw new BleUnavailableException("设备不支持 BLE 传输");
        }
        byte[] request = buildBegin(content, CMD_BLE_BEGIN);
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            try {
                // 静默启动会使当前 Tag 失效。I/O 失败交给外层按 UID 重新发现。
                long remaining = Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                byte[] reply = exchange.transceive(request, (int) Math.min(COMMAND_TIMEOUT_MS, remaining));
                if (reply == null || reply.length < 2 || (reply[0] & 0xff) != RSP_BLE_BEGIN) {
                    throw new IOException("BLE 引导应答格式错误");
                }
                final int status = reply[1] & 0xff;
                if (status == CANCELLED) throw new DeviceCancelledException();
                if (status == STORAGE_BUSY) throw new ProtocolException("请先退出 U 盘或结束网页写入");
                if (status == BUSY) {
                    trace(trace, "BLE_BEGIN 等待设备启动");
                    long wait = Math.min(TimeUnit.MILLISECONDS.toNanos(150), deadline - System.nanoTime());
                    if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
                    continue;
                }
                if (status == 5 || status == 8) throw new BleUnavailableException("设备 BLE 服务不可用");
                if (status != 0) throw new ProtocolException("设备拒绝 BLE 引导，状态码 " + status);
                if (reply.length != 33 || u64(reply, 25) != content.id) {
                    throw new IOException("BLE 引导信息或上传 ID 不匹配");
                }
                BleInfo info = new BleInfo();
                info.address = String.format(Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                        reply[2], reply[3], reply[4], reply[5], reply[6], reply[7]);
                info.addressType = reply[8] & 0xff;
                info.token = java.util.Arrays.copyOfRange(reply, 9, 25);
                info.id = content.id;
                trace(trace, "BLE 引导成功 address=" + info.address + " type=" + info.addressType);
                return info;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("BLE 连接已取消");
            }
        }
        throw new BleUnavailableException("BLE 引导超时");
    }

    static void send(Channel nfc, Content content, java.util.function.BooleanSupplier cancelled,
                     Trace trace, Runnable confirmed,
                     Progress progress) throws IOException {
        final int maxFrameBytes = nfc.getMaxTransceiveLength();
        SessionLog.d("NFC 手机单帧上限 bytes=" + maxFrameBytes);
        sendFrames((frame, timeoutMs) -> {
            if (cancelled.getAsBoolean()) {
                byte[] abort = new byte[9];
                abort[0] = (byte) CMD_ABORT;
                put64(abort, 1, content.id);
                try {
                    nfc.setTimeout(500);
                    trace(trace, formatReply(CMD_ABORT, nfc.transceive(abort)));
                } catch (IOException error) {
                    SessionLog.e("NFC 中止未确认", error);
                }
                throw new java.util.concurrent.CancellationException();
            }
            nfc.setTimeout(timeoutMs);
            return nfc.transceive(frame);
        }, content, trace, confirmed, progress, maxFrameBytes);
    }

    static void sendFrames(Exchange exchange, Content content, Trace trace, Runnable confirmed,
                           Progress progress) throws IOException {
        sendFrames(exchange, content, trace, confirmed, progress, Integer.MAX_VALUE);
    }

    static void sendFrames(Exchange exchange, Content content, Trace trace, Runnable confirmed,
                           Progress progress, int maxFrameBytes) throws IOException {
        TransferMetrics metrics = new TransferMetrics();
        boolean completed = false;
        try {
            sendFramesInternal(exchange, content, trace, confirmed, progress, maxFrameBytes, metrics);
            completed = true;
        } finally {
            metrics.log(completed, trace);
        }
    }

    private static void sendFramesInternal(Exchange exchange, Content content, Trace trace,
                                           Runnable confirmed, Progress progress, int maxFrameBytes,
                                           TransferMetrics metrics) throws IOException {
        validate(content);
        trace(trace, "TX HELLO");
        byte[] hello = transceive(exchange, new byte[] {(byte) CMD_HELLO}, metrics);
        StringBuilder rawHello = new StringBuilder("RX HELLO raw=");
        if (hello == null) rawHello.append("null");
        else for (byte value : hello) rawHello.append(String.format("%02X", value));
        trace(trace, rawHello.toString());
        if (hello == null || hello.length < 4 || (hello[0] & 0xff) != RSP_HELLO) {
            throw new IOException("设备应答格式错误");
        }
        if ((hello[1] & 0xff) != VERSION) {
            throw new ProtocolException("协议版本不匹配，请配套更新设备固件和应用");
        }
        final int deviceChunk = u16(hello, 2);
        int chunk = Math.min(MAX_CHUNK, Math.min(deviceChunk, maxFrameBytes - FRAME_OVERHEAD_BYTES));
        trace(trace, "分片协商 deviceChunk=" + deviceChunk + " frameCap=" + maxFrameBytes
                + " chunk=" + chunk);
        if (chunk <= 0) throw new ProtocolException("设备分片长度无效");
        metrics.startChunk(chunk);
        if (confirmed != null) confirmed.run();

        byte[] begin = buildBegin(content, CMD_BEGIN);
        trace(trace, "TX BEGIN kind=" + content.kind + " bytes=" + content.length
                + " crc=0x" + Long.toHexString(content.crc) + " name=" + content.fileName
                + " options=" + content.options);
        byte[] start = response(exchange, begin, RSP_BEGIN, true, trace, metrics);
        if (start.length < 12 || u16(start, 2) != chunk || u32(start, 4) > content.length) {
            throw new ProtocolException("设备返回无效的续传位置");
        }
        GuidedTransfer state = new GuidedTransfer(content, start, chunk, metrics);
        trace(trace, "续传起点 id=" + content.id + " offset=" + state.initialOffset
                + " sequence=" + state.initialSequence);
        if (progress != null) progress.update(state.initialOffset, content.length);
        while (state.confirmedOffset < content.length) {
            final boolean statusRequest = state.useStatus;
            final int sentSequence = state.nextSequence;
            final int sentOffset = state.nextOffset;
            byte[] request = statusRequest ? state.statusFrame() : state.writeFrame();
            byte[] reply;
            try {
                reply = transceive(exchange, request, metrics);
            } catch (LinkLostException error) {
                throw error;
            } catch (IOException error) {
                state.timeout();
                continue;
            }
            final int nextOffset;
            final int nextSequence;
            if (statusRequest) {
                if (reply == null || reply.length < 10 || (reply[0] & 0xff) != RSP_STATUS) {
                    state.timeout();
                    continue;
                }
                nextOffset = (int) u32(reply, 2);
                nextSequence = (int) u32(reply, 6);
            } else {
                if (reply == null || reply.length < 14 || (reply[0] & 0xff) != RSP_WRITE
                        || u32(reply, 2) != sentSequence) {
                    state.timeout();
                    continue;
                }
                nextOffset = (int) u32(reply, 6);
                nextSequence = (int) u32(reply, 10);
            }
            checkGuidedStatus(reply[1] & 0xff);
            final int previous = state.confirmedOffset;
            state.accept(nextOffset, nextSequence, statusRequest || state.lastRetry);
            if (progress != null && state.confirmedOffset != previous) {
                progress.update(state.confirmedOffset, content.length);
            }
            if (statusRequest) {
                trace(trace, "RX STATUS next=" + nextOffset + "/" + nextSequence);
            } else if ((nextSequence & 127) == 0 || nextOffset != sentOffset + state.lastLength
                    || nextOffset == content.length) {
                trace(trace, "RX WRITE seq=" + sentSequence + " next=" + nextOffset
                        + "/" + nextSequence + " status=" + (reply[1] & 0xff));
            }
        }
        trace(trace, "TX COMMIT chunks=" + state.frontierSequence);
        byte[] commit = new byte[9];
        commit[0] = (byte) CMD_COMMIT;
        put64(commit, 1, content.id);
        response(exchange, commit, RSP_COMMIT, true, trace, COMMIT_BUSY_TIMEOUT_MS, metrics);
        if (progress != null) progress.update(content.length, content.length);
        trace(trace, "RX COMMIT OK");
    }

    private static void trace(Trace trace, String message) {
        if (trace != null) trace.log(message);
    }
}
