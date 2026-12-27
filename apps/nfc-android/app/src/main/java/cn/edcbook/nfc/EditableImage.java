package cn.edcbook.nfc;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

final class EditableImage {
    private static final int PREVIEW_MAX_EDGE = 2048;
    static final int MODE_SHARPEN = 0;
    static final int MODE_BALANCED = 1;
    static final int MODE_ORIGINAL = 2;

    final Bitmap preview;
    final Rect bounds;
    private final Uri uri;
    private final int orientation;

    private EditableImage(Uri uri, Bitmap preview, Rect bounds, int orientation) {
        this.uri = uri;
        this.preview = preview;
        this.bounds = bounds;
        this.orientation = orientation;
    }

    static EditableImage open(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream in = stream(resolver, uri)) {
            BitmapFactory.decodeStream(in, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法识别图片格式");
        Rect bounds = new Rect(0, 0, options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while ((long) PREVIEW_MAX_EDGE * options.inSampleSize < Math.max(bounds.width(), bounds.height())) {
            options.inSampleSize *= 2;
        }
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream in = stream(resolver, uri)) {
            orientation = readOrientation(in);
        } catch (IOException ignored) {
            // BitmapFactory 也能读取没有 EXIF 元数据的图片。
        }
        try (InputStream in = stream(resolver, uri)) {
            Bitmap preview = BitmapFactory.decodeStream(in, null, options);
            if (preview == null) throw new IOException("无法解码图片");
            return new EditableImage(uri, preview, bounds, orientation);
        }
    }

    private static InputStream stream(ContentResolver resolver, Uri uri) throws IOException {
        InputStream in = resolver.openInputStream(uri);
        if (in == null) throw new IOException("无法打开原图");
        return in;
    }

    private static int readOrientation(InputStream in) throws IOException {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1) {
            // Android 8 的 EXIF 格式探测要求一次读满 5000 字节，小 JPEG 只在读取元数据时补零。
            byte[] signature = new byte[5000];
            DataInputStream header = new DataInputStream(new BufferedInputStream(in));
            header.mark(signature.length);
            try {
                header.readFully(signature);
                header.reset();
                in = header;
            } catch (EOFException shortFile) {
                in = new ByteArrayInputStream(signature);
            }
        }
        return new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
    }

    // 裁剪框始终使用原文件的像素坐标。EXIF、旋转和翻转共用同一套显示与输出映射。
    private Matrix orientation(int turns, boolean flipped) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(90); matrix.postScale(1, -1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(270); break;
        }
        matrix.postRotate(turns * 90);
        if (flipped) matrix.postScale(-1, 1);
        return matrix;
    }

    Matrix fit(Rect area, int turns, boolean flipped, RectF destination, Matrix.ScaleToFit mode) {
        Matrix matrix = orientation(turns, flipped);
        RectF oriented = new RectF(area);
        matrix.mapRect(oriented);
        Matrix fit = new Matrix();
        fit.setRectToRect(oriented, destination, mode);
        matrix.postConcat(fit);
        return matrix;
    }

    Bitmap render(ContentResolver resolver, Rect area, int turns, boolean flipped) throws IOException {
        RectF oriented = new RectF(area);
        orientation(turns, flipped).mapRect(oriented);
        int width = NfcContentProtocol.MAX_IMAGE_WIDTH;
        int height = NfcContentProtocol.MAX_IMAGE_HEIGHT;
        float detailScale = Math.max(width / oriented.width(), height / oriented.height());
        Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output);
        canvas.concat(fit(area, turns, flipped, new RectF(0, 0, width, height), Matrix.ScaleToFit.FILL));
        Bitmap detail = null;
        if (detailScale > Math.min((float) preview.getWidth() / bounds.width(),
                (float) preview.getHeight() / bounds.height())) {
            // 小选区可能只占预览图几个像素。从原图按区解码，仍只分配接近输出尺寸的位图。
            try (InputStream in = stream(resolver, uri)) {
                BitmapRegionDecoder decoder;
                try {
                    decoder = BitmapRegionDecoder.newInstance(in, false);
                } catch (IOException unsupported) {
                    decoder = null; // 部分格式只支持整图解码，保留已读取的预览。
                }
                if (decoder != null) {
                    try {
                        if (decoder.getWidth() != bounds.width() || decoder.getHeight() != bounds.height()) {
                            throw new IOException("原图已更改，请重新选择");
                        }
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inSampleSize = 1;
                        while (options.inSampleSize * 2f * detailScale <= 1f) options.inSampleSize *= 2;
                        detail = decoder.decodeRegion(area, options);
                    } finally {
                        decoder.recycle();
                    }
                }
            }
        }
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        canvas.drawBitmap(detail != null ? detail : preview, null, detail != null ? area : bounds, paint);
        if (detail != null) detail.recycle();
        return output;
    }

    static byte[] encode(Bitmap bitmap, int mode) throws IOException {
        if (mode < MODE_SHARPEN || mode > MODE_ORIGINAL) {
            throw new IllegalArgumentException("未知图片模式");
        }
        if (mode == MODE_ORIGINAL) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw new IOException("无法生成 PNG 图片");
            }
            return output.toByteArray();
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width];
        Png8Encoder.GraySource source = (y, gray) -> {
            bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, y, bitmap.getWidth(), 1);
            for (int x = 0; x < pixels.length; ++x) {
                int pixel = pixels[x];
                int alpha = Color.alpha(pixel);
                int luminance = (Color.red(pixel) * 299 + Color.green(pixel) * 587
                        + Color.blue(pixel) * 114) / 1000;
                gray[x] = (byte) ((luminance * alpha + 255 * (255 - alpha)) / 255);
            }
        };
        // 两遍都按白底合成后的像素逐行读取，无需额外缓存整幅灰度图。
        int[] histogram = new int[256];
        byte[] row = new byte[width];
        for (int y = 0; y < height; ++y) {
            source.readRow(y, row);
            for (byte gray : row) ++histogram[gray & 0xff];
        }
        int[] lut = ImageToneMapper.contrastLut(histogram);
        return Png8Encoder.encode(width, height, source, (gray, x, y) -> mode == MODE_SHARPEN
                ? ImageToneMapper.sharpen(lut[gray]) : ImageToneMapper.balanced(lut[gray], x, y));
    }

    static Bitmap decode(byte[] data) throws IOException {
        if (data == null || data.length == 0) throw new IOException("图片数据为空");
        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (bitmap == null) throw new IOException("图片数据无效");
        return bitmap;
    }

    static byte[] pack(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        byte[] data = new byte[(width * height + 7) / 8];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            for (int x = 0; x < width; x++) {
                int pixel = row[x];
                int alpha = Color.alpha(pixel);
                int gray = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000;
                if ((gray * alpha + 255 * (255 - alpha)) / 255 < 160) {
                    int i = y * width + x;
                    data[i >>> 3] |= (byte) (0x80 >>> (i & 7));
                }
            }
        }
        return data;
    }

    static Bitmap unpack(byte[] data, int width, int height) {
        Bitmap preview = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = y * width + x;
                row[x] = (data[i >>> 3] & (0x80 >>> (i & 7))) == 0 ? Color.WHITE : Color.BLACK;
            }
            preview.setPixels(row, 0, width, 0, y, width, 1);
        }
        return preview;
    }
}
