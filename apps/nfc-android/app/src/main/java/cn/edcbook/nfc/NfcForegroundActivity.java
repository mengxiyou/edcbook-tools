package cn.edcbook.nfc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import java.io.IOException;

abstract class NfcForegroundActivity extends Activity {
    static final String QUIET_TAG = "cn.edcbook.nfc.QUIET_TAG";
    private static final int PAGE_CHANGE_MS = 5000;
    private static final int SAVE_LOG = 120;
    private static final int NFC_OFF_CHECK_MS = 500;
    private static final int NFC_ON_CHECK_MS = 2000;
    private NfcRadio radio = new NfcRadio(this);
    private NfcRadio.Power power = NfcRadio.Power.UNSUPPORTED;
    private boolean readerModeActive;
    private boolean dispatchActive;
    private boolean listening;
    private int readerGeneration;
    private boolean pollF = true;
    // 同时轮询 A 和 F 时部分手机总先选中门禁。仅在空闲发现阶段轮换技术。
    private final Runnable nextPoll = this::rotatePoll;

    private void rotatePoll() {
        if (!listening || !readerModeActive || lastTag != null || targetLocked()) return;
        pollF = !pollF;
        stopReaderMode();
        startReaderMode();
    }
    private Tag lastTag;
    private Tag heldTag;
    private final Runnable checkPower = () -> syncReader(false);
    private final Runnable checkAfterHandoff = () -> {
        if (readerModeActive && lastTag == null) restartReaderMode();
    };
    private final BroadcastReceiver nfcReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (NfcAdapter.ACTION_ADAPTER_STATE_CHANGED.equals(intent.getAction())) syncReader(false);
        }
    };

    @Override protected void onResume() {
        super.onResume();
        if (!listening) {
            IntentFilter filter = new IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(nfcReceiver, filter, RECEIVER_EXPORTED);
            else registerReceiver(nfcReceiver, filter);
            listening = true;
        }
        syncReader(true);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 收起快捷面板不一定触发 onResume。
        if (hasFocus) syncReader(false);
    }

    private void syncReader(boolean refresh) {
        if (!listening) return;
        View decor = getWindow().getDecorView();
        decor.removeCallbacks(checkPower);
        boolean wasActive = foregroundNfcActive();
        NfcRadio.Power previous = power;
        try {
            power = radio.power();
        } catch (RuntimeException error) {
            // 系统服务重新启动时保留上一次状态，避免中断可用的连接。
            SessionLog.e("读取 NFC 开关失败", error);
            if (refresh) onNfcChanged();
            decor.postDelayed(checkPower, NFC_OFF_CHECK_MS);
            return;
        }
        // 分发独立于读卡模式，覆盖开关切换和重新发现标签时的间隙。
        boolean rearmDispatch = dispatchActive && previous != power && nfcEnabled();
        if (hasNfc() && !dispatchActive && (refresh || previous != power || nfcEnabled())) startDispatch();
        if (nfcEnabled()) startReaderMode();
        else stopReaderMode();
        if (rearmDispatch) {
            // 部分系统在关闭 NFC 时会清空前台分发。先恢复读卡，再重新注册。
            stopDispatch();
            startDispatch();
        }
        if (refresh || previous != power || wasActive != foregroundNfcActive()) onNfcChanged();
        // 部分手机漏发开关广播，或广播抵达时服务还没切换完。只在前台复核。
        if (hasNfc() || getPackageManager().hasSystemFeature(PackageManager.FEATURE_NFC)) {
            decor.postDelayed(checkPower, readerModeActive ? NFC_ON_CHECK_MS : NFC_OFF_CHECK_MS);
        }
    }

    final boolean nfcEnabled() { return power == NfcRadio.Power.ON; }
    final boolean hasNfc() { return power != NfcRadio.Power.UNSUPPORTED; }
    final boolean foregroundNfcActive() { return readerModeActive || (nfcEnabled() && dispatchActive); }
    protected void onNfcChanged() {}

    @Override protected void onPause() {
        getWindow().getDecorView().removeCallbacks(checkPower);
        getWindow().getDecorView().removeCallbacks(checkAfterHandoff);
        if (listening) unregisterReceiver(nfcReceiver);
        listening = false;
        releaseHeldTag();
        stopReaderMode();
        stopDispatch();
        super.onPause();
    }

    private void startDispatch() {
        try {
            radio.enableDispatch();
            dispatchActive = true;
        } catch (RuntimeException error) {
            SessionLog.e("NFC 前台分发启用失败", error);
        }
    }

    private void stopDispatch() {
        if (!dispatchActive) return;
        dispatchActive = false;
        try {
            radio.disableDispatch();
        } catch (RuntimeException error) {
            SessionLog.e("NFC 前台分发释放失败", error);
        }
    }

    private void startReaderMode() {
        if (readerModeActive) return;
        int generation = ++readerGeneration;
        try {
            radio.enableReader(pollF, tag -> runOnUiThread(() -> {
                if (generation == readerGeneration && readerModeActive) receiveTag(tag);
            }));
            readerModeActive = true;
            resumePolling();
            SessionLog.d("前台 ReaderMode " + (pollF ? "F" : "A") + " 已启用 activity=" + getClass().getSimpleName());
        } catch (RuntimeException error) {
            SessionLog.e("前台 ReaderMode 启用失败", error);
        }
    }

    boolean targetLocked() { return false; }
    boolean acceptsTarget(Tag tag) { return true; }

    final void resumePolling() {
        lastTag = null;
        View decor = getWindow().getDecorView();
        decor.removeCallbacks(nextPoll);
        if (listening && readerModeActive && !targetLocked()) decor.postDelayed(nextPoll, 950);
    }

    private void stopReaderMode() {
        getWindow().getDecorView().removeCallbacks(nextPoll);
        lastTag = null;
        if (!readerModeActive) return;
        readerModeActive = false;
        ++readerGeneration;
        try {
            radio.disableReader();
            SessionLog.d("前台 ReaderMode 已释放 activity=" + getClass().getSimpleName());
        } catch (RuntimeException error) {
            SessionLog.e("前台 ReaderMode 释放失败 activity=" + getClass().getSimpleName(), error);
        }
    }

    final void restartReaderMode() {
        stopReaderMode();
        syncReader(true);
    }

    final void onDispatchedTag(Tag tag) {
        // ReaderMode 已接管时，系统送来的旧标签可能属于上一次轮询，不能抢占当前传输。
        if (listening && dispatchActive && !readerModeActive) receiveTag(tag);
    }

    private void receiveTag(Tag tag) {
        // 接管所有标签，只有符合 Mono 特征的标签可以触发感应提示或上传。
        if (!listening || isFinishing() || !foregroundNfcActive() || tag == null) return;
        NfcLink link = NfcLink.from(tag);
        if (link == null || !acceptsTarget(tag)) return;
        getWindow().getDecorView().removeCallbacks(nextPoll);
        getWindow().getDecorView().removeCallbacks(checkAfterHandoff);
        pollF = link.usesF();
        lastTag = tag;
        onForegroundTag(tag);
    }

    final boolean quietTag(Tag tag, int delayMs) {
        try {
            // 切页或蓝牙接管后暂时抑制同一标签的系统分发。
            boolean changed = radio.ignore(tag, delayMs);
            SessionLog.d("NFC 去重 delayMs=" + delayMs + " changed=" + changed);
            return changed;
        } catch (RuntimeException error) {
            SessionLog.e("无法去重 NFC 标签", error);
            return false;
        }
    }

    final Tag quietCurrentTag(int delayMs) {
        return lastTag != null && quietTag(lastTag, delayMs) ? lastTag : null;
    }

    final void holdCurrentTag() {
        if (heldTag == null) heldTag = quietCurrentTag(PAGE_CHANGE_MS);
    }

    final void releaseHeldTag() {
        if (heldTag != null) quietTag(heldTag, 0);
        heldTag = null;
    }

    final Intent protectPageChange(Intent target) {
        // 蓝牙接管时可能已让系统忽略该标签，只在下一页接管后解除一次。
        holdCurrentTag();
        if (heldTag != null) target.putExtra(QUIET_TAG, heldTag);
        heldTag = null;
        return target;
    }

    // 仅内部页面在 ReaderMode 就绪后调用。旧标签只用于解除去重，传输必须等新的回调。
    final void resumeDiscovery(Intent from) {
        if (from == null) return;
        Tag held = from.getParcelableExtra(QUIET_TAG);
        if (held == null) return;
        from.removeExtra(QUIET_TAG);
        quietTag(held, 0);
        // Mono 回到保活时会短暂离场。部分手机在切页后不再派发首次回调，只补一次发现。
        getWindow().getDecorView().postDelayed(checkAfterHandoff, 1200);
    }

    protected void onForegroundTag(Tag tag) {
        SessionLog.d("前台 NFC 标签已接管 activity=" + getClass().getSimpleName()
                + " uid=" + SessionLog.hex(tag.getId()));
    }

    final void openNfcSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NFC_SETTINGS));
        } catch (RuntimeException ex) {
            Toast.makeText(this, "请在系统设置中开启 NFC", Toast.LENGTH_SHORT).show();
        }
    }

    final void showInfo() {
        AlertDialog.Builder info = new AlertDialog.Builder(this)
                .setTitle("EDCBook NFC")
                .setMessage("版本 " + BuildConfig.VERSION_NAME + "\n\n"
                        + "在 Mono 上开启「NFC 推送」。选择文件后，将手机背面贴近 Mono。切换到蓝牙后，手机留在附近即可。\n\n"
                        + "图片可裁剪、旋转或翻转，输出为 480 × 800。\n书籍支持 TXT、EPUB、MOBI、AZW、AZW3、PRC、FB2 和 FB2.ZIP。\n字体支持 BIN、TTF 和 OTF。\n\n"
                        + "在 Mono 上按键可取消上传。重名文件自动加序号。")
                .setPositiveButton("知道了", null);
        if (BuildConfig.DEBUG) {
            info.setNeutralButton("保存日志", (dialog, which) -> {
                try {
                    SessionLog.createDocument(this, SAVE_LOG);
                } catch (RuntimeException error) {
                    Toast.makeText(this, "无法打开日志保存界面", Toast.LENGTH_SHORT).show();
                }
            });
        }
        info.show();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (!BuildConfig.DEBUG || requestCode != SAVE_LOG || resultCode != RESULT_OK
                || data == null || data.getData() == null) return;
        try {
            SessionLog.export(this, data.getData());
            Toast.makeText(this, "日志已保存", Toast.LENGTH_SHORT).show();
        } catch (IOException | SecurityException error) {
            SessionLog.e("日志导出失败", error);
            Toast.makeText(this, "日志保存失败", Toast.LENGTH_LONG).show();
        }
    }
}
