package cn.edcbook.nfc;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 首页、传输和编辑共用的尺寸、配色与触控反馈。 */
final class Ui {
    final Activity activity;
    final int background, panel, line, ink, muted, blue, green, amber, red, purple, orange;
    final int width, height;
    final boolean light;

    Ui(Activity activity) {
        this.activity = activity;
        width = activity.getResources().getConfiguration().screenWidthDp;
        height = activity.getResources().getConfiguration().screenHeightDp;
        light = activity.getResources().getBoolean(R.bool.light_bars);
        background = activity.getColor(R.color.surface);
        panel = activity.getColor(R.color.panel);
        line = activity.getColor(R.color.line);
        ink = activity.getColor(R.color.ink);
        muted = activity.getColor(R.color.subtle);
        blue = activity.getColor(R.color.primary);
        green = activity.getColor(R.color.positive);
        amber = activity.getColor(R.color.warn);
        red = activity.getColor(R.color.danger);
        purple = activity.getColor(R.color.violet);
        orange = activity.getColor(R.color.orange);
        // 传输中仅重绘皮肤，系统栏也需要同步切换。
        Window window = activity.getWindow();
        window.setStatusBarColor(background);
        window.setNavigationBarColor(background);
        int bars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (Build.VERSION.SDK_INT >= 27) bars |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        View decor = window.getDecorView();
        decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~bars) | (light ? bars : 0));
    }

    int dp(float size) {
        return Math.round(size * activity.getResources().getDisplayMetrics().density);
    }

    static int alpha(int color, int opacity) {
        return (color & 0xffffff) | (opacity << 24);
    }

    GradientDrawable shape(int fill, int radius, int stroke) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) bg.setStroke(Math.max(1, dp(0.7f)), stroke);
        return bg;
    }

    Drawable touch(int fill, int radius, int stroke) {
        return new RippleDrawable(ColorStateList.valueOf(alpha(blue, 40)),
                shape(fill, radius, stroke), shape(Color.WHITE, radius, 0));
    }

    LinearLayout stack(boolean vertical) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        return box;
    }

    TextView text(String value, int size, int color, boolean medium) {
        TextView label = new TextView(activity);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setText(value);
        label.setIncludeFontPadding(false);
        if (medium) label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return label;
    }

    Button button(String value, int color, int fill, Runnable action) {
        Button button = new Button(activity);
        button.setAllCaps(false);
        button.setStateListAnimator(null);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setLetterSpacing(0);
        button.setTextSize(15);
        button.setText(value);
        button.setTextColor(color);
        button.setGravity(Gravity.CENTER);
        button.setBackground(touch(fill, 24, 0));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    ImageView icon(int res, int color) {
        ImageView view = new ImageView(activity);
        view.setImageResource(res);
        if (color != 0) view.setColorFilter(color);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    ImageView iconButton(int res, String label, Runnable action) {
        ImageView button = icon(res, ink);
        button.setContentDescription(label);
        button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setFocusable(true);
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setBackground(touch(0, 24, 0));
        button.setOnClickListener(v -> action.run());
        return button;
    }
}
