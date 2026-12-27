package cn.edcbook.nfc;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.os.PowerManager;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** 仅由主机在核对手机和 Mono 后点名执行。使用真实上传页和系统读卡器。 */
@SuppressWarnings("deprecation")
public final class MonoTransferTest extends InstrumentationTestCase {
    public void testSendBook() throws Throwable {
        InstrumentationTestRunner runner = (InstrumentationTestRunner) getInstrumentation();
        Context context = runner.getTargetContext();
        assertEquals("cn.edcbook.nfc.e2e", context.getPackageName());
        String runId = runner.getArguments().getString("monoRun");
        assertTrue("请通过主机双设备检查启动", runId != null && runId.matches("[0-9a-f]{16}"));
        assertTrue("请点亮手机", context.getSystemService(PowerManager.class).isInteractive());
        assertFalse("请解锁手机", context.getSystemService(KeyguardManager.class).isKeyguardLocked());
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        assertTrue("请开启 NFC", adapter != null && adapter.isEnabled());

        File sample = new File(context.getCacheDir(), "EDC_E2E_" + runId + ".txt");
        assertTrue(sample.createNewFile());
        try {
            CRC32 crc = new CRC32();
            try (FileOutputStream out = new FileOutputStream(sample)) {
                for (int i = 0; i < 64; ++i) {
                    byte[] line = ("EDCBook 贴卡回归 " + runId + " / " + i + "\n")
                            .getBytes(StandardCharsets.UTF_8);
                    out.write(line);
                    crc.update(line);
                }
            }
            assertTrue(sample.length() > NfcContentProtocol.MAX_CHUNK
                    && sample.length() <= NfcContentProtocol.BLE_THRESHOLD_BYTES);
            Intent intent = new Intent(context, UploadActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .setData(Uri.fromFile(sample))
                    .putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_BOOK);
            UploadActivity page = (UploadActivity) runner.startActivitySync(intent);
            try {
                awaitCompletion(page);
                String trace = SessionLog.snapshot();
                int begin = trace.lastIndexOf("bytes=" + sample.length() + " crc=0x"
                        + Long.toHexString(crc.getValue()) + " name=" + sample.getName());
                assertTrue("未收到本次测试文件的提交确认",
                        begin >= 0 && trace.indexOf("RX COMMIT OK", begin) > begin);
            } finally {
                runner.runOnMainSync(page::finish);
                runner.waitForIdleSync();
            }
        } finally {
            assertTrue("未清除手机测试文件", sample.delete());
        }
    }

    private void awaitCompletion(UploadActivity page) throws Throwable {
        // 在主线程读取页面状态，避免把进度达到 100% 当成已保存。
        Field finished = UploadActivity.class.getDeclaredField("finished");
        Field failed = UploadActivity.class.getDeclaredField("failed");
        finished.setAccessible(true);
        failed.setAccessible(true);
        boolean[] done = {false};
        long deadline = SystemClock.elapsedRealtime() + 180_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            runTestOnUiThread(() -> {
                try {
                    done[0] = finished.getBoolean(page);
                    assertFalse("上传失败", failed.getBoolean(page));
                    assertTrue("上传页提前关闭", done[0] || !(page.isFinishing() || page.isDestroyed()));
                } catch (IllegalAccessException error) {
                    throw new AssertionError(error);
                }
            });
            if (done[0]) return;
            SystemClock.sleep(200);
        }
        fail("等待贴卡或设备提交超时");
    }
}
