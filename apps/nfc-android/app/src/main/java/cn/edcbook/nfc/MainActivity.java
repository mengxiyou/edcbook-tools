package cn.edcbook.nfc;

import android.content.Intent;
import android.net.Uri;
import android.nfc.Tag;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static cn.edcbook.nfc.SignalView.State;

public final class MainActivity extends NfcForegroundActivity {
    private static final int PICK_FILE = 17;
    private static final int EDIT_IMAGE = 18;
    private static final int TRANSFER = 19;
    private static final int PICKER_DEBOUNCE_MS = 30000;
    private final ScheduledExecutorService detector = Executors.newSingleThreadScheduledExecutor();
    private final Runnable dismissResult = () -> {
        result = null;
        refresh();
    };
    private TransferScreen screen;
    private int pendingKind;
    private NfcLink watched;
    private Tag pickerTag;
    private Intent returned;
    private ScheduledFuture<?> check;
    private boolean nearby;
    private String result;
    private long resultUntil;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        SessionLog.init(this);
        if (state != null) {
            pendingKind = state.getInt("pendingKind");
            result = state.getString("result");
            resultUntil = state.getLong("resultUntil");
        }
        screen = new TransferScreen(this);
        addAction(NfcContentProtocol.KIND_IMAGE_FILE, "图片");
        addAction(NfcContentProtocol.KIND_BOOK, "书籍");
        addAction(NfcContentProtocol.KIND_FONT, "字体");
        setContentView(screen);
    }

    private void addAction(int kind, String title) {
        screen.addAction(kind, title, () -> {
            pendingKind = kind;
            result = null;
            SessionLog.d("选择上传类型 kind=" + kind);
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType(kind == NfcContentProtocol.KIND_IMAGE_FILE ? "image/*" : "*/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            try {
                pickerTag = quietCurrentTag(PICKER_DEBOUNCE_MS);
                startActivityForResult(intent, PICK_FILE);
            } catch (android.content.ActivityNotFoundException ex) {
                releasePicker();
                Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void releasePicker() {
        if (pickerTag != null) quietTag(pickerTag, 0);
        pickerTag = null;
    }

    @Override protected void onResume() {
        super.onResume();
        resumeDiscovery(returned);
        returned = null;
    }

    @Override protected void onNfcChanged() {
        if (!foregroundNfcActive()) stopDetection();
        refresh();
    }

    private void refresh() {
        screen.syncNfc();
        screen.removeCallbacks(dismissResult);
        long remaining = resultUntil - SystemClock.elapsedRealtime();
        if (result != null && remaining > 0) {
            screen.display(State.DONE, "上传完成", result);
            screen.postDelayed(dismissResult, remaining);
        } else if (!foregroundNfcActive()) {
            screen.showOffline();
        } else if (nearby) {
            screen.display(State.NEAR, "已感应设备", "选择文件即可发送");
        } else {
            screen.display(State.READY, "准备发送", "选择文件，贴近 Mono");
        }
    }

    @Override protected void onForegroundTag(Tag tag) {
        // 首页仅检查射频在场，不发 HELLO 唤醒待机设备。传输时再由协议确认身份。
        NfcLink nfc = NfcLink.from(tag);
        stopDetection();
        watched = nfc;
        detector.execute(() -> detect(nfc, true));
    }

    private void detect(NfcLink nfc, boolean connect) {
        boolean present = false;
        try {
            if (connect) nfc.connect();
            present = nfc.isConnected();
        } catch (IOException | SecurityException ignored) {
            // 手机已经移开。
        }
        final boolean found = present;
        runOnUiThread(() -> updatePresence(nfc, found));
    }

    private void updatePresence(NfcLink nfc, boolean present) {
        if (watched != nfc) return;
        if (!present || !foregroundNfcActive()) {
            stopDetection();
            resumePolling();
            refresh();
            return;
        }
        if (!nearby) {
            nearby = true;
            refresh();
        }
        check = detector.schedule(() -> detect(nfc, false), 900, TimeUnit.MILLISECONDS);
    }

    private void stopDetection() {
        if (check != null) check.cancel(false);
        check = null;
        nearby = false;
        NfcLink old = watched;
        watched = null;
        if (old != null) detector.execute(() -> {
            try { old.close(); } catch (IOException | SecurityException ignored) {}
        });
    }

    @Override protected void onPause() {
        screen.removeCallbacks(dismissResult);
        stopDetection();
        super.onPause();
    }

    @Override protected void onDestroy() {
        releasePicker();
        detector.shutdown();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("pendingKind", pendingKind);
        state.putString("result", result);
        state.putLong("resultUntil", resultUntil);
    }

    @Override protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null || (request == PICK_FILE && data.getData() == null)) {
            if (request == PICK_FILE && pickerTag != null) {
                returned = new Intent().putExtra(QUIET_TAG, pickerTag);
                pickerTag = null;
            } else if (request == TRANSFER || request == EDIT_IMAGE) {
                returned = data;
            }
            return;
        }
        if (request == TRANSFER) {
            result = data.getStringExtra(UploadActivity.RECEIPT);
            returned = data;
            resultUntil = SystemClock.elapsedRealtime() + 6500;
            return;
        }
        Uri uri = data.getData();
        if (uri == null || (request != PICK_FILE && request != EDIT_IMAGE)) return;
        boolean edit = request == PICK_FILE && pendingKind == NfcContentProtocol.KIND_IMAGE_FILE;
        Intent next = new Intent(this, edit ? ImageEditorActivity.class : UploadActivity.class).setData(uri);
        if (request == EDIT_IMAGE) next.putExtras(data);
        if (pickerTag != null) {
            next.putExtra(QUIET_TAG, pickerTag);
            pickerTag = null;
        }
        if (!edit) next.putExtra(UploadActivity.KIND, pendingKind).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivityForResult(next, edit ? EDIT_IMAGE : TRANSFER);
    }
}
