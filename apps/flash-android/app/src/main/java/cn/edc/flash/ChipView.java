package cn.edc.flash;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** A front-facing chip. Data pulses move in from both sides during transfer. */
public final class ChipView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable bolt;
    private final int accent, base, traceColor, background;
    private final Path[] traces = {
            trace(-130, -64, -113, -64, -85, -36, -66, -36),
            trace(-166, -37, -131, -37, -112, -18, -66, -18),
            trace(-145, 0, -66, 0),
            trace(-166, 37, -131, 37, -112, 18, -66, 18),
            trace(-130, 64, -113, 64, -85, 36, -66, 36)
    };
    private final PathMeasure[] distances = new PathMeasure[traces.length];
    private final float[] point = new float[2];
    private final ValueAnimator flow = ValueAnimator.ofFloat(0, 1);
    private boolean active, visible;

    public ChipView(Context context, AttributeSet attrs) {
        super(context, attrs);
        accent = context.getColor(R.color.accent);
        base = context.getColor(R.color.chip_base);
        traceColor = context.getColor(R.color.trace);
        background = context.getColor(R.color.background);
        bolt = context.getDrawable(R.drawable.ic_flash).mutate();
        bolt.setBounds(-27, -27, 27, 27);
        bolt.setTint(background);
        paint.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < traces.length; i++) distances[i] = new PathMeasure(traces[i], false);
        flow.setDuration(1500);
        flow.setRepeatCount(ValueAnimator.INFINITE);
        flow.setInterpolator(new LinearInterpolator());
        flow.addUpdateListener(animation -> invalidate());
    }

    void setActive(boolean active) {
        this.active = active;
        updateFlow();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        this.visible = visible;
        updateFlow();
    }

    private void updateFlow() {
        boolean run = active && visible && ValueAnimator.areAnimatorsEnabled();
        if (run != flow.isStarted()) {
            if (run) flow.start();
            else { flow.cancel(); invalidate(); }
        }
    }

    private static Path trace(float... xy) {
        Path path = new Path();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        return path;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth() / 390f, getHeight() / 198f);
        scale = Math.min(scale, 1.2f * getResources().getDisplayMetrics().density);
        canvas.save();
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        canvas.scale(scale, scale);
        canvas.save();
        drawTraces(canvas);
        canvas.scale(-1, 1);
        drawTraces(canvas);
        canvas.restore();

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(accent);
        for (int side = 0; side < 4; side++) {
            for (int x = -36; x <= 36; x += 18) {
                canvas.drawRoundRect(x - 3, -70, x + 3, -53, 3, 3, paint);
            }
            canvas.rotate(90);
        }
        paint.setColor(base);
        canvas.drawRoundRect(-55, -55, 55, 55, 17, 17, paint);
        paint.setColor(accent);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(4);
        canvas.drawRoundRect(-55, -55, 55, 55, 17, 17, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(-40, -40, 40, 40, 10, 10, paint);
        bolt.draw(canvas);
        canvas.restore();
    }

    private void drawTraces(Canvas canvas) {
        for (int i = 0; i < traces.length; i++) {
            PathMeasure measure = distances[i];
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2);
            paint.setColor(traceColor);
            canvas.drawPath(traces[i], paint);
            measure.getPosTan(0, point, null);
            if (i % 2 == 0) canvas.drawCircle(point[0], point[1], 4, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(i % 2 == 0 ? background : traceColor);
            canvas.drawCircle(point[0], point[1], 3, paint);
            if (flow.isStarted()) {
                float t = (flow.getAnimatedFraction() + i * .37f) % 1;
                measure.getPosTan(t * measure.getLength(), point, null);
                paint.setColor(accent);
                canvas.drawCircle(point[0], point[1], 3.5f, paint);
            }
        }
    }
}
