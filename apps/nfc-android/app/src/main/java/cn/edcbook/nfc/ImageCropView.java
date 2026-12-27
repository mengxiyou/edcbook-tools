package cn.edcbook.nfc;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

final class ImageCropView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect selection = new Rect();
    private final RectF imageFrame = new RectF();
    private final RectF cropFrame = new RectF();
    private final RectF startFrame = new RectF();
    private final Matrix toView = new Matrix();
    private final Matrix toSource = new Matrix();
    private final float density;
    private EditableImage image;
    private int turns;
    private boolean flipped;
    private boolean screenRatio;
    private int horizontalEdge;
    private int verticalEdge;
    private int dragPointer = -1;
    private float downX;
    private float downY;

    ImageCropView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setContentDescription("图片裁剪区，可拖动边角或移动选区");
    }

    void setImage(EditableImage image, Rect saved, int turns, boolean flipped, boolean screenRatio) {
        this.image = image;
        this.turns = Math.floorMod(turns, 4);
        this.flipped = flipped;
        this.screenRatio = screenRatio;
        selection.set(saved != null && !saved.isEmpty() && image.bounds.contains(saved) ? saved : image.bounds);
        updateTransform(true);
    }

    Rect selection() { return new Rect(selection); }
    int turns() { return turns; }
    boolean flipped() { return flipped; }
    boolean screenRatio() { return screenRatio; }

    void setScreenRatio(boolean enabled) {
        screenRatio = enabled;
        if (enabled) fitSelectionToScreenRatio();
    }

    void rotateClockwise() {
        // 映射固定先旋转再左右翻转。翻转后反向累加，屏幕上仍是顺时针。
        turns = Math.floorMod(turns + (flipped ? -1 : 1), 4);
        updateTransform(true);
    }

    void flipHorizontal() {
        flipped = !flipped;
        updateTransform(false); // 镜像不改变宽高，保留原选区，避免重新取整。
    }

    void reset() {
        setImage(image, image.bounds, 0, false, screenRatio);
    }

    private void fitSelectionToScreenRatio() {
        if (imageFrame.isEmpty() || cropFrame.isEmpty()) return;
        float ratio = (float) NfcContentProtocol.MAX_IMAGE_WIDTH / NfcContentProtocol.MAX_IMAGE_HEIGHT;
        float width = cropFrame.width();
        float height = width / ratio;
        if (height < cropFrame.height()) {
            height = cropFrame.height();
            width = height * ratio;
        }
        float fit = Math.min(1f, Math.min(imageFrame.width() / width, imageFrame.height() / height));
        width *= fit;
        height *= fit;
        float minWidth = Math.min(24 * density, Math.min(imageFrame.width(), imageFrame.height() * ratio));
        if (width < minWidth) {
            width = minWidth;
            height = width / ratio;
        }
        float left = clamp(cropFrame.centerX() - width / 2, imageFrame.left, imageFrame.right - width);
        float top = clamp(cropFrame.centerY() - height / 2, imageFrame.top, imageFrame.bottom - height);
        applyFrame(new RectF(left, top, left + width, top + height));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        updateTransform(true);
    }

    private void updateTransform(boolean refitRatio) {
        float inset = 16 * density;
        if (image == null || getWidth() <= 2 * inset || getHeight() <= 2 * inset) return;
        RectF viewport = new RectF(inset, inset, getWidth() - inset, getHeight() - inset);
        toView.set(image.fit(image.bounds, turns, flipped, viewport, Matrix.ScaleToFit.CENTER));
        toView.invert(toSource);
        imageFrame.set(image.bounds);
        toView.mapRect(imageFrame);
        updateCropFrame();
        if (refitRatio && screenRatio) fitSelectionToScreenRatio();
    }

    private void updateCropFrame() {
        cropFrame.set(selection);
        toView.mapRect(cropFrame);
        invalidate();
    }

    private void applyFrame(RectF frame) {
        RectF raw = new RectF();
        toSource.mapRect(raw, frame);
        int left = Math.max(0, Math.min(image.bounds.right - 1, Math.round(raw.left)));
        int top = Math.max(0, Math.min(image.bounds.bottom - 1, Math.round(raw.top)));
        selection.set(left, top,
                Math.max(left + 1, Math.min(image.bounds.right, Math.round(raw.right))),
                Math.max(top + 1, Math.min(image.bounds.bottom, Math.round(raw.bottom))));
        updateCropFrame();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (image == null || imageFrame.isEmpty()) return;
        paint.setStyle(Paint.Style.FILL);
        canvas.save();
        canvas.concat(toView);
        paint.setColor(Color.WHITE);
        canvas.drawRect(image.bounds, paint);
        canvas.drawBitmap(image.preview, null, image.bounds, paint);
        canvas.restore();

        paint.setColor(0x99000000);
        canvas.drawRect(imageFrame.left, imageFrame.top, imageFrame.right, cropFrame.top, paint);
        canvas.drawRect(imageFrame.left, cropFrame.bottom, imageFrame.right, imageFrame.bottom, paint);
        canvas.drawRect(imageFrame.left, cropFrame.top, cropFrame.left, cropFrame.bottom, paint);
        canvas.drawRect(cropFrame.right, cropFrame.top, imageFrame.right, cropFrame.bottom, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x77000000);
        paint.setStrokeWidth(2 * density);
        canvas.drawRect(cropFrame, paint);
        paint.setColor(0xbfffffff);
        paint.setStrokeWidth(density);
        canvas.drawRect(cropFrame, paint);
        for (int i = 1; i <= 2; ++i) {
            float x = cropFrame.left + i * cropFrame.width() / 3f;
            float y = cropFrame.top + i * cropFrame.height() / 3f;
            paint.setColor(0x35000000);
            paint.setStrokeWidth(1.2f * density);
            canvas.drawLine(x, cropFrame.top, x, cropFrame.bottom, paint);
            canvas.drawLine(cropFrame.left, y, cropFrame.right, y, paint);
            paint.setColor(0x90ffffff);
            paint.setStrokeWidth(.6f * density);
            canvas.drawLine(x, cropFrame.top, x, cropFrame.bottom, paint);
            canvas.drawLine(cropFrame.left, y, cropFrame.right, y, paint);
        }
        float length = Math.min(15 * density, Math.min(cropFrame.width(), cropFrame.height()) / 3);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(getContext().getColor(R.color.primary));
        paint.setStrokeWidth(3.5f * density);
        for (int i = 0; i < 4; ++i) {
            boolean left = (i & 1) == 0;
            boolean top = (i & 2) == 0;
            float x = left ? cropFrame.left : cropFrame.right;
            float y = top ? cropFrame.top : cropFrame.bottom;
            canvas.drawLine(x, y, x + (left ? length : -length), y, paint);
            canvas.drawLine(x, y, x, y + (top ? length : -length), paint);
        }
    }

    private int hitEdge(float point, float low, float high) {
        float reach = Math.min(24 * density, (high - low) / 3);
        if (point <= low + reach) return -1;
        if (point >= high - reach) return 1;
        return 0;
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    private void dragScreenRatio(float dx, float dy) {
        float ratio = (float) NfcContentProtocol.MAX_IMAGE_WIDTH / NfcContentProtocol.MAX_IMAGE_HEIGHT;
        float minWidth = Math.min(24 * density, Math.min(imageFrame.width(), imageFrame.height() * ratio));
        float maxWidth = horizontalEdge < 0 ? startFrame.right - imageFrame.left
                : horizontalEdge > 0 ? imageFrame.right - startFrame.left
                : 2 * Math.min(startFrame.centerX() - imageFrame.left, imageFrame.right - startFrame.centerX());
        float maxHeight = verticalEdge < 0 ? startFrame.bottom - imageFrame.top
                : verticalEdge > 0 ? imageFrame.bottom - startFrame.top
                : 2 * Math.min(startFrame.centerY() - imageFrame.top, imageFrame.bottom - startFrame.centerY());
        boolean fromWidth = horizontalEdge != 0 && (verticalEdge == 0
                || Math.abs(dx) * startFrame.height() >= Math.abs(dy) * startFrame.width());
        float width;
        float height;
        if (fromWidth) {
            float requested = startFrame.width() + (horizontalEdge < 0 ? -dx : dx);
            width = clamp(requested, Math.min(minWidth, maxWidth), maxWidth);
            height = width / ratio;
            if (height > maxHeight) {
                height = maxHeight;
                width = height * ratio;
            }
        } else {
            float requested = startFrame.height() + (verticalEdge < 0 ? -dy : dy);
            float minHeight = Math.min(minWidth / ratio, maxHeight);
            height = clamp(requested, minHeight, maxHeight);
            width = height * ratio;
            if (width > maxWidth) {
                width = maxWidth;
                height = width / ratio;
            }
        }
        float left = horizontalEdge < 0 ? startFrame.right - width
                : horizontalEdge > 0 ? startFrame.left : startFrame.centerX() - width / 2;
        float top = verticalEdge < 0 ? startFrame.bottom - height
                : verticalEdge > 0 ? startFrame.top : startFrame.centerY() - height / 2;
        applyFrame(new RectF(left, top, left + width, top + height));
    }

    private void drag(float x, float y) {
        float dx = x - downX;
        float dy = y - downY;
        RectF frame = new RectF(startFrame);
        if (horizontalEdge == 0 && verticalEdge == 0) {
            frame.offset(clamp(dx, imageFrame.left - frame.left, imageFrame.right - frame.right),
                    clamp(dy, imageFrame.top - frame.top, imageFrame.bottom - frame.bottom));
        } else if (screenRatio) {
            dragScreenRatio(dx, dy);
            return;
        } else {
            float minW = Math.min(24 * density, frame.width());
            float minH = Math.min(24 * density, frame.height());
            if (horizontalEdge < 0) frame.left = clamp(frame.left + dx, imageFrame.left, frame.right - minW);
            if (horizontalEdge > 0) frame.right = clamp(frame.right + dx, frame.left + minW, imageFrame.right);
            if (verticalEdge < 0) frame.top = clamp(frame.top + dy, imageFrame.top, frame.bottom - minH);
            if (verticalEdge > 0) frame.bottom = clamp(frame.bottom + dy, frame.top + minH, imageFrame.bottom);
        }
        applyFrame(frame);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || image == null || imageFrame.isEmpty()) return false;
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                RectF hit = new RectF(cropFrame);
                hit.inset(-24 * density, -24 * density);
                if (!hit.contains(x, y)) return false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragPointer = event.getPointerId(0);
                downX = x;
                downY = y;
                horizontalEdge = hitEdge(x, cropFrame.left, cropFrame.right);
                verticalEdge = hitEdge(y, cropFrame.top, cropFrame.bottom);
                startFrame.set(cropFrame);
                return true;
            case MotionEvent.ACTION_MOVE:
                int index = event.findPointerIndex(dragPointer);
                if (index >= 0) drag(event.getX(index), event.getY(index));
                return true;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                int lifted = event.getActionIndex();
                if (event.getPointerId(lifted) == dragPointer) {
                    drag(event.getX(lifted), event.getY(lifted));
                    dragPointer = -1;
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragPointer != -1) applyFrame(startFrame);
                dragPointer = -1;
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
