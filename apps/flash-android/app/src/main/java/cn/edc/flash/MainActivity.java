package cn.edc.flash;

import android.app.*;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import static cn.edc.flash.FlashSession.Stage;

public final class MainActivity extends Activity {
    private static final int PICK_BIN = 1;
    private FlashSession session;
    private EditText code;
    private TextView status, device, inputError, actionLabel;
    private Button webBurn;
    private View action, change, spinner;
    private ImageView indicator;
    private int indicatorIcon;
    private ProgressBar progress;
    private ChipView chip;
    private LinearLayout portChoices;
    private FirmwareImage drawnImage;
    private Stage previous;
    private boolean keyboardVisible, twoColumns;
    private Dialog guide;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        session = (FlashSession) getLastNonConfigurationInstance();
        if (session == null) session = new FlashSession(this);
        setContentView(R.layout.main);
        chip = findViewById(R.id.chip);
        status = findViewById(R.id.status);
        device = findViewById(R.id.device);
        spinner = findViewById(R.id.spinner);
        indicator = findViewById(R.id.indicator);
        progress = findViewById(R.id.progress);
        portChoices = findViewById(R.id.port_choices);
        action = findViewById(R.id.action);
        actionLabel = findViewById(R.id.action_label);
        webBurn = findViewById(R.id.web_burn);
        webBurn.setOnClickListener(v -> openWebBurn());
        findViewById(R.id.pick_bin).setOnClickListener(v -> pickBin());
        change = findViewById(R.id.change);
        configureWindow();
        configureInput();
        findViewById(R.id.help).setOnClickListener(v -> showGuide());
        findViewById(R.id.refresh).setOnClickListener(v -> session.refreshChallenge());
        findViewById(R.id.firmware_header).setOnClickListener(v ->
                showRange(findViewById(R.id.addresses).getVisibility() != View.VISIBLE, true));
        action.setOnClickListener(v -> primary());
        action.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(Button.class.getName());
            }
        });
        change.setOnClickListener(v -> {
            boolean local = session.local != null;
            session.reset();
            if (!local) clearCode();
        });
        session.changed = this::render;
        render();
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    private void configureWindow() {
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (getResources().getBoolean(R.bool.light_system_bars))
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        View scroll = findViewById(R.id.scroll);
        LinearLayout content = findViewById(R.id.content);
        twoColumns = content.getOrientation() == LinearLayout.HORIZONTAL;
        scroll.setOnApplyWindowInsetsListener((v, i) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets p = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(p.left, p.top, p.right, p.bottom);
                keyboardVisible = i.isVisible(WindowInsets.Type.ime());
            } else {
                v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                        i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
                keyboardVisible = i.getSystemWindowInsetBottom() > dp(140);
            }
            updateGraphic();
            return i;
        });
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            int width = Math.min(r - l - v.getPaddingLeft() - v.getPaddingRight(), dp(twoColumns ? 1000 : 560));
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (width > 0 && lp.width != width) { lp.width = width; content.setLayoutParams(lp); }
        });
    }

    private void updateGraphic() {
        View scroll = findViewById(R.id.scroll);
        int available = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        boolean editing = keyboardVisible && session.stage == Stage.INPUT;
        boolean compact = editing && !twoColumns && available < dp(460);
        show(findViewById(R.id.header), !compact);
        show(findViewById(R.id.state), !compact);
        show(chip, !editing && (twoColumns || session.stage != Stage.CAPTCHA));
    }

    private void configureInput() {
        inputError = findViewById(R.id.input_error);
        code = findViewById(R.id.code);
        if (getResources().getConfiguration().fontScale > 1.25f) {
            Button paste = findViewById(R.id.paste);
            paste.setContentDescription(paste.getText());
            paste.setText(null);
            paste.setCompoundDrawablePadding(0);
        }
        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                show(findViewById(R.id.paste), s.length() == 0);
                show(findViewById(R.id.separator), s.length() == 0);
                show(findViewById(R.id.clear), s.length() != 0);
                session.editCode(s.toString());
                updateWebButton();
            }
        });
        code.setText(session.code);
        code.setOnEditorActionListener((v, id, event) -> {
            if (id == EditorInfo.IME_ACTION_GO && session.stage == Stage.INPUT) { primary(); return true; }
            return false;
        });
        findViewById(R.id.clear).setOnClickListener(v -> clearCode());
        findViewById(R.id.paste).setOnClickListener(v -> {
            ClipData data = getSystemService(ClipboardManager.class).getPrimaryClip();
            CharSequence value = data == null || data.getItemCount() == 0 ? null : data.getItemAt(0).getText();
            if (value == null || value.toString().trim().isEmpty()) {
                Toast.makeText(this, R.string.empty_clipboard, Toast.LENGTH_SHORT).show();
                return;
            }
            code.setText(value.toString().trim());
            code.setSelection(code.length());
        });
    }

    private void clearCode() {
        code.setText("");
        code.requestFocus();
        code.post(() -> getSystemService(InputMethodManager.class).showSoftInput(code, 0));
    }

    private void pickBin() {
        if (session.stage != Stage.INPUT) return;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { startActivityForResult(pick, PICK_BIN); }
        catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_BIN || result != RESULT_OK || session.stage != Stage.INPUT) return;
        if (data == null || data.getData() == null) {
            Toast.makeText(this, R.string.no_document, Toast.LENGTH_SHORT).show();
            return;
        }
        code.clearFocus();
        code.setText("");
        session.importFile(data.getData());
    }

    private void updateWebButton() {
        show(webBurn, !session.offerWebBurn && ShareSource.webCode(session.code));
    }

    private void openWebBurn() {
        if (session.stage != Stage.INPUT || !ShareSource.webCode(session.code)) return;
        code.clearFocus();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
        startActivity(new Intent(this, WebBurnActivity.class).putExtra("share", session.code));
    }

    private void primary() {
        if (session.stage == Stage.INPUT) {
            if (session.offerWebBurn) { openWebBurn(); return; }
            session.fetch(code.getText().toString());
            if (session.stage != Stage.INPUT) {
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
                code.clearFocus();
            } else code.requestFocus();
        } else if (session.stage == Stage.CONFIRM) session.confirmWrite();
        else if (session.stage == Stage.DONE) { code.setText(""); session.reset(); }
        else if (session.stage == Stage.RETRY) session.retry();
    }

    private void showGuide() {
        if (guide == null) {
            guide = new Dialog(this);
            guide.requestWindowFeature(Window.FEATURE_NO_TITLE);
            guide.setContentView(R.layout.guide);
            guide.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            guide.getWindow().setElevation(0);
            guide.findViewById(R.id.close).setOnClickListener(v -> guide.dismiss());
            guide.setCanceledOnTouchOutside(true);
        }
        guide.show();
        guide.getWindow().setLayout(Math.min(dp(440), findViewById(R.id.content).getWidth() - dp(40)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void show(View v, boolean visible) { v.setVisibility(visible ? View.VISIBLE : View.GONE); }

    private void render() {
        Stage s = session.stage;
        if (previous != s) {
            if (s == Stage.FLASH) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            chip.setActive(s == Stage.FETCH || s == Stage.FLASH);
            updateGraphic();
            show(findViewById(R.id.panel), s != Stage.FETCH);
            show(findViewById(R.id.code_input), s == Stage.INPUT);
            show(findViewById(R.id.sources), s == Stage.INPUT);
            show(findViewById(R.id.warning), s == Stage.INPUT || s == Stage.CONFIRM);
            show(change, s == Stage.WAIT_DEVICE || s == Stage.CHOOSE_DEVICE || s == Stage.RETRY
                    || s == Stage.CAPTCHA || s == Stage.CONFIRM);
            show(action, s == Stage.INPUT || s == Stage.RETRY || s == Stage.DONE || s == Stage.CONFIRM);
            if (action.getVisibility() == View.VISIBLE && s != Stage.INPUT) {
                actionLabel.setText(s == Stage.CONFIRM ? R.string.confirm_flash : s == Stage.RETRY
                        ? R.string.retry : R.string.new_flash);
                actionLabel.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        s == Stage.CONFIRM ? R.drawable.ic_flash : R.drawable.ic_refresh, 0, 0, 0);
                action.setContentDescription(actionLabel.getText());
            }
            renderFirmware();
            if (s == Stage.CONFIRM) showRange(true, false);
            renderCaptcha(s);
            previous = s;
        }
        if (s == Stage.INPUT) {
            boolean official = session.offerWebBurn;
            actionLabel.setText(official ? R.string.web_burn : R.string.download_check);
            actionLabel.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    official ? R.drawable.ic_usb : R.drawable.ic_download, 0, 0, 0);
            action.setContentDescription(actionLabel.getText());
            updateWebButton();
            show(inputError, session.error);
            findViewById(R.id.field).setActivated(session.error && !session.code.isEmpty() && !official);
            inputError.setText(session.message);
        }
        renderStatus(s);
        renderPortChoices(s);
    }

    private String deviceLabel() {
        List<UsbLink.Target> targets = session.targets;
        if (targets.isEmpty()) return getString(R.string.connect);
        if (targets.size() == 1) return targets.get(0).label();
        return getString(R.string.ports_connected, targets.size());
    }

    private void renderStatus(Stage stage) {
        boolean busy = stage == Stage.FETCH || stage == Stage.FLASH || stage == Stage.PERMISSION;
        boolean determinate = busy && session.percent >= 0;
        boolean connected = !session.targets.isEmpty();
        int icon = R.drawable.ic_wait;
        String title = session.message, detail = "";
        switch (stage) {
            case INPUT:
                title = getString(connected ? R.string.connected : R.string.waiting);
                detail = deviceLabel();
                if (connected) icon = R.drawable.ic_done;
                break;
            case FETCH:
                icon = R.drawable.ic_download;
                if (session.target != null) detail = session.target.label();
                else detail = deviceLabel();
                break;
            case CAPTCHA:
                title = getString(R.string.captcha);
                icon = R.drawable.ic_shield;
                break;
            case CHOOSE_DEVICE:
                title = getString(connected ? R.string.choose_port : R.string.waiting);
                detail = !connected ? getString(R.string.reconnect) : session.message;
                if (connected) icon = R.drawable.ic_usb;
                else if (session.error) title = getString(R.string.disconnected);
                break;
            case WAIT_DEVICE:
                title = getString(R.string.ready);
                detail = getString(R.string.connect);
                break;
            case CONFIRM:
                detail = getString(R.string.check_before_flash);
                icon = R.drawable.ic_warning;
                break;
            case FLASH:
                icon = R.drawable.ic_chip;
                detail = getString(R.string.keep_connected);
                break;
            case RETRY:
                title = getString(R.string.failed);
                detail = session.message;
                icon = R.drawable.ic_error;
                break;
            case DONE:
                title = getString(R.string.done);
                detail = session.message;
                icon = R.drawable.ic_done;
                break;
        }
        boolean spinning = busy && !determinate;
        show(indicator, !spinning);
        show(spinner, spinning);
        if (spinning) indicatorIcon = 0;
        else if (indicatorIcon != icon) {
            indicatorIcon = icon;
            indicator.setImageResource(icon);
            if (icon == R.drawable.ic_error) indicator.setColorFilter(getColor(R.color.error));
            else if (icon == R.drawable.ic_wait || icon == R.drawable.ic_done) indicator.clearColorFilter();
            else indicator.setColorFilter(getColor(R.color.accent));
            if (status.isLaidOut()) {
                indicator.setScaleX(.6f);
                indicator.setScaleY(.6f);
                indicator.animate().scaleX(1).scaleY(1).setDuration(220).start();
            }
        }
        show(progress, determinate);
        if (determinate) {
            title = getString(R.string.progress_format, title, session.percent);
            progress.setProgress(session.percent, session.percent > progress.getProgress());
        }
        // The native progress bar announces progress. Avoid speaking every percentage twice.
        status.setAccessibilityLiveRegion(determinate ? View.ACCESSIBILITY_LIVE_REGION_NONE
                : View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!title.contentEquals(status.getText())) status.setText(title);
        device.setTextColor(getColor(stage == Stage.RETRY ? R.color.error : R.color.secondary));
        show(device, !detail.isEmpty());
        if (!detail.contentEquals(device.getText())) device.setText(detail);
    }

    private void renderFirmware() {
        FirmwareImage f = session.image;
        show(findViewById(R.id.firmware), f != null);
        if (f == null) { drawnImage = null; return; }
        TextView target = findViewById(R.id.target);
        show(target, session.target != null);
        if (session.target != null) target.setText(session.target.label());
        if (f == drawnImage) return;
        drawnImage = f;
        String title;
        if (session.local != null) {
            title = getString(R.string.local_bin);
            if (f.edcBook) title += " · EDC Book";
            if (!session.local.name.isEmpty()) title += "\n" + session.local.name;
        } else {
            title = session.share.name;
            if (title.isEmpty()) title = f.edcBook ? "EDC Book" : !f.project.isEmpty() ? f.project : getString(R.string.firmware);
            String version = session.share.version.isEmpty() ? f.version : session.share.version;
            if (!version.isEmpty()) title += " · " + version;
        }
        ((TextView) findViewById(R.id.summary)).setText(title);
        try {
            String info = String.format(Locale.ROOT, "%s · %.2f MiB",
                    FirmwareImage.chipName(f.chip), f.length / (double) FirmwareImage.MIB);
            ((TextView) findViewById(R.id.image_info)).setText(info);
            String range = getString(R.string.range, f.writeLength() - 1);
            boolean extraErase = f.eraseLength() != f.writeLength();
            if (extraErase) range += "\n" + getString(R.string.erase, f.eraseLength() - 1);
            if (session.local != null) range += "\nSHA-256\n" + session.local.sha256;
            ((TextView) findViewById(R.id.addresses)).setText(range);
            // An erase beyond the written bytes must be visible without opening the details.
            showRange(extraErase, false);
        } catch (IOException invalid) { throw new IllegalStateException(invalid); }
    }

    private void showRange(boolean open, boolean animate) {
        show(findViewById(R.id.addresses), open);
        View arrow = findViewById(R.id.expand);
        arrow.setContentDescription(getText(open ? R.string.hide_range : R.string.show_range));
        float angle = open ? -90f : 90f;
        if (animate) arrow.animate().rotation(angle).setDuration(180).start();
        else { arrow.animate().cancel(); arrow.setRotation(angle); }
    }

    private void renderPortChoices(Stage stage) {
        boolean choosing = stage == Stage.CHOOSE_DEVICE && !session.targets.isEmpty();
        show(portChoices, choosing);
        if (!choosing) return;
        portChoices.removeAllViews();
        for (UsbLink.Target port : session.targets) {
            Button button = (Button) getLayoutInflater().inflate(R.layout.port, portChoices, false);
            button.setText(port.label());
            button.setOnClickListener(v -> session.chooseDevice(port));
            portChoices.addView(button);
        }
    }

    private void renderCaptcha(Stage s) {
        show(findViewById(R.id.captcha), s == Stage.CAPTCHA);
        FrameLayout image = findViewById(R.id.challenge);
        image.removeAllViews();
        if (s != Stage.CAPTCHA) return;
        TextView label = findViewById(R.id.instruction);
        label.setText(session.challenge.optString("instruction").replace("Click in order:", "依次点击"));
        try { image.addView(new CaptchaView(this, session.challenge, session::solve)); }
        catch (Exception e) { label.setText(R.string.captcha_error); }
    }

    @Override public Object onRetainNonConfigurationInstance() { return session; }
    @Override public void onResume() { super.onResume(); session.refreshDevices(); }
    @Override public void onBackPressed() {
        if (session.stage == Stage.FLASH) {
            Toast.makeText(this, R.string.keep_connected, Toast.LENGTH_SHORT).show();
        } else super.onBackPressed();
    }
    @Override public void onDestroy() {
        if (guide != null) guide.dismiss();
        session.changed = null;
        if (!isChangingConfigurations()) session.close();
        super.onDestroy();
    }
}
