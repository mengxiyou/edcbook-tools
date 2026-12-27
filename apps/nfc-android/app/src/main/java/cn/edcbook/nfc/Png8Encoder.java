package cn.edcbook.nfc;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

final class Png8Encoder {
    interface GraySource {
        void readRow(int y, byte[] row);
    }

    interface ToneMapper {
        int map(int gray, int x, int y);
    }

    private Png8Encoder() {}

    static byte[] encode(int width, int height, GraySource source, ToneMapper mapper) throws IOException {
        if (width <= 0 || height <= 0 || source == null || mapper == null) {
            throw new IllegalArgumentException("PNG 尺寸或像素源无效");
        }
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        DataOutputStream png = new DataOutputStream(encoded);
        png.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
        ByteArrayOutputStream headerBytes = new ByteArrayOutputStream();
        DataOutputStream header = new DataOutputStream(headerBytes);
        header.writeInt(width);
        header.writeInt(height);
        header.write(new byte[] {8, 3, 0, 0, 0});
        chunk(png, "IHDR", headerBytes.toByteArray());
        byte[] palette = new byte[16 * 3];
        for (int i = 0; i < 16; ++i) {
            palette[i * 3] = palette[i * 3 + 1] = palette[i * 3 + 2] = (byte) (i * 17);
        }
        chunk(png, "PLTE", palette);

        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        DeflaterOutputStream zlib = new DeflaterOutputStream(compressed,
                new Deflater(Deflater.BEST_COMPRESSION), 16384);
        try {
            byte[] gray = new byte[width];
            byte[] indexed = new byte[width];
            for (int y = 0; y < height; ++y) {
                source.readRow(y, gray);
                for (int x = 0; x < width; ++x) {
                    int level = mapper.map(gray[x] & 0xff, x, y);
                    if (level < 0 || level > 15) throw new IOException("灰阶映射无效");
                    indexed[x] = (byte) level;
                }
                zlib.write(0);
                zlib.write(indexed);
            }
            zlib.finish();
        } finally {
            zlib.close();
        }
        chunk(png, "IDAT", compressed.toByteArray());
        chunk(png, "IEND", new byte[0]);
        return encoded.toByteArray();
    }

    private static void chunk(DataOutputStream png, String type, byte[] data) throws IOException {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        png.writeInt(data.length);
        png.write(name);
        png.write(data);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        png.writeInt((int) crc.getValue());
    }
}
