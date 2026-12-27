package cn.edcbook.nfc;

import android.app.PendingIntent;
import android.content.Intent;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.os.Build;
import android.os.Bundle;

/** 系统 NFC 接口。所有前台页面共用相同的标签分发策略。 */
class NfcRadio {
    enum Power { UNSUPPORTED, OFF, ON }

    private static final int READER_FLAGS = NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
            | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS;
    // 推送等待落盘和蓝牙就绪时每 150ms 查询一次。避免系统在查询间隙重选 NFC-F。
    private static final int F_PRESENCE_CHECK_MS = 600;
    private final NfcForegroundActivity owner;
    private NfcAdapter adapter;

    NfcRadio(NfcForegroundActivity owner) {
        this.owner = owner;
    }

    Power power() {
        if (adapter == null) adapter = NfcAdapter.getDefaultAdapter(owner);
        if (adapter == null) return Power.UNSUPPORTED;
        return adapter.isEnabled() ? Power.ON : Power.OFF;
    }

    PendingIntent dispatchIntent() {
        // 系统分发可能晚于切页。只通知当前前台，不能把已经离开的首页或编辑页重新置顶。
        Intent target = new Intent(owner, NfcDispatchReceiver.class);
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        return PendingIntent.getBroadcast(owner, 0, target, flags);
    }

    void enableDispatch() {
        adapter.enableForegroundDispatch(owner, dispatchIntent(), null, null);
        NfcDispatchReceiver.attach(owner);
    }

    void disableDispatch() {
        NfcDispatchReceiver.detach(owner);
        adapter.disableForegroundDispatch(owner);
    }

    void enableReader(boolean pollF, NfcAdapter.ReaderCallback callback) {
        int technology = pollF ? NfcAdapter.FLAG_READER_NFC_F : NfcAdapter.FLAG_READER_NFC_A;
        Bundle options = null;
        if (pollF) {
            options = new Bundle();
            options.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, F_PRESENCE_CHECK_MS);
        }
        adapter.enableReaderMode(owner, callback, READER_FLAGS | technology, options);
    }

    void disableReader() {
        adapter.disableReaderMode(owner);
    }

    boolean ignore(Tag tag, int delayMs) {
        return adapter != null && adapter.ignore(tag, delayMs, null, null);
    }
}
