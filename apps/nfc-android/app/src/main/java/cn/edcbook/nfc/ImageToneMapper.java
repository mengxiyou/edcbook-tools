package cn.edcbook.nfc;

final class ImageToneMapper {
    private static final int SHARPEN_INSET = 16;
    private static final int[] BAYER = {
        -30, 2, -22, 10,
        18, -14, 26, -6,
        -18, 14, -26, 6,
        30, -2, 22, -10,
    };

    private ImageToneMapper() {}

    // 按裁剪成图的亮度分布定黑白点，避免零星的极暗、极亮像素占满动态范围。
    static int[] contrastLut(int[] histogram) {
        int pixels = 0;
        for (int count : histogram) pixels += count;
        int trim = pixels / 200; // 每端最多裁去 0.5%。
        int low = 0;
        int high = 255;
        int dark = 0;
        int light = 0;
        while (low < high && dark + histogram[low] <= trim) dark += histogram[low++];
        while (high > low && light + histogram[high] <= trim) light += histogram[high--];

        int[] lut = new int[256];
        int span = high - low;
        for (int gray = 0; gray < lut.length; ++gray) {
            // 不足一个输出灰阶的变化可能只是纯色区域的噪声，保留原亮度。
            if (span < 17) lut[gray] = gray;
            else if (gray <= low) lut[gray] = 0;
            else if (gray >= high) lut[gray] = 255;
            else lut[gray] = ((gray - low) * 255 + span / 2) / span;
        }
        return lut;
    }

    static int sharpen(int gray) {
        // 拉伸后对称收紧黑白点，0～23 归黑、232～255 归白，中间仍保留 14 档灰。
        int span = 255 - 2 * SHARPEN_INSET;
        int value = Math.max(0, Math.min(span, gray - SHARPEN_INSET));
        return (value * 15 + span / 2) / span;
    }

    static int balanced(int gray, int x, int y) {
        int value6 = (gray * 63 + 127) / 255;
        int level = value6 >> 2;
        int remainder = value6 & 3;
        if (remainder * 16 > BAYER[(y & 3) * 4 + (x & 3)] + 30) ++level;
        return Math.min(15, level);
    }
}
