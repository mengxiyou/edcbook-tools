package cn.edcbook.nfc;

import java.io.IOException;

final class NfcBleTransport {
    private volatile BleTransferManager activeManager;

    void send(UploadActivity activity, NfcContentProtocol.Channel nfc, NfcContentProtocol.Content content,
                     NfcContentProtocol.Trace trace, Runnable confirmed,
                     NfcContentProtocol.Progress progress) throws IOException, InterruptedException {
        BleTransferManager manager = new BleTransferManager(activity);
        activeManager = manager;
        try {
            manager.checkAvailable();
            NfcContentProtocol.BleInfo info = NfcContentProtocol.bleBootstrap(nfc, content, trace);
            manager.connect(info);
            if (confirmed != null) confirmed.run();
            long start = System.nanoTime();
            BleTransferSession.send(content, manager, progress, trace);
            long elapsedMs = Math.max(1, (System.nanoTime() - start) / 1000000L);
            if (trace != null) trace.log("BLE 已提交 bytes=" + content.length + " elapsedMs=" + elapsedMs
                    + " transferred=" + manager.transferredBytes() + " Bps="
                    + manager.transferredBytes() * 1000L / elapsedMs);
        } finally {
            manager.close();
            activeManager = null;
        }
    }

    void requestAbort() {
        BleTransferManager manager = activeManager;
        if (manager != null) manager.requestAbort();
    }

    void closeActive() {
        BleTransferManager manager = activeManager;
        if (manager != null) manager.close();
    }
}
