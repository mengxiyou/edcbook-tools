package cn.edcbook.nfc;

import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static cn.edcbook.nfc.SignalView.State;

/** 首页和传输共用同一个布局，选择文件后只改变状态区和底部操作。 */
final class TransferScreen extends ScrollView {
    final Ui ui;
    final LinearLayout actions;
    final TextView heading;
    private final TextView caption;
    private final SignalView signal;
    private final LinearLayout badgeTarget;
    private final LinearLayout badge;
    private final TextView nfc;
    private final View dot;
    private final ImageView info;
    private final NfcForegroundActivity host;
    private State current;

    TransferScreen(NfcForegroundActivity host) {
        super(host);
        this.host = host;
        ui = new Ui(host);
        setBackgroundColor(ui.background);
        setFitsSystemWindows(true);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout column = ui.stack(true);
        int margin = ui.dp(Math.max(16, (ui.width - 540) / 2));
        column.setPadding(margin, ui.dp(12), margin, ui.dp(ui.height < 610 ? 18 : 38));
        addView(column, MATCH_PARENT, WRAP_CONTENT);

        LinearLayout bar = ui.stack(false);
        bar.setPadding(ui.dp(6), 0, 0, 0);
        column.addView(bar, MATCH_PARENT, ui.dp(52));
        bar.addView(ui.icon(R.drawable.ic_mark, 0), ui.dp(30), ui.dp(30));
        TextView brand = ui.text("EDCBook", 21, ui.ink, true);
        brand.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        brand.setPadding(ui.dp(8), 0, 0, 0);
        brand.setLetterSpacing(-.035f);
        bar.addView(brand, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));

        badgeTarget = ui.stack(false);
        badgeTarget.setOnClickListener(v -> host.openNfcSettings());
        badgeTarget.setFocusable(true);
        badgeTarget.setBackground(ui.touch(0, 24, 0));
        bar.addView(badgeTarget, WRAP_CONTENT, ui.dp(48));
        badge = ui.stack(false);
        badge.setPadding(ui.dp(11), 0, ui.dp(11), 0);
        badgeTarget.addView(badge, WRAP_CONTENT, ui.dp(30));
        dot = new View(host);
        badge.addView(dot, ui.dp(7), ui.dp(7));
        nfc = ui.text("NFC", 13, ui.ink, true);
        nfc.setPadding(ui.dp(6), 0, 0, 0);
        badge.addView(nfc);
        info = ui.iconButton(R.drawable.ic_info, "信息", host::showInfo);
        bar.addView(info, ui.dp(48), ui.dp(48));

        LinearLayout stage = ui.stack(true);
        column.addView(stage, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
        signal = new SignalView(ui);
        int diameter = Math.max(196, Math.min(356, Math.min(ui.width - 36, Math.round(ui.height * .45f))));
        stage.addView(signal, MATCH_PARENT, ui.dp(diameter));
        heading = ui.text("", 26, ui.ink, true);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        heading.setPadding(0, ui.dp(4), 0, 0);
        stage.addView(heading, MATCH_PARENT, WRAP_CONTENT);
        caption = ui.text("", 15, ui.muted, false);
        caption.setPadding(ui.dp(6), ui.dp(9), ui.dp(6), ui.dp(20));
        caption.setMaxLines(3);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        stage.addView(caption, MATCH_PARENT, WRAP_CONTENT);

        actions = ui.stack(false);
        actions.setClipToPadding(false);
        actions.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
        actions.setMinimumHeight(ui.dp(ui.height < 610 ? 106 : 130));
        column.addView(actions, MATCH_PARENT, WRAP_CONTENT);
    }

    void syncNfc() {
        boolean enabled = host.nfcEnabled();
        int color = enabled ? ui.green : ui.amber;
        nfc.setText(enabled || !host.hasNfc() ? "NFC" : "NFC 关");
        nfc.setTextColor(color);
        dot.setBackground(ui.shape(color, 6, 0));
        badge.setBackground(ui.shape(Ui.alpha(color, ui.light ? 20 : 28), 16, 0));
        badgeTarget.setContentDescription(!host.hasNfc() ? "不支持 NFC"
                : enabled ? "NFC 已开启，打开设置" : "NFC 已关闭，打开设置");
    }

    void display(State state, String title, String detail) {
        if (!TextUtils.equals(heading.getText(), title)) heading.setText(title);
        if (!TextUtils.equals(caption.getText(), detail)) caption.setText(detail);
        if (current == state && state != State.OFF) return;
        current = state;
        heading.setContentDescription(null);
        signal.setState(state);
        boolean busy = state == State.CONNECTING || state == State.TRANSFER || state == State.SAVING;
        info.setEnabled(!busy);
        info.setAlpha(busy ? .35f : 1f);
        badgeTarget.setEnabled(!busy && host.hasNfc());
        boolean settings = state == State.OFF && host.hasNfc();
        signal.setOnClickListener(settings ? v -> host.openNfcSettings() : null);
        signal.setClickable(settings);
        signal.setFocusable(settings);
        signal.setImportantForAccessibility(settings ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO);
        signal.setContentDescription(settings ? "打开 NFC 设置" : null);
        caption.setTextColor(settings ? ui.blue : ui.muted);
        caption.setOnClickListener(settings ? v -> host.openNfcSettings() : null);
        caption.setClickable(settings);
    }

    void showOffline() {
        if (!host.hasNfc()) display(State.OFF, "不支持 NFC", "请使用支持 NFC 的手机");
        else if (!host.nfcEnabled()) display(State.OFF, "NFC 已关闭", "点按开启 NFC");
        else display(State.OFF, "NFC 暂不可用", "打开 NFC 设置");
    }

    void setProgress(long sent, long total, String channel) {
        if (total <= 0) return;
        String size = bytes(sent) + " / " + bytes(total);
        signal.setProgress(sent, total, size);
        boolean saving = sent >= total;
        String title = saving ? "正在保存" : "正在上传";
        String hint = "蓝牙".equals(channel) ? "蓝牙传输，保持在附近即可，无需紧贴" : "NFC 传输，请始终贴紧 Mono";
        display(saving ? State.SAVING : State.TRANSFER, title, hint);
        String progress = title + " " + (sent * 100 / total) + "%，" + size;
        if (!TextUtils.equals(progress, heading.getContentDescription())) heading.setContentDescription(progress);
    }

    private static String bytes(long count) {
        if (count < 1024) return count + " B";
        if (count < 1048576) return (count / 1024) + " KB";
        return String.format(java.util.Locale.ROOT, "%.1f MB", count / 1048576.0);
    }

    static int iconFor(int kind) {
        if (kind == NfcContentProtocol.KIND_BOOK) return R.drawable.ic_book;
        if (kind == NfcContentProtocol.KIND_FONT) return R.drawable.ic_font;
        return R.drawable.ic_image;
    }

    ImageView fileIcon(int kind) {
        int color = kind == NfcContentProtocol.KIND_BOOK ? ui.purple
                : kind == NfcContentProtocol.KIND_FONT ? ui.orange : ui.blue;
        ImageView image = ui.icon(iconFor(kind), color);
        int inset = ui.dp(11);
        image.setPadding(inset, inset, inset, inset);
        image.setBackground(ui.shape(Ui.alpha(color, ui.light ? 24 : 33), 18, 0));
        return image;
    }

    void addAction(int kind, String name, Runnable select) {
        LinearLayout tile = ui.stack(true);
        tile.setFocusable(true);
        tile.setOnClickListener(v -> select.run());
        tile.setContentDescription("上传" + name);
        tile.setBackground(ui.touch(ui.panel, 23, ui.line));
        tile.setElevation(ui.dp(1));
        tile.setPadding(0, ui.dp(15), 0, ui.dp(15));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        if (actions.getChildCount() > 0) lp.leftMargin = ui.dp(ui.width < 350 ? 8 : 12);
        actions.addView(tile, lp);
        tile.addView(fileIcon(kind), ui.dp(50), ui.dp(50));
        TextView label = ui.text(name, 16, ui.ink, true);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setPadding(0, ui.dp(10), 0, 0);
        tile.addView(label);
    }
}
