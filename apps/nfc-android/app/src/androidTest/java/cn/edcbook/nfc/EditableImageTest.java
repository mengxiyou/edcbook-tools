package cn.edcbook.nfc;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.test.InstrumentationTestCase;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class EditableImageTest extends InstrumentationTestCase {
    private static final String[] PATTERN = {"##...", "...#.", "#...#"};
    private File file;
    private ContentResolver resolver;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        file = File.createTempFile("nfc-image", ".img", getInstrumentation().getTargetContext().getCacheDir());
        resolver = getInstrumentation().getTargetContext().getContentResolver();
    }

    @Override
    protected void tearDown() throws Exception {
        file.delete();
        super.tearDown();
    }

    private void write(Bitmap bitmap, Bitmap.CompressFormat format) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(format, 100, out));
        }
    }

    private EditableImage open() throws Exception {
        return EditableImage.open(resolver, Uri.fromFile(file));
    }

    private static byte[] writeAck(byte[] frame) {
        byte[] reply = new byte[14];
        reply[0] = (byte) NfcContentProtocol.RSP_WRITE;
        NfcContentProtocol.put32(reply, 2, NfcContentProtocol.u32(frame, 1));
        NfcContentProtocol.put32(reply, 6, NfcContentProtocol.u32(frame, 5) + (frame[9] & 0xff));
        NfcContentProtocol.put32(reply, 10, NfcContentProtocol.u32(frame, 1) + 1);
        return reply;
    }

    private static void assertScaledRows(Bitmap image, String... rows) {
        assertEquals(NfcContentProtocol.MAX_IMAGE_WIDTH, image.getWidth());
        assertEquals(NfcContentProtocol.MAX_IMAGE_HEIGHT, image.getHeight());
        for (int y = 0; y < rows.length; y++) {
            for (int x = 0; x < rows[y].length(); x++) {
                int screenX = (2 * x + 1) * image.getWidth() / (2 * rows[y].length());
                int screenY = (2 * y + 1) * image.getHeight() / (2 * rows.length);
                // 放大时双线性采样的横纵权重各有 1/16 精度，单点可能混入相邻色。
                int pixel = image.getPixel(screenX, screenY);
                int expected = rows[y].charAt(x) == '#' ? 0 : 255;
                assertEquals(255, Color.alpha(pixel));
                assertEquals(Color.red(pixel), Color.green(pixel));
                assertEquals(Color.red(pixel), Color.blue(pixel));
                assertTrue("像素 " + x + "," + y + " gray=" + Color.red(pixel),
                        Math.abs(Color.red(pixel) - expected) <= 31);
            }
        }
    }

    private static void assertPng8(byte[] data) {
        assertEquals(8, data[24]);
        assertEquals(3, data[25]);
        assertEquals(48, ((data[33] & 0xff) << 24) | ((data[34] & 0xff) << 16)
                | ((data[35] & 0xff) << 8) | (data[36] & 0xff));
        assertEquals('P', data[37]);
        assertEquals('L', data[38]);
        assertEquals('T', data[39]);
        assertEquals('E', data[40]);
        for (int i = 0; i < 16; ++i) {
            for (int channel = 0; channel < 3; ++channel) {
                assertEquals(i * 17, data[41 + i * 3 + channel] & 0xff);
            }
        }
    }

    public void testSmallCropFromLargeOriginalAndWirePreview() throws Exception {
        Bitmap source = Bitmap.createBitmap(4096, 128, Bitmap.Config.ARGB_8888);
        Rect crop = new Rect(3771, 25, 3776, 28);
        source.eraseColor(Color.WHITE);
        for (int y = 0; y < PATTERN.length; y++) {
            for (int x = 0; x < crop.width(); x++) {
                if (PATTERN[y].charAt(x) == '#') source.setPixel(crop.left + x, crop.top + y, Color.BLACK);
            }
        }
        write(source, Bitmap.CompressFormat.PNG);
        EditableImage image = open();
        assertTrue(image.preview.getWidth() < source.getWidth());
        Bitmap result = image.render(resolver, crop, 0, false);
        assertScaledRows(result, PATTERN);
        byte[] data = EditableImage.pack(result);
        assertEquals(48000, data.length);
        assertScaledRows(EditableImage.unpack(data, 480, 800), PATTERN);
        Bitmap clockwise = image.render(resolver, crop, 1, false);
        assertScaledRows(clockwise, "#.#", "..#", "...", ".#.", "#..");
        assertScaledRows(image.render(resolver, crop, 3, false), "..#", ".#.", "...", "#..", "#.#");
        assertScaledRows(image.render(resolver, crop, 0, true), "...##", ".#...", "#...#");
        Bitmap mirrored = image.render(resolver, crop, 1, true);
        assertScaledRows(EditableImage.decode(EditableImage.encode(mirrored, EditableImage.MODE_SHARPEN)),
                "#.#", "#..", "...", ".#.", "..#");
    }

    public void testAlphaThresholdAndOutputLimits() throws Exception {
        Bitmap row = Bitmap.createBitmap(5, 1, Bitmap.Config.ARGB_8888);
        row.setPixels(new int[]{Color.TRANSPARENT, 0xff9f9f9f, 0xffa0a0a0, 0x80000000, 0x40000000},
                0, 5, 0, 0, 5, 1);
        assertEquals(0x50, EditableImage.pack(row)[0]);
        Bitmap source = Bitmap.createBitmap(1600, 960, Bitmap.Config.ARGB_8888);
        write(source, Bitmap.CompressFormat.PNG);
        EditableImage image = open();
        Bitmap portrait = image.render(resolver, image.bounds, 1, false);
        assertEquals(480, portrait.getWidth());
        assertEquals(800, portrait.getHeight());
        assertEquals(48000, EditableImage.pack(portrait).length);
        Bitmap landscape = image.render(resolver, image.bounds, 0, false);
        assertEquals(480, landscape.getWidth());
        assertEquals(800, landscape.getHeight());
    }

    public void testExifRotationsAndMirrors() throws Exception {
        int[] colors = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW};
        String[] corners = {"0123", "1032", "3210", "2301", "0213", "2031", "3120", "1302"};
        Bitmap photo = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(photo);
        Paint paint = new Paint();
        for (int i = 0; i < colors.length; i++) {
            paint.setColor(colors[i]);
            int x = (i % 2) * 48;
            int y = (i / 2) * 32;
            canvas.drawRect(x, y, x + 48, y + 32, paint);
        }
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        assertTrue(photo.compress(Bitmap.CompressFormat.JPEG, 100, encoded));
        byte[] jpeg = encoded.toByteArray();
        for (int tag = 1; tag <= 8; tag++) {
            // APP1 中仅含一个 TIFF SHORT 方向标签，不依赖受测系统的 EXIF 写入器。
            byte[] metadata = {(byte) 0xff, (byte) 0xe1, 0, 34, 'E', 'x', 'i', 'f', 0, 0,
                    'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
                    1, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) tag, 0, 0, 0, 0, 0, 0};
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(jpeg, 0, 2);
                out.write(metadata);
                out.write(jpeg, 2, jpeg.length - 2);
                if ((tag & 1) != 0) out.write(new byte[8192]); // 同时覆盖 Android 8 格式探测的长、短输入。
            }
            EditableImage image = open();
            Bitmap result = image.render(resolver, image.bounds, 0, false);
            Bitmap mirrored = image.render(resolver, image.bounds, 0, true);
            assertEquals(480, result.getWidth());
            assertEquals(800, result.getHeight());
            for (int i = 0; i < colors.length; i++) {
                int x = result.getWidth() * (1 + 2 * (i % 2)) / 4;
                int y = result.getHeight() * (1 + 2 * (i / 2)) / 4;
                int actual = result.getPixel(x, y);
                assertEquals(actual, mirrored.getPixel(result.getWidth() - 1 - x, y));
                int expected = colors[corners[tag - 1].charAt(i) - '0'];
                assertTrue("EXIF " + tag + " 角 " + i + " 预期 " + Integer.toHexString(expected)
                                + " 实际 " + Integer.toHexString(actual),
                        Math.abs(Color.red(expected) - Color.red(actual)) < 8
                                && Math.abs(Color.green(expected) - Color.green(actual)) < 8
                                && Math.abs(Color.blue(expected) - Color.blue(actual)) < 8);
            }
            mirrored.recycle();
            result.recycle();
        }
    }

    public void testSharpenExpandsBlackAndWhiteAndKeepsSixteenLevels() throws Exception {
        // 两端重复一格，去掉 0.5% 离群值后仍能逐个验证 0～255 的映射。
        Bitmap source = Bitmap.createBitmap(258, 1, Bitmap.Config.ARGB_8888);
        source.setPixel(0, 0, Color.BLACK);
        source.setPixel(257, 0, Color.WHITE);
        for (int i = 0; i < 256; ++i) source.setPixel(i + 1, 0, Color.rgb(i, i, i));
        byte[] encoded = EditableImage.encode(source, EditableImage.MODE_SHARPEN);
        assertPng8(encoded);
        Bitmap output = EditableImage.decode(encoded);
        int levels = 0;
        int previous = 0;
        for (int i = 0; i < 256; ++i) {
            int pixel = output.getPixel(i + 1, 0);
            int gray = Color.red(pixel);
            assertEquals(gray, Color.green(pixel));
            assertEquals(gray, Color.blue(pixel));
            assertEquals(0, gray % 17);
            assertEquals(i <= 23, gray == 0);
            assertEquals(i >= 232, gray == 255);
            assertEquals(255 - gray, Color.red(output.getPixel(256 - i, 0)));
            assertTrue(gray >= previous);
            previous = gray;
            levels |= 1 << (gray / 17);
        }
        assertEquals(0xffff, levels);
        output.recycle();
        source.recycle();
    }

    public void testAdaptiveContrastExpandsNarrowRangeDespiteIsolatedExtremes() throws Exception {
        // 每档占满一个 4×4 抖动单元。两个孤立的黑白点不应阻止 100～140 拉满。
        Bitmap source = Bitmap.createBitmap(41 * 4, 4, Bitmap.Config.ARGB_8888);
        for (int x = 0; x < source.getWidth(); ++x) {
            int gray = 100 + x / 4;
            for (int y = 0; y < 4; ++y) source.setPixel(x, y, Color.rgb(gray, gray, gray));
        }
        source.setPixel(0, 0, Color.BLACK);
        source.setPixel(1, 0, Color.WHITE);
        for (int mode : new int[]{EditableImage.MODE_SHARPEN, EditableImage.MODE_BALANCED}) {
            byte[] encoded = EditableImage.encode(source, mode);
            assertPng8(encoded);
            Bitmap output = EditableImage.decode(encoded);
            assertEquals(Color.BLACK, output.getPixel(2, 0));
            assertEquals(Color.WHITE, output.getPixel(160, 0));
            assertEquals(mode == EditableImage.MODE_SHARPEN ? 51 : 68, Color.red(output.getPixel(40, 0)));
            int levels = 0;
            for (int y = 0; y < 4; ++y) {
                for (int x = 0; x < output.getWidth(); ++x) {
                    int gray = Color.red(output.getPixel(x, y));
                    assertEquals(0, gray % 17);
                    levels |= 1 << (gray / 17);
                }
            }
            assertEquals(0xffff, levels);
            output.recycle();
        }
        source.recycle();
    }

    public void testAdaptiveContrastProtectsFlatTonesAndUsesWhiteBackground() throws Exception {
        Bitmap source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        for (int mode : new int[]{EditableImage.MODE_SHARPEN, EditableImage.MODE_BALANCED}) {
            source.eraseColor(Color.rgb(119, 119, 119));
            source.setPixel(0, 0, Color.rgb(120, 120, 120));
            Bitmap output = EditableImage.decode(EditableImage.encode(source, mode));
            for (int y = 0; y < 4; ++y) {
                for (int x = 0; x < 4; ++x) {
                    int gray = Color.red(output.getPixel(x, y));
                    assertTrue(gray == 119 || gray == 136);
                }
            }
            output.recycle();

            // 透明黑在白底上为白，剩余的 119 应成为黑点。
            source.setPixel(0, 0, Color.TRANSPARENT);
            output = EditableImage.decode(EditableImage.encode(source, mode));
            assertEquals(Color.WHITE, output.getPixel(0, 0));
            assertEquals(Color.BLACK, output.getPixel(1, 0));
            output.recycle();
        }
        source.recycle();
    }

    public void testBalancedQuantizesToSixtyFourBeforeDithering() throws Exception {
        Bitmap source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.rgb(100, 100, 100));
        byte[] encoded = EditableImage.encode(source, EditableImage.MODE_BALANCED);
        assertPng8(encoded);
        Bitmap output = EditableImage.decode(encoded);
        int high = 0;
        for (int y = 0; y < 4; ++y) {
            for (int x = 0; x < 4; ++x) {
                int pixel = output.getPixel(x, y);
                assertEquals(Color.red(pixel), Color.green(pixel));
                assertEquals(Color.red(pixel), Color.blue(pixel));
                if (Color.red(pixel) == 119) ++high;
                else assertEquals(102, Color.red(pixel));
            }
        }
        assertEquals(4, high);
        output.recycle();
        source.eraseColor(Color.rgb(140, 140, 140));
        output = EditableImage.decode(EditableImage.encode(source, EditableImage.MODE_BALANCED));
        high = 0;
        for (int y = 0; y < 4; ++y) {
            for (int x = 0; x < 4; ++x) {
                int pixel = output.getPixel(x, y);
                if (Color.red(pixel) == 153) ++high;
                else assertEquals(136, Color.red(pixel));
            }
        }
        assertEquals(12, high);
        output.recycle();
        source.recycle();
    }

    public void testOriginalModePreservesRgbAndAlpha() throws Exception {
        Bitmap source = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        source.setPixel(0, 0, Color.RED);
        source.setPixel(1, 0, Color.GREEN);
        source.setPixel(0, 1, Color.BLUE);
        source.setPixel(1, 1, Color.argb(128, 11, 22, 33));
        byte[] encoded = EditableImage.encode(source, EditableImage.MODE_ORIGINAL);
        assertFalse(encoded[25] == 3);
        Bitmap output = EditableImage.decode(encoded);
        assertEquals(Color.RED, output.getPixel(0, 0));
        assertEquals(Color.GREEN, output.getPixel(1, 0));
        assertEquals(Color.BLUE, output.getPixel(0, 1));
        int translucent = output.getPixel(1, 1);
        assertEquals(128, Color.alpha(translucent));
        // Android 位图内部预乘 alpha，以实际送入 PNG 编码器的像素为准。
        assertEquals(source.getPixel(1, 1), translucent);
        output.recycle();
        source.recycle();
        boolean rejected = false;
        try {
            EditableImage.encode(source, 99);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        assertTrue(rejected);
    }

    public void testLargeChunkNegotiationAndRateMetrics() throws Exception {
        byte[] data = new byte[200];
        for (int i = 0; i < data.length; ++i) data[i] = (byte) i;
        NfcContentProtocol.Content content = new NfcContentProtocol.Content(
                NfcContentProtocol.KIND_TEXT_UTF8, 0, 0, data, null, 0, 77);
        List<byte[]> writes = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        NfcContentProtocol.sendFrames((frame, timeoutMs) -> {
            final int command = frame[0] & 0xff;
            if (command == NfcContentProtocol.CMD_HELLO) {
                return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                        NfcContentProtocol.VERSION, 96, 0};
            }
            if (command == NfcContentProtocol.CMD_BEGIN) {
                byte[] reply = new byte[12];
                reply[0] = (byte) NfcContentProtocol.RSP_BEGIN;
                NfcContentProtocol.put16(reply, 2, 96);
                return reply;
            }
            if (command == NfcContentProtocol.CMD_WRITE) {
                writes.add(frame.clone());
                byte[] reply = writeAck(frame);
                reply[0] = (byte) NfcContentProtocol.RSP_WRITE;
                NfcContentProtocol.put32(reply, 2, NfcContentProtocol.u32(frame, 1));
                return reply;
            }
            assertEquals(NfcContentProtocol.CMD_COMMIT, command);
            return new byte[] {(byte) NfcContentProtocol.RSP_COMMIT, 0};
        }, content, logs::add, null, null, 116);
        assertEquals(3, writes.size());
        assertEquals(96, writes.get(0)[9] & 0xff);
        assertEquals(96, writes.get(1)[9] & 0xff);
        assertEquals(8, writes.get(2)[9] & 0xff);
        assertEquals(114, writes.get(0).length);
        assertEquals(26, writes.get(2).length);
        String metrics = logs.get(logs.size() - 1);
        assertTrue(metrics.contains("NFC 速率 完成 bytes=200 chunks=3 chunkBytes=96"));
        assertTrue(metrics.contains("ioCalls=6 ioRetries=0"));
        assertTrue(metrics.contains("avgMs="));
        assertTrue(metrics.contains("maxMs="));
        assertTrue(metrics.contains("p95Ms="));
        assertTrue(metrics.contains("slow20="));
        assertTrue(metrics.contains("slow50="));
        assertTrue(logs.get(2).contains("分片协商 deviceChunk=96 frameCap=116 chunk=96"));
    }

    public void testPhoneFrameCapLimitsChunk() throws Exception {
        NfcContentProtocol.Content content = new NfcContentProtocol.Content(
                NfcContentProtocol.KIND_TEXT_UTF8, 0, 0, new byte[100], null, 0, 78);
        List<byte[]> writes = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        NfcContentProtocol.sendFrames((frame, timeoutMs) -> {
            final int command = frame[0] & 0xff;
            if (command == NfcContentProtocol.CMD_HELLO) {
                return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                        NfcContentProtocol.VERSION, 96, 0};
            }
            if (command == NfcContentProtocol.CMD_BEGIN) {
                byte[] reply = new byte[12];
                reply[0] = (byte) NfcContentProtocol.RSP_BEGIN;
                NfcContentProtocol.put16(reply, 2, 48);
                return reply;
            }
            if (command == NfcContentProtocol.CMD_WRITE) {
                writes.add(frame.clone());
                byte[] reply = writeAck(frame);
                reply[0] = (byte) NfcContentProtocol.RSP_WRITE;
                NfcContentProtocol.put32(reply, 2, NfcContentProtocol.u32(frame, 1));
                return reply;
            }
            return new byte[] {(byte) NfcContentProtocol.RSP_COMMIT, 0};
        }, content, logs::add, null, null, 68);
        assertEquals(3, writes.size());
        assertEquals(48, writes.get(0)[9] & 0xff);
        assertEquals(48, writes.get(1)[9] & 0xff);
        assertEquals(4, writes.get(2)[9] & 0xff);
        assertTrue(logs.get(2).contains("chunk=48"));
    }

    public void testWriteAdvancesAndStopsAfterFourFailures() throws Exception {
        NfcContentProtocol.Content content = new NfcContentProtocol.Content(
                NfcContentProtocol.KIND_TEXT_UTF8, 0, 0, new byte[512], null, 0, 77);
        List<byte[]> writes = new ArrayList<>();
        List<Integer> timeouts = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        boolean failed = false;
        try {
            NfcContentProtocol.sendFrames((frame, timeoutMs) -> {
                final int command = frame[0] & 0xff;
                if (command == NfcContentProtocol.CMD_HELLO) {
                    return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                            NfcContentProtocol.VERSION, 96, 0};
                }
                if (command == NfcContentProtocol.CMD_BEGIN) {
                    byte[] reply = new byte[12];
                    reply[0] = (byte) NfcContentProtocol.RSP_BEGIN;
                    NfcContentProtocol.put16(reply, 2, 96);
                    return reply;
                }
                if (command == NfcContentProtocol.CMD_WRITE) {
                    writes.add(frame.clone());
                    timeouts.add(timeoutMs);
                }
                throw new java.io.IOException("lost reply");
            }, content, logs::add, null, null);
        } catch (java.io.IOException expected) {
            failed = true;
        }
        assertTrue(failed);
        assertEquals(4, writes.size());
        for (int i = 0; i < writes.size(); ++i) {
            assertEquals(i * 96, (int) NfcContentProtocol.u32(writes.get(i), 5));
        }
        assertEquals(java.util.Arrays.asList(100, 100, 100, 100), timeouts);
        assertTrue(logs.get(logs.size() - 1).contains("ioTimeouts=4"));
    }

    public void testTouchCropRotationMoveAndReset() throws Throwable {
        write(Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.PNG);
        EditableImage image = open();
        runTestOnUiThread(() -> {
            ImageCropView view = new ImageCropView(getInstrumentation().getTargetContext());
            int inset = Math.round(16 * view.getResources().getDisplayMetrics().density);
            view.layout(0, 0, 600 + 2 * inset, 600 + 2 * inset);
            view.setImage(image, null, 0, false, false);
            swipe(view, inset, inset + 100, inset + 120, inset + 160);
            assertEquals(new Rect(120, 60, 600, 400), view.selection());
            view.rotateClockwise();
            assertEquals(new Rect(120, 60, 600, 400), view.selection());
            swipe(view, inset + 300, inset + 360, inset + 340, inset + 310);
            assertEquals(new Rect(70, 20, 550, 360), view.selection());
            view.flipHorizontal();
            assertEquals(new Rect(70, 20, 550, 360), view.selection());
            view.reset();
            assertFalse(view.flipped());
            assertFalse(view.screenRatio());
            assertEquals(image.bounds, view.selection());

            view.setScreenRatio(true);
            assertTrue(view.screenRatio());
            assertEquals(new Rect(180, 0, 420, 400), view.selection());
            swipe(view, inset + 418, inset + 498, inset + 408, inset + 458);
            Rect locked = view.selection();
            assertEquals(0.6f, locked.width() / (float) locked.height(), 0.01f);
            assertTrue(locked.width() < 240);
            assertEquals(360, locked.height());
            view.flipHorizontal();
            assertEquals(locked, view.selection());
            view.flipHorizontal();
            assertEquals(locked, view.selection());

            view.setScreenRatio(false);
            assertFalse(view.screenRatio());
            assertEquals(locked, view.selection());
            swipe(view, inset + 418, inset + 280, inset + 468, inset + 280);
            Rect free = view.selection();
            assertEquals(locked.height(), free.height());
            assertEquals(locked.width() + 50, free.width());

            view.setScreenRatio(true);
            view.rotateClockwise();
            Rect rotated = view.selection();
            assertEquals(5f / 3f, rotated.width() / (float) rotated.height(), 0.01f);
            view.reset();
            assertEquals(0, view.turns());
            assertTrue(view.screenRatio());
            assertEquals(new Rect(180, 0, 420, 400), view.selection());
            view.setScreenRatio(false);
            view.setImage(image, locked, 0, false, true);
            assertTrue(view.screenRatio());
            assertEquals(0.6f, view.selection().width() / (float) view.selection().height(), 0.01f);
        });
    }

    public void testFlipThenRotateUsesScreenDirectionAndMirrorsDrag() throws Throwable {
        write(Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.PNG);
        EditableImage image = open();
        runTestOnUiThread(() -> {
            ImageCropView view = new ImageCropView(getInstrumentation().getTargetContext());
            int inset = Math.round(16 * view.getResources().getDisplayMetrics().density);
            view.layout(0, 0, 600 + 2 * inset, 600 + 2 * inset);
            view.setImage(image, null, 0, false, false);
            view.flipHorizontal();
            swipe(view, inset, inset + 100, inset + 120, inset + 160);
            Rect crop = new Rect(0, 60, 480, 400);
            assertEquals(crop, view.selection());
            view.rotateClockwise();
            assertTrue(view.flipped());
            assertEquals(3, view.turns());
            view.setImage(image, view.selection(), view.turns(), view.flipped(), false);
            view.rotateClockwise();
            view.rotateClockwise();
            view.rotateClockwise();
            assertEquals(0, view.turns());
            assertTrue(view.flipped());
            assertEquals(crop, view.selection());
            view.flipHorizontal();
            assertFalse(view.flipped());
            assertEquals(crop, view.selection());
        });
    }

    public void testUploadKindsAndNames() {
        assertTrue(NfcContentProtocol.validName(NfcContentProtocol.KIND_BOOK, "书.txt"));
        assertTrue(NfcContentProtocol.validName(NfcContentProtocol.KIND_BOOK, "a.fb2.zip"));
        assertTrue(NfcContentProtocol.validName(NfcContentProtocol.KIND_FONT, "a.TTF"));
        assertTrue(NfcContentProtocol.validName(NfcContentProtocol.KIND_IMAGE_FILE, "a.png"));
        assertFalse(NfcContentProtocol.validName(NfcContentProtocol.KIND_BOOK, "../a.txt"));
        assertFalse(NfcContentProtocol.validName(NfcContentProtocol.KIND_FONT, "a.txt"));
        assertFalse(NfcContentProtocol.validName(NfcContentProtocol.KIND_IMAGE_FILE, "a.jpg"));
        assertEquals("demo.png", UploadFiles.imageName("demo.jpg"));
        assertEquals("demo (1).png", UploadFiles.imageName("demo (1).jpg"));
        byte[] sequence = new byte[5];
        NfcContentProtocol.put32(sequence, 1, 70000);
        assertEquals(70000L, NfcContentProtocol.u32(sequence, 1));
    }

    private static TransferScreen screen(Activity activity) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        return (TransferScreen) content.getChildAt(0);
    }

    private static void assertWaiting(UploadActivity activity, String title) {
        // 测试机可能关闭 NFC，模拟器可能没有适配器；两者都应保留文件并提示实际状态。
        String expected = !activity.hasNfc() ? "不支持 NFC" : !activity.nfcEnabled() ? "NFC 已关闭" : title;
        assertEquals(expected, screen(activity).heading.getText().toString());
    }

    public void testHomeActionsAndCommitConfirmation() {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity activity = (MainActivity) getInstrumentation().startActivitySync(intent);
        getInstrumentation().runOnMainSync(() -> {
            TransferScreen root = screen(activity);
            assertEquals(LinearLayout.HORIZONTAL, root.actions.getOrientation());
            assertEquals(3, root.actions.getChildCount());
            String[] labels = {"上传图片", "上传书籍", "上传字体"};
            for (int i = 0; i < labels.length; ++i) {
                assertEquals(labels[i], root.actions.getChildAt(i).getContentDescription());
                assertTrue(root.actions.getChildAt(i).isClickable());
            }
            root.setProgress(3, 4, "蓝牙");
            assertEquals("正在上传 75%，3 B / 4 B", root.heading.getContentDescription());
            root.setProgress(1, 4, "NFC");
            assertEquals("正在上传 25%，1 B / 4 B", root.heading.getContentDescription());
            root.setProgress(4, 4, "NFC");
            assertEquals("正在保存", root.heading.getText().toString());
            assertEquals("正在保存 100%，4 B / 4 B", root.heading.getContentDescription());
            activity.finish();
        });
    }

    public void testTransferSurvivesUiModeUpdate() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field sending = UploadActivity.class.getDeclaredField("sending");
        Field channel = UploadActivity.class.getDeclaredField("channel");
        Field sent = UploadActivity.class.getDeclaredField("sent");
        Field total = UploadActivity.class.getDeclaredField("total");
        Field discovery = UploadActivity.class.getDeclaredField("discovery");
        for (Field field : new Field[] {sending, channel, sent, total, discovery}) field.setAccessible(true);
        AtomicBoolean running = (AtomicBoolean) sending.get(activity);
        TagDiscovery tags = (TagDiscovery) discovery.get(activity);
        getInstrumentation().runOnMainSync(() -> {
            try {
                TransferScreen before = screen(activity);
                long epoch = tags.epoch();
                running.set(true);
                channel.set(activity, "蓝牙");
                sent.setLong(activity, 4096);
                total.setLong(activity, 8192);
                Bundle snapshot = new Bundle();
                activity.onSaveInstanceState(snapshot);
                activity.onConfigurationChanged(activity.getResources().getConfiguration());
                assertNotSame(before, screen(activity));
                assertEquals("正在上传 50%，4 KB / 8 KB", screen(activity).heading.getContentDescription());
                assertTrue(tags.active(epoch));
                assertTrue(running.get());
                Bundle restored = new Bundle();
                activity.onSaveInstanceState(restored);
                assertEquals(snapshot.getLong("content_id"), restored.getLong("content_id"));
                assertEquals(4096L, restored.getLong("sent"));
            } catch (IllegalAccessException error) {
                throw new AssertionError(error);
            } finally {
                running.set(false);
                activity.finish();
            }
        });
    }

    public void testUploadPageWaitsForNfcAndCancels() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        assertNotNull(activity);
        Field cancel = UploadActivity.class.getDeclaredField("cancel");
        Field cancelled = UploadActivity.class.getDeclaredField("cancelled");
        cancel.setAccessible(true);
        cancelled.setAccessible(true);
        getInstrumentation().waitForIdleSync();
        assertWaiting(activity, "贴近 Mono");
        assertEquals("取消", ((Button) cancel.get(activity)).getText().toString());
        getInstrumentation().runOnMainSync(activity::onBackPressed);
        assertTrue(cancelled.getBoolean(activity));
        assertTrue(activity.isFinishing());
    }

    public void testCancelDuringUploadDoesNotScheduleResume() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field sending = UploadActivity.class.getDeclaredField("sending");
        Field cancelled = UploadActivity.class.getDeclaredField("cancelled");
        Field resume = UploadActivity.class.getDeclaredField("resumeUpload");
        sending.setAccessible(true);
        cancelled.setAccessible(true);
        resume.setAccessible(true);
        getInstrumentation().runOnMainSync(() -> {
            try {
                ((AtomicBoolean) sending.get(activity)).set(true);
                activity.onBackPressed();
                assertTrue(cancelled.getBoolean(activity));
                assertFalse(resume.getBoolean(activity));
                Bundle state = new Bundle();
                activity.onSaveInstanceState(state);
                assertFalse(state.getBoolean("resume_upload"));
            } catch (IllegalAccessException error) {
                throw new AssertionError(error);
            }
        });
    }

    public void testConnectionBudgetBoundsHandshakeAndSeparatesDataFailures() {
        assertEquals(1000, NfcContentProtocol.HELLO_TIMEOUT_MS);
        ConnectionBudget budget = new ConnectionBudget();
        for (int i = 0; i < 12; ++i) {
            assertFalse(budget.failed(false, true, 0));
            assertFalse(budget.failed(true, true, 0));
        }
        for (int i = 0; i < ConnectionBudget.MAX_STALLED_ATTEMPTS - 1; ++i) {
            assertFalse(budget.failed(false, true, 0));
        }
        assertTrue(budget.failed(false, true, 0));

        ConnectionBudget handshake = new ConnectionBudget();
        handshake.startHandshake(1000);
        for (int i = 0; i < 20; ++i) {
            assertFalse(handshake.failed(false, false, 1000));
            assertEquals(0, handshake.stalledAttempts());
            assertEquals(i + 1, handshake.handshakeRetries());
        }
        assertFalse(handshake.handshakeExpired(30999, false));
        assertTrue(handshake.handshakeExpired(31000, false));
        assertFalse(handshake.handshakeExpired(31000, true));
        assertTrue(handshake.failed(false, false, 31000));
        assertEquals(0, handshake.stalledAttempts());

        ConnectionBudget isolated = new ConnectionBudget();
        isolated.startHandshake(0);
        assertFalse(isolated.failed(false, false, 0));
        assertFalse(isolated.failed(false, false, 0));
        assertFalse(isolated.failed(false, true, 0));
        assertEquals(1, isolated.stalledAttempts());
    }

    public void testReeditResetsCompletedUpload() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field finished = UploadActivity.class.getDeclaredField("finished");
        Field sent = UploadActivity.class.getDeclaredField("sent");
        Field total = UploadActivity.class.getDeclaredField("total");
        finished.setAccessible(true);
        sent.setAccessible(true);
        total.setAccessible(true);
        finished.setBoolean(activity, true);
        sent.setLong(activity, 42);
        total.setLong(activity, 42);
        Bitmap valid = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        valid.eraseColor(Color.WHITE);
        byte[] png = EditableImage.encode(valid, EditableImage.MODE_SHARPEN);
        valid.recycle();
        Bundle edit = new Bundle();
        edit.putBoolean(ImageEditorActivity.PRESENT, false);
        edit.putInt(ImageEditorActivity.MODE, EditableImage.MODE_BALANCED);
        Bundle saved = new Bundle();
        Bundle original = new Bundle();
        Intent result = new Intent().setData(Uri.fromFile(file))
                .putExtra(ImageEditorActivity.EDIT, edit)
                .putExtra("width", 1)
                .putExtra("height", 1)
                .putExtra("pixels", png);
        getInstrumentation().runOnMainSync(() -> {
            activity.onSaveInstanceState(original);
            activity.onActivityResult(1, Activity.RESULT_OK, result);
            activity.onSaveInstanceState(saved);
        });
        assertFalse(saved.getBoolean("present", true));
        assertEquals(EditableImage.MODE_BALANCED, saved.getBundle(ImageEditorActivity.EDIT).getInt(ImageEditorActivity.MODE));
        assertTrue(original.getLong("content_id") != saved.getLong("content_id"));
        getInstrumentation().waitForIdleSync();
        assertFalse(finished.getBoolean(activity));
        assertEquals(0, sent.getLong(activity));
        assertEquals(0, total.getLong(activity));
        assertWaiting(activity, "贴近 Mono");
        getInstrumentation().runOnMainSync(activity::finish);
    }

    public void testWriteUsesDeviceRequestedOffset() throws Exception {
        NfcContentProtocol.Content content = new NfcContentProtocol.Content(
                NfcContentProtocol.KIND_TEXT_UTF8, 0, 0, new byte[300], null, 0, 77);
        List<byte[]> writes = new ArrayList<>();
        List<Long> offsets = new ArrayList<>();
        int[] writeCalls = {0};
        int[] confirmations = {0};
        NfcContentProtocol.sendFrames((frame, timeoutMs) -> {
            final int command = frame[0] & 0xff;
            final int expectedTimeout = command == NfcContentProtocol.CMD_HELLO
                    ? NfcContentProtocol.HELLO_TIMEOUT_MS : command == NfcContentProtocol.CMD_WRITE
                    ? NfcContentProtocol.WRITE_TIMEOUT_MS : NfcContentProtocol.COMMAND_TIMEOUT_MS;
            assertEquals(expectedTimeout, timeoutMs);
            if (command == NfcContentProtocol.CMD_HELLO) {
                return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                        NfcContentProtocol.VERSION, 96, 0};
            }
            if (command == NfcContentProtocol.CMD_BEGIN) {
                byte[] reply = new byte[12];
                reply[0] = (byte) NfcContentProtocol.RSP_BEGIN;
                NfcContentProtocol.put16(reply, 2, 96);
                return reply;
            }
            if (command == NfcContentProtocol.CMD_WRITE) {
                writes.add(frame.clone());
                final int call = ++writeCalls[0];
                if (call == 1) throw new java.io.IOException("lost reply");
                byte[] reply = writeAck(frame);
                if (call == 2) {
                    NfcContentProtocol.put32(reply, 6, 0);
                    NfcContentProtocol.put32(reply, 10, 0);
                } else if (call == 3) {
                    NfcContentProtocol.put32(reply, 6, 192);
                    NfcContentProtocol.put32(reply, 10, 2);
                }
                return reply;
            }
            assertEquals(NfcContentProtocol.CMD_COMMIT, command);
            return new byte[] {(byte) NfcContentProtocol.RSP_COMMIT, 0};
        }, content, null, () -> ++confirmations[0], (offset, total) -> {
            assertEquals(300L, total);
            offsets.add(offset);
        });
        // 300 字节分为 96、96、96、12 四片，另有一次 0 偏移的补发。
        assertEquals(5, writes.size());
        assertTrue(Arrays.equals(writes.get(0), writes.get(2)));
        assertEquals(96L, NfcContentProtocol.u32(writes.get(1), 5));
        assertEquals(192L, NfcContentProtocol.u32(writes.get(3), 5));
        assertEquals(288L, NfcContentProtocol.u32(writes.get(4), 5));
        assertEquals(12, writes.get(4)[9] & 0xff);
        assertEquals(Arrays.asList(0L, 192L, 288L, 300L, 300L), offsets);
        assertEquals(1, confirmations[0]);
    }

    public void testHandshakeRetriesStayConnectingUntilTransfer() throws Throwable {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field sending = UploadActivity.class.getDeclaredField("sending");
        Field resume = UploadActivity.class.getDeclaredField("resumeUpload");
        Field discovery = UploadActivity.class.getDeclaredField("discovery");
        Field caption = TransferScreen.class.getDeclaredField("caption");
        for (Field field : new Field[] {sending, resume, discovery, caption}) field.setAccessible(true);
        Method retry = UploadActivity.class.getDeclaredMethod("showReconnecting", long.class);
        Method connect = UploadActivity.class.getDeclaredMethod("connected", long.class, String.class);
        Method progress = UploadActivity.class.getDeclaredMethod("showProgress", long.class, long.class, long.class);
        for (Method method : new Method[] {retry, connect, progress}) method.setAccessible(true);
        AtomicBoolean running = (AtomicBoolean) sending.get(activity);
        runTestOnUiThread(() -> {
            try {
                NfcForegroundTest.attach(activity, NfcRadio.Power.ON);
                long session = ((TagDiscovery) discovery.get(activity)).epoch();
                running.set(true);
                activity.onNfcChanged();
                TransferScreen root = screen(activity);
                TextView detail = (TextView) caption.get(root);
                assertEquals("正在连接", root.heading.getText().toString());
                retry.invoke(activity, session);
                assertEquals("正在连接", root.heading.getText().toString());
                assertEquals("请保持贴近 Mono", detail.getText().toString());
                resume.setBoolean(activity, true);
                activity.onNfcChanged();
                assertEquals("正在连接", root.heading.getText().toString());
                resume.setBoolean(activity, false);
                connect.invoke(activity, session, "NFC");
                retry.invoke(activity, session);
                assertEquals("正在连接", root.heading.getText().toString());
                connect.invoke(activity, session, "蓝牙");
                progress.invoke(activity, session, 4096L, 8192L);
                assertEquals("正在上传 50%，4 KB / 8 KB", root.heading.getContentDescription());
                assertEquals("蓝牙传输，保持在附近即可，无需紧贴", detail.getText().toString());
                Field signalField = TransferScreen.class.getDeclaredField("signal");
                signalField.setAccessible(true);
                SignalView signal = (SignalView) signalField.get(root);
                Field sizeField = SignalView.class.getDeclaredField("transferSize");
                sizeField.setAccessible(true);
                assertEquals("4 KB / 8 KB", sizeField.get(signal));
                connect.invoke(activity, session, "NFC");
                progress.invoke(activity, session, 513L, 1024L);
                assertEquals("NFC 传输，请始终贴紧 Mono", detail.getText().toString());
                assertEquals("513 B / 1 KB", sizeField.get(signal));
                progress.invoke(activity, session, 1024L, 1024L);
                assertEquals("正在保存", root.heading.getText().toString());
                assertEquals("1 KB / 1 KB", sizeField.get(signal));
                retry.invoke(activity, session);
                assertEquals("等待重连", root.heading.getText().toString());
                assertEquals("重新贴近 Mono 即可继续", detail.getText().toString());
                Method stopped = UploadActivity.class.getDeclaredMethod("showDeviceCancellation", long.class);
                Method restart = UploadActivity.class.getDeclaredMethod("retry");
                Field contentId = UploadActivity.class.getDeclaredField("contentId");
                Field sent = UploadActivity.class.getDeclaredField("sent");
                stopped.setAccessible(true);
                restart.setAccessible(true);
                contentId.setAccessible(true);
                sent.setAccessible(true);
                long originalId = contentId.getLong(activity);
                stopped.invoke(activity, session);
                assertEquals("Mono 已取消上传", root.heading.getText().toString());
                assertFalse(resume.getBoolean(activity));
                assertFalse(((TagDiscovery) discovery.get(activity)).active(session));
                running.set(false);
                restart.invoke(activity);
                assertTrue(contentId.getLong(activity) != originalId);
                assertEquals(0L, sent.getLong(activity));
                assertFalse(resume.getBoolean(activity));
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            } finally {
                running.set(false);
                activity.finish();
            }
        });
    }

    public void testInterruptedUploadRestoresSessionAndWaitsForResume() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field sending = UploadActivity.class.getDeclaredField("sending");
        Field resume = UploadActivity.class.getDeclaredField("resumeUpload");
        Field contentId = UploadActivity.class.getDeclaredField("contentId");
        Field total = UploadActivity.class.getDeclaredField("total");
        total.setAccessible(true);
        sending.setAccessible(true);
        resume.setAccessible(true);
        contentId.setAccessible(true);
        getInstrumentation().runOnMainSync(() -> {
            try {
                final long id = contentId.getLong(activity);
                ((AtomicBoolean) sending.get(activity)).set(true);
                total.setLong(activity, 8192);
                Bundle state = new Bundle();
                activity.onSaveInstanceState(state);
                assertEquals(id, state.getLong("content_id"));
                assertTrue(state.getBoolean("resume_upload"));
                activity.onPause();
                assertTrue(resume.getBoolean(activity));
                ((AtomicBoolean) sending.get(activity)).set(false);
                activity.onResume();
                assertEquals(id, contentId.getLong(activity));
                assertWaiting(activity, "等待重连");
                assertTrue((activity.getWindow().getAttributes().flags
                        & WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
                resume.setBoolean(activity, false);
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                activity.finish();
            } catch (IllegalAccessException error) {
                throw new AssertionError(error);
            }
        });
        getInstrumentation().waitForIdleSync();
    }

    public void testUploadResumeRequiresFreshDiscovery() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), UploadActivity.class)
                .setData(Uri.fromFile(file))
                .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        UploadActivity activity = (UploadActivity) getInstrumentation().startActivitySync(intent);
        Field cancel = UploadActivity.class.getDeclaredField("cancel");
        cancel.setAccessible(true);
        getInstrumentation().runOnMainSync(() -> {
            try {
                activity.onPause();
                activity.onResume();
                assertWaiting(activity, "贴近 Mono");
                assertTrue(((Button) cancel.get(activity)).isEnabled());
                activity.finish();
            } catch (IllegalAccessException error) {
                throw new AssertionError(error);
            }
        });
        getInstrumentation().waitForIdleSync();
    }

    public void testBookStreamsAndResumesFromDeviceOffset() throws Exception {
        File book = new File(getInstrumentation().getTargetContext().getCacheDir(), "stream-book.txt");
        byte[] expected = new byte[128 * 1024 + 17];
        for (int i = 0; i < expected.length; ++i) expected[i] = (byte) (i * 31 + 7);
        try (FileOutputStream output = new FileOutputStream(book)) {
            output.write(expected);
        }
        NfcContentProtocol.Content content = UploadFiles.open(
                getInstrumentation().getTargetContext().getContentResolver(), Uri.fromFile(book),
                NfcContentProtocol.KIND_BOOK, 91);
        try {
            assertTrue(content.streaming);
            assertEquals(expected.length, content.length);
            byte[] probe = new byte[37];
            content.read(113, probe, 0, probe.length);
            for (int i = 0; i < probe.length; ++i) assertEquals(expected[113 + i], probe[i]);
            byte[] backwards = new byte[11];
            content.read(7, backwards, 0, backwards.length);
            for (int i = 0; i < backwards.length; ++i) assertEquals(expected[7 + i], backwards[i]);

            final int resumeOffset = 12345;
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            received.write(expected, 0, resumeOffset);
            NfcContentProtocol.sendFrames((frame, timeoutMs) -> {
                final int command = frame[0] & 0xff;
            final int expectedTimeout = command == NfcContentProtocol.CMD_HELLO
                    ? NfcContentProtocol.HELLO_TIMEOUT_MS : command == NfcContentProtocol.CMD_WRITE
                    ? NfcContentProtocol.WRITE_TIMEOUT_MS : NfcContentProtocol.COMMAND_TIMEOUT_MS;
            assertEquals(expectedTimeout, timeoutMs);
                if (command == NfcContentProtocol.CMD_HELLO) {
                    return new byte[] {(byte) NfcContentProtocol.RSP_HELLO,
                            NfcContentProtocol.VERSION, 24, 0};
                }
                if (command == NfcContentProtocol.CMD_BEGIN) {
                    assertEquals(expected.length, NfcContentProtocol.u32(frame, 3));
                    byte[] reply = new byte[12];
                    reply[0] = (byte) NfcContentProtocol.RSP_BEGIN;
                    NfcContentProtocol.put16(reply, 2, 24);
                    NfcContentProtocol.put32(reply, 4, resumeOffset);
                    NfcContentProtocol.put32(reply, 8, 77);
                    return reply;
                }
                if (command == NfcContentProtocol.CMD_WRITE) {
                    final int offset = (int) NfcContentProtocol.u32(frame, 5);
                    final int length = frame[9] & 0xff;
                    assertEquals(received.size(), offset);
                    received.write(frame, 10, length);
                    byte[] reply = writeAck(frame);
                    reply[0] = (byte) NfcContentProtocol.RSP_WRITE;
                    NfcContentProtocol.put32(reply, 2, NfcContentProtocol.u32(frame, 1));
                    return reply;
                }
                assertEquals(NfcContentProtocol.CMD_COMMIT, command);
                assertEquals(expected.length, received.size());
                return new byte[] {(byte) NfcContentProtocol.RSP_COMMIT, 0};
            }, content, null, null, null);
            assertTrue(Arrays.equals(expected, received.toByteArray()));
        } finally {
            content.close();
            assertTrue(book.delete());
        }
    }

    public void testSessionLogCapturesAndExports() throws Exception {
        SessionLog.init(getInstrumentation().getTargetContext());
        final String marker = "session-log-test-" + System.nanoTime();
        SessionLog.d(marker);
        assertTrue(SessionLog.snapshot().contains(marker));
        File exported = new File(getInstrumentation().getTargetContext().getCacheDir(), "session-log-test.txt");
        SessionLog.export(getInstrumentation().getTargetContext(), Uri.fromFile(exported));
        assertTrue(exported.isFile() && exported.length() > marker.length());
        assertTrue(exported.delete());
    }

    private static void swipe(ImageCropView view, float x1, float y1, float x2, float y2) {
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x1, y1, 0);
        MotionEvent up = MotionEvent.obtain(0, 100, MotionEvent.ACTION_UP, x2, y2, 0);
        assertTrue(view.onTouchEvent(down));
        assertTrue(view.onTouchEvent(up));
        down.recycle();
        up.recycle();
    }
}
