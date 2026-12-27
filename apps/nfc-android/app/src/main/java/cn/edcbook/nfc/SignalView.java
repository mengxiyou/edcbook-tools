package cn.edcbook.nfc;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.LinearInterpolator;

import static cn.edcbook.nfc.Ui.alpha;

/** 信号图标只呈现状态，偏移和提交结果始终由协议层提供。 */
final class SignalView extends View {
    enum State { READY, NEAR, OFF, WAIT, CONNECTING, TRANSFER, SAVING, DONE, ERROR }

    private final Ui ui;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mark = new Path();
    private final ValueAnimator spin = ValueAnimator.ofFloat(0, 360);
    private State state;
    private Shader halo;
    private Shader face;
    private int accent;
    private int progress;
    private float angle;
    private String percent = "0%";
    private String transferSize = "";

    SignalView(Ui ui) {
        super(ui.activity);
        this.ui = ui;
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        spin.setInterpolator(new LinearInterpolator());
        spin.setDuration(1800);
        spin.setRepeatCount(ValueAnimator.INFINITE);
        spin.addUpdateListener(animation -> {
            angle = (float) animation.getAnimatedValue();
            invalidate();
        });
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setState(State.READY);
    }

    void setState(State next) {
        if (state == next) return;
        state = next;
        int top, bottom;
        switch (state) {
            case NEAR:
            case DONE:
                accent = ui.light ? 0xff12b999 : 0xff39e8bc;
                top = 0xff25d1ae;
                bottom = 0xff00967e;
                break;
            case OFF:
                accent = ui.light ? 0xffe29a3c : 0xffffb855;
                top = 0xfff6b651;
                bottom = 0xffd4711a;
                break;
            case ERROR:
                accent = ui.light ? 0xffeb5762 : 0xffff8290;
                top = 0xfffb7c79;
                bottom = 0xffd64160;
                break;
            default:
                accent = ui.light ? 0xff4a81ff : 0xff639cff;
                top = 0xff559dff;
                bottom = 0xff3452e6;
                break;
        }
        halo = new RadialGradient(0, 4, 147, new int[]{
                alpha(accent, 110), alpha(accent, ui.light ? 62 : 56),
                alpha(accent, ui.light ? 18 : 16), alpha(accent, 0)},
                new float[]{0f, .43f, .73f, 1f}, Shader.TileMode.CLAMP);
        face = new LinearGradient(-32, -58, 28, 57, top, bottom, Shader.TileMode.CLAMP);
        updateSpin();
        invalidate();
    }

    void setProgress(long offset, long length, String size) {
        int value = length > 0 ? (int) Math.min(1000, Math.max(0, offset) * 1000 / length) : 0;
        if (value == progress && size.equals(transferSize)) return;
        transferSize = size;
        progress = value;
        percent = (progress / 10) + "%";
        invalidate();
    }

    private void updateSpin() {
        boolean active = (state == State.CONNECTING || state == State.SAVING)
                && isAttachedToWindow() && isShown() && getWindowVisibility() == VISIBLE
                && ValueAnimator.areAnimatorsEnabled();
        if (active && !spin.isStarted()) spin.start();
        if (!active && spin.isStarted()) spin.cancel();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateSpin();
    }

    @Override protected void onDetachedFromWindow() {
        spin.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateSpin();
    }

    private void orbitDot(Canvas canvas, float x, float y, float r) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(accent, 28));
        canvas.drawCircle(x, y, r + 3.2f, paint);
        paint.setColor(alpha(accent, 185));
        canvas.drawCircle(x, y, r, paint);
    }

    @Override protected void onDraw(Canvas canvas) {
        float scale = Math.min(getWidth(), getHeight()) / 300f;
        canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        paint.setShader(halo);
        canvas.drawCircle(0, 4, 147, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.9f);
        paint.setColor(alpha(accent, 38));
        canvas.drawCircle(0, 0, 131, paint);
        paint.setColor(alpha(accent, 66));
        canvas.drawCircle(0, 0, 106, paint);
        paint.setColor(alpha(accent, 95));
        canvas.drawCircle(0, 0, 82, paint);
        orbitDot(canvas, -101, -33, 2.9f);
        orbitDot(canvas, 85, -65, 2.2f);
        orbitDot(canvas, 108, 74, 2.6f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(alpha(accent, 27));
        canvas.drawCircle(0, 0, 72, paint);
        // Shader 仍会乘以画笔的 alpha，外圈的半透明度不能带入圆盘。
        paint.setAlpha(255);
        paint.setShader(face);
        canvas.drawCircle(0, 0, 63, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.3f);
        paint.setColor(0x55ffffff);
        canvas.drawCircle(0, 0, 62.3f, paint);
        if (state == State.TRANSFER || state == State.CONNECTING || state == State.SAVING) {
            paint.setStrokeWidth(6.5f);
            paint.setColor(alpha(accent, 46));
            canvas.drawCircle(0, 0, 82, paint);
            paint.setColor(ui.blue);
            boolean moving = state != State.TRANSFER;
            canvas.drawArc(-82, -82, 82, 82, moving ? angle - 90 : -90,
                    moving ? 78 : progress * .36f, false, paint);
        }
        paint.setColor(0xffffffff);
        paint.setStrokeWidth(4);
        switch (state) {
            case SAVING:
            case TRANSFER:
                paint.setTextSize(progress >= 1000 ? 31 : 35);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawText(percent, 0, -9 - (paint.ascent() + paint.descent()) / 2, paint);
                paint.setTextSize(12f);
                float width = paint.measureText(transferSize);
                if (width > 106f) paint.setTextSize(12f * 106f / width);
                paint.setColor(0xeaffffff);
                canvas.drawText(transferSize, 0, 20 - (paint.ascent() + paint.descent()) / 2, paint);
                break;
            case DONE:
                paint.setStrokeWidth(5.5f);
                mark.rewind();
                mark.moveTo(-23, 1);
                mark.lineTo(-7, 17);
                mark.lineTo(24, -16);
                canvas.drawPath(mark, paint);
                break;
            case ERROR:
                canvas.drawLine(0, -21, 0, 4, paint);
                canvas.drawCircle(0, 18, 1.1f, paint);
                break;
            default:
                drawReader(canvas);
        }
        canvas.restore();
    }

    private void drawReader(Canvas canvas) {
        paint.setStrokeWidth(3.7f);
        canvas.drawRoundRect(-25, -25, 10, 26, 6, 6, paint);
        canvas.drawLine(-12, 18, -3, 18, paint);
        if (state == State.OFF) {
            canvas.drawLine(18, -6, 31, 7, paint);
            canvas.drawLine(31, -6, 18, 7, paint);
        } else {
            for (int radius = 12; radius <= 30; radius += 9) {
                canvas.drawArc(9 - radius, -radius, 9 + radius, radius, -36, 72, false, paint);
            }
        }
    }
}
