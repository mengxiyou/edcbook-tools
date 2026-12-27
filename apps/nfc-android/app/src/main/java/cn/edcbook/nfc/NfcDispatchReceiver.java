package cn.edcbook.nfc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.nfc.NfcAdapter;
import android.nfc.Tag;

import java.lang.ref.WeakReference;

/** 系统前台分发与页面生命周期均在主线程执行。迟到的分发不会再启动 Activity。 */
public final class NfcDispatchReceiver extends BroadcastReceiver {
    private static WeakReference<NfcForegroundActivity> foreground = new WeakReference<>(null);

    static void attach(NfcForegroundActivity owner) {
        foreground = new WeakReference<>(owner);
    }

    static void detach(NfcForegroundActivity owner) {
        if (foreground.get() == owner) foreground.clear();
    }

    @Override public void onReceive(Context context, Intent intent) {
        NfcForegroundActivity owner = foreground.get();
        if (owner == null) return;
        Tag tag = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG);
        if (tag != null) owner.onDispatchedTag(tag);
    }
}
