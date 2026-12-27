package cn.edcbook.nfc;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ImageEditorActivity extends NfcForegroundActivity {
    static final String EDIT = "edit";
    static final String WIDTH = "width";
    static final String HEIGHT = "height";
    static final String PIXELS = "pixels";
    private static final String CROP = "crop";
    private static final String TURNS = "turns";
    private static final String FLIPPED = "flipped";
    private static final String SCREEN_RATIO = "screen_ratio";
    static final String MODE = "mode";
    private static final String APPLYING = "applying";
    private static final String[] MODE_LABELS = {"锐化", "均衡", "原色"};
    static final String PRESENT = "present";
    private static final String PREVIEW = "preview";
    private Ui ui;
    private ImageView preview;
    private Button toggle;
    private Switch present;
    private boolean previewing;
    private boolean busy;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Button[] modeButtons = new Button[3];
    private ImageCropView cropView;
    private TextView message;
    private LinearLayout tools;
    private Button ratioButton;
    private Button done;
    private EditableImage image;
    private Bundle initialEdit;
    private int mode = EditableImage.MODE_SHARPEN;
    private boolean applying;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        initialEdit = (state != null) ? state.getBundle(EDIT) : getIntent().getBundleExtra(EDIT);
        if (initialEdit != null) mode = initialEdit.getInt(MODE, EditableImage.MODE_SHARPEN);
        buildUi();
        setEditingEnabled(false);
        if (getIntent().getData() == null) {
            finish();
            return;
        }
        applying = state != null && state.getBoolean(APPLYING);
        previewing = state != null && state.getBoolean(PREVIEW);
        worker.execute(() -> {
            try {
                EditableImage opened = EditableImage.open(getContentResolver(), getIntent().getData());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    image = opened;
                    cropView.setImage(image, initialEdit == null ? null : initialEdit.getParcelable(CROP),
                            initialEdit == null ? 0 : initialEdit.getInt(TURNS),
                            initialEdit != null && initialEdit.getBoolean(FLIPPED),
                            initialEdit != null && initialEdit.getBoolean(SCREEN_RATIO));
                    updateRatioButton();
                    setEditingEnabled(true);
                    if (applying || previewing) render(applying);
                    else showCrop();
                });
            } catch (IOException | RuntimeException error) {
                showError("图片读取失败：" + error.getLocalizedMessage());
            } catch (OutOfMemoryError error) {
                showError("手机内存不足，请选择较小的图片。");
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        resumeDiscovery(getIntent());
    }

    @Override public void finish() {
        if (!applying && !isFinishing()) setResult(RESULT_CANCELED, protectPageChange(new Intent()));
        super.finish();
    }

    private void buildUi() {
        ui = new Ui(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(ui.background);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout root = ui.stack(true);
        int margin = ui.dp(Math.max(18, (ui.width - 540) / 2));
        root.setPadding(margin, ui.dp(8), margin, ui.dp(14));
        scroll.addView(root, -1, -2);

        LinearLayout header = ui.stack(false);
        root.addView(header, -1, ui.dp(60));
        header.addView(ui.iconButton(R.drawable.ic_close, "取消编辑", this::finish), ui.dp(48), ui.dp(48));
        TextView title = ui.text("编辑图片", 18, ui.ink, true);
        title.setPadding(ui.dp(22), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        done = ui.button("发送", ui.background, ui.blue, () -> render(true));
        header.addView(done, ui.dp(70), ui.dp(42));

        FrameLayout canvas = new FrameLayout(this);
        canvas.setBackground(ui.shape(getColor(R.color.photo_pad), 24, ui.line));
        canvas.setClipToOutline(true);
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, ui.dp(190), 1);
        frame.topMargin = ui.dp(8);
        root.addView(canvas, frame);
        cropView = new ImageCropView(this);
        canvas.addView(cropView, -1, -1);
        preview = new ImageView(this);
        preview.setContentDescription("上传效果预览，点按返回裁剪");
        preview.setOnClickListener(v -> showCrop());
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int gap = ui.dp(12);
        preview.setPadding(gap, gap, gap, gap);
        preview.setVisibility(View.GONE);
        canvas.addView(preview, -1, -1);

        LinearLayout info = ui.stack(false);
        root.addView(info, -1, -2);
        message = ui.text("正在读取图片…", 13, ui.muted, false);
        message.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        message.setPadding(ui.dp(6), ui.dp(5), ui.dp(4), ui.dp(5));
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        info.addView(message, new LinearLayout.LayoutParams(0, -2, 1));
        toggle = ui.button("预览", ui.blue, 0, () -> {
            if (previewing) showCrop();
            else render(false);
        });
        toggle.setCompoundDrawablePadding(ui.dp(5));
        info.addView(toggle, -2, ui.dp(50));
        updatePreviewButton();

        LinearLayout modes = ui.stack(false);
        modes.setBackground(ui.shape(ui.panel, 24, ui.line));
        int pad = ui.dp(4);
        modes.setPadding(pad, pad, pad, pad);
        root.addView(modes, -1, ui.dp(48));
        for (int i = 0; i < MODE_LABELS.length; ++i) {
            final int value = i;
            modeButtons[i] = ui.button(MODE_LABELS[i], ui.muted, 0, () -> setMode(value));
            modes.addView(modeButtons[i], new LinearLayout.LayoutParams(0, -1, 1));
        }
        updateModes();

        tools = ui.stack(false);
        tools.setPadding(0, ui.dp(8), 0, ui.dp(8));
        root.addView(tools, -1, -2);
        tool(R.drawable.ic_rotate, "旋转", cropView::rotateClockwise);
        tool(R.drawable.ic_flip, "翻转", cropView::flipHorizontal);
        ratioButton = tool(R.drawable.ic_ratio, "自由", () -> cropView.setScreenRatio(!cropView.screenRatio()));
        tool(R.drawable.ic_reset, "还原", cropView::reset);

        present = new Switch(this);
        present.setText("关机保活时显示");
        present.setTextColor(ui.ink);
        present.setTextSize(15);
        present.setGravity(Gravity.CENTER_VERTICAL);
        present.setChecked(initialEdit == null || initialEdit.getBoolean(PRESENT, true));
        present.setPadding(ui.dp(17), 0, ui.dp(14), 0);
        present.setBackground(ui.touch(ui.panel, 19, ui.line));
        root.addView(present, -1, ui.dp(54));
        setContentView(scroll);
    }

    private Button tool(int icon, String label, Runnable action) {
        Button button = ui.button(label, ui.ink, 0, () -> {
            showCrop();
            action.run();
            updateRatioButton();
        });
        button.setTextSize(13);
        Drawable glyph = getDrawable(icon).mutate();
        glyph.setTint(ui.ink);
        button.setCompoundDrawablesWithIntrinsicBounds(null, glyph, null, null);
        button.setCompoundDrawablePadding(ui.dp(5));
        button.setPadding(0, ui.dp(9), 0, ui.dp(9));
        tools.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return button;
    }

    private void updateRatioButton() {
        boolean locked = cropView.screenRatio();
        int color = locked ? ui.blue : ui.ink;
        ratioButton.setSelected(locked);
        ratioButton.setText(locked ? "3 : 5" : "自由");
        ratioButton.setTextColor(color);
        ratioButton.getCompoundDrawables()[1].setTint(color);
        ratioButton.setContentDescription(locked ? "已锁定 3 比 5，切换自由裁剪" : "自由裁剪，锁定屏幕比例");
    }

    private void setEditingEnabled(boolean enabled) {
        done.setEnabled(enabled);
        done.setAlpha(enabled ? 1f : .45f);
        cropView.setEnabled(enabled);
        preview.setEnabled(enabled);
        present.setEnabled(enabled);
        toggle.setEnabled(enabled);
        for (int i = 0; i < tools.getChildCount(); i++) tools.getChildAt(i).setEnabled(enabled);
        for (Button button : modeButtons) button.setEnabled(enabled);
    }

    private void updateModes() {
        for (int i = 0; i < modeButtons.length; ++i) {
            boolean selected = i == mode;
            Button button = modeButtons[i];
            button.setSelected(selected);
            button.setTextColor(selected ? ui.blue : ui.muted);
            button.setBackground(ui.touch(selected ? Ui.alpha(ui.blue, 32) : 0, 22, 0));
        }
    }

    private void setMode(int value) {
        if (applying || value == mode) return;
        mode = value;
        updateModes();
        if (previewing) render(false);
        else showCrop();
    }

    private void showCrop() {
        previewing = false;
        preview.setVisibility(View.GONE);
        preview.setImageDrawable(null);
        cropView.setVisibility(View.VISIBLE);
        message.setTextColor(ui.muted);
        message.setText("480 × 800  ·  拖动边角裁剪");
        updatePreviewButton();
    }

    private void updatePreviewButton() {
        toggle.setText(previewing ? "裁剪" : "预览");
        Drawable icon = getDrawable(previewing ? R.drawable.ic_edit : R.drawable.ic_eye).mutate();
        icon.setTint(ui.blue);
        icon.setBounds(0, 0, ui.dp(19), ui.dp(19));
        toggle.setCompoundDrawables(icon, null, null, null);
    }

    private Bundle currentEdit() {
        if (image == null) return initialEdit;
        Bundle edit = new Bundle();
        edit.putParcelable(CROP, cropView.selection());
        edit.putInt(TURNS, cropView.turns());
        edit.putBoolean(FLIPPED, cropView.flipped());
        edit.putBoolean(SCREEN_RATIO, cropView.screenRatio());
        edit.putInt(MODE, mode);
        edit.putBoolean(PRESENT, present.isChecked());
        return edit;
    }

    // 预览和上传走同一套原图裁剪、旋转、翻转和 PNG 编码，避免预览显示缩略图效果。
    private void render(boolean send) {
        if (image == null || busy) return;
        busy = true;
        applying = send;
        previewing = !send;
        setEditingEnabled(false);
        message.setTextColor(ui.muted);
        message.setText(send ? "正在生成图片…" : "正在预览…");
        Bundle edit = currentEdit();
        Rect area = edit.getParcelable(CROP);
        int turns = edit.getInt(TURNS);
        boolean flipped = edit.getBoolean(FLIPPED);
        worker.execute(() -> {
            try {
                Bitmap output = image.render(getContentResolver(), area, turns, flipped);
                byte[] encoded;
                try {
                    encoded = EditableImage.encode(output, edit.getInt(MODE));
                } finally {
                    output.recycle();
                }
                if (encoded.length > NfcContentProtocol.MAX_IMAGE_BYTES) {
                    showError("图片超过 512 KB，请选锐化或均衡");
                    return;
                }
                Bitmap bitmap = send ? null : EditableImage.decode(encoded);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (send) {
                        Intent result = new Intent().setData(getIntent().getData())
                                .putExtra(EDIT, edit).putExtra(WIDTH, NfcContentProtocol.MAX_IMAGE_WIDTH)
                                .putExtra(HEIGHT, NfcContentProtocol.MAX_IMAGE_HEIGHT).putExtra(PIXELS, encoded);
                        setResult(RESULT_OK, protectPageChange(result));
                        finish();
                        return;
                    }
                    busy = false;
                    preview.setImageBitmap(bitmap);
                    preview.setVisibility(View.VISIBLE);
                    cropView.setVisibility(View.INVISIBLE);
                    message.setText("480 × 800  ·  " + Math.max(1, encoded.length / 1024) + " KB");
                    updatePreviewButton();
                    setEditingEnabled(true);
                });
            } catch (IOException | RuntimeException error) {
                showError("图片处理失败，请重试");
            } catch (OutOfMemoryError error) {
                showError("内存不足，请选择较小的图片");
            }
        });
    }

    private void showError(String description) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            applying = false;
            busy = false;
            showCrop();
            setEditingEnabled(image != null);
            message.setTextColor(ui.red);
            message.setText(description);
        });
    }

    @Override public void onBackPressed() {
        if (previewing && !busy) showCrop();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBundle(EDIT, currentEdit());
        state.putBoolean(APPLYING, applying);
        state.putBoolean(PREVIEW, previewing);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
