package cn.edc.flash;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import org.json.*;
import java.util.*;
import java.io.IOException;

/** Displays M5Burner's own challenge and returns the user's image-space coordinates. */
final class CaptchaView extends View {
    interface Answer { void send(JSONArray points); }
    private final Bitmap bitmap;
    private final int logicalWidth, logicalHeight, required;
    private final List<Point> points = new ArrayList<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Answer answer;
    private final Rect bounds = new Rect();

    CaptchaView(Context context, JSONObject challenge, Answer answer) throws JSONException, IOException {
        super(context);
        this.answer = answer;
        logicalWidth = challenge.getInt("width");
        logicalHeight = challenge.getInt("height");
        required = challenge.getInt("targetCount");
        String data = challenge.getString("captchaImage");
        byte[] raw = Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1));
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, size);
        FirmwareImage.require(size.outWidth > 0 && size.outHeight > 0
                && size.outWidth <= 4096 && size.outHeight <= 4096, "验证图片格式无效");
        bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length);
        FirmwareImage.require(bitmap != null && logicalWidth > 0 && logicalHeight > 0, "验证图片未能解码");
        setClickable(true);
        setContentDescription(challenge.optString("instruction"));
    }
    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, Math.round(width * (float) bitmap.getHeight() / bitmap.getWidth()));
    }
    @Override protected void onDraw(Canvas c) {
        paint.setColor(Color.WHITE);
        bounds.set(0, 0, getWidth(), getHeight());
        c.drawBitmap(bitmap, null, bounds, paint);
        float radius = 12 * getResources().getDisplayMetrics().density;
        int index = 0;
        for (Point p : points) {
            float x = p.x * (float) getWidth() / logicalWidth, y = p.y * (float) getHeight() / logicalHeight;
            paint.setColor(Color.WHITE);
            c.drawCircle(x, y, radius * 1.13f, paint);
            paint.setColor(getContext().getColor(R.color.brand));
            c.drawCircle(x, y, radius, paint);
            paint.setTextSize(radius * 1.2f);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setColor(Color.WHITE);
            c.drawText(String.valueOf(++index), x, y - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && points.size() < required
                && e.getX() >= 0 && e.getY() >= 0 && e.getX() <= getWidth() && e.getY() <= getHeight()) {
            performClick();
            points.add(new Point(Math.round(e.getX() / getWidth() * logicalWidth),
                    Math.round(e.getY() / getHeight() * logicalHeight)));
            invalidate();
            if (points.size() == required) {
                JSONArray values = new JSONArray();
                try {
                    for (Point p : points) values.put(new JSONObject().put("x", p.x).put("y", p.y));
                } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
                answer.send(values);
            }
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
