package cn.edcbook.nfc;

final class ConnectionBudget {
    static final int MAX_STALLED_ATTEMPTS = 6;
    static final long HANDSHAKE_TIMEOUT_MS = 30000;
    // 关机接收会重启一次，实机约 5.5 秒后可再次握手。只推迟强制重启读卡，不阻塞标签回调。
    private static final long WAKE_DISCOVERY_MS = 6500;
    private static final long READER_RECOVERY_MS = 350;
    private int connections;
    private int stalled;
    private int handshakeRetries;
    private long handshakeStartedMs = -1;

    int nextConnection() {
        return ++connections;
    }

    void startHandshake(long nowMs) {
        if (handshakeStartedMs < 0) handshakeStartedMs = nowMs;
    }

    long readerRestartDelayMs(long nowMs, boolean transferring) {
        if (transferring || handshakeStartedMs < 0) return READER_RECOVERY_MS;
        // 重试共用首次握手的起点，坏标签反复出现时不能无限延后恢复。
        return Math.max(READER_RECOVERY_MS, WAKE_DISCOVERY_MS - (nowMs - handshakeStartedMs));
    }

    boolean failed(boolean progressed, boolean transferStarted, long nowMs) {
        if (!transferStarted) {
            ++handshakeRetries;
            return handshakeExpired(nowMs, false);
        }
        stalled = progressed ? 0 : stalled + 1;
        return stalled >= MAX_STALLED_ATTEMPTS;
    }

    boolean handshakeExpired(long nowMs, boolean transferStarted) {
        return !transferStarted && handshakeStartedMs >= 0
                && nowMs - handshakeStartedMs >= HANDSHAKE_TIMEOUT_MS;
    }

    long remainingHandshakeMs(long nowMs, boolean transferStarted) {
        if (transferStarted || handshakeStartedMs < 0) return Long.MAX_VALUE;
        return Math.max(0, HANDSHAKE_TIMEOUT_MS - (nowMs - handshakeStartedMs));
    }

    int stalledAttempts() {
        return stalled;
    }

    int handshakeRetries() {
        return handshakeRetries;
    }
}
