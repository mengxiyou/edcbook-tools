package cn.edcbook.nfc;

import android.nfc.Tag;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** 只在同一次前台会话内使用系统新派发的标签。 */
final class TagDiscovery {
    private long epoch;
    private boolean active;
    private Tag latest;
    private boolean bleActive;

    synchronized long resume() {
        active = true;
        bleActive = false;
        latest = null;
        return ++epoch;
    }

    synchronized void pause() {
        active = false;
        bleActive = false;
        latest = null;
        ++epoch;
        notifyAll();
    }

    synchronized long epoch() { return epoch; }
    synchronized boolean active(long session) { return active && epoch == session; }
    synchronized Tag current() { return latest; }

    // 只有蓝牙已连通后才交接。传输中收到的标签不可留给掉线续传。
    synchronized boolean beginBle(long session) {
        if (!active(session)) return false;
        bleActive = true;
        latest = null;
        return true;
    }

    synchronized boolean usingBle() { return bleActive; }

    synchronized void resumeNfc(long session) {
        if (active(session)) bleActive = false;
    }

    synchronized boolean found(long session, Tag tag) {
        if (!active(session) || bleActive || tag == null) return false;
        latest = tag;
        notifyAll();
        return true;
    }

    synchronized void discard(Tag used) {
        if (latest == used) latest = null;
    }

    synchronized Tag await(long session, byte[] uid, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (active(session)) {
            if (latest != null && Arrays.equals(uid, latest.getId())) return latest;
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) break;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return null;
    }
}
