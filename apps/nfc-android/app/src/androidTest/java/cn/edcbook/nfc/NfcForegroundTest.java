package cn.edcbook.nfc;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class NfcForegroundTest extends InstrumentationTestCase {
    // 模拟器不带 NFC。仅替换系统接口，使用实际页面、主线程定时器和生命周期。
    static final class Radio extends NfcRadio {
        volatile Power state;
        final CountDownLatch started = new CountDownLatch(1);
        boolean dispatch;
        boolean reader;
        boolean f;
        boolean overlap;
        final CountDownLatch sawA = new CountDownLatch(1);
        final CountDownLatch restarted = new CountDownLatch(1);
        boolean failReader;
        boolean uncovered;
        int starts;
        int registrations;

        Radio(NfcForegroundActivity page, Power state) {
            super(page);
            this.state = state;
        }

        @Override Power power() { return state; }
        @Override void enableDispatch() { dispatch = true; ++registrations; }
        @Override void disableDispatch() { dispatch = false; }
        @Override void enableReader(boolean pollF, NfcAdapter.ReaderCallback callback) {
            if (reader) overlap = true;
            f = pollF;
            if (!pollF) sawA.countDown();
            if (failReader) throw new IllegalStateException("读卡服务启动中");
            reader = true;
            ++starts;
            started.countDown();
            if (starts == 2) restarted.countDown();
        }
        @Override void disableReader() {
            if (!dispatch) uncovered = true;
            reader = false;
        }
    }

    private NfcForegroundActivity page;
    private Radio radio;
    private File file;

    static Radio attach(NfcForegroundActivity page, NfcRadio.Power power) {
        Radio radio = new Radio(page, power);
        page.onPause();
        try {
            Field field = NfcForegroundActivity.class.getDeclaredField("radio");
            field.setAccessible(true);
            field.set(page, radio);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        } finally {
            page.onResume();
        }
        return radio;
    }

    private void open(Class<? extends NfcForegroundActivity> type, NfcRadio.Power power) throws Throwable {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (type != MainActivity.class) {
            file = File.createTempFile("nfc-test", ".png", getInstrumentation().getTargetContext().getCacheDir());
            Bitmap bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            try (FileOutputStream out = new FileOutputStream(file)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                bitmap.recycle();
            }
            intent.setData(Uri.fromFile(file)).putExtra(UploadActivity.KIND, NfcContentProtocol.KIND_IMAGE_FILE);
        }
        page = (NfcForegroundActivity) getInstrumentation().startActivitySync(intent);
        runTestOnUiThread(() -> radio = attach(page, power));
    }

    @Override protected void tearDown() throws Exception {
        if (page != null) getInstrumentation().runOnMainSync(page::finish);
        getInstrumentation().waitForIdleSync();
        if (file != null) file.delete();
        super.tearDown();
    }

    private String title() {
        ViewGroup content = page.findViewById(android.R.id.content);
        return ((TransferScreen) content.getChildAt(0)).heading.getText().toString();
    }

    private void assertBadge(String description) {
        ArrayList<View> matches = new ArrayList<>();
        page.getWindow().getDecorView().findViewsWithText(matches, description,
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertEquals(1, matches.size());
    }

    public void testSwitchOnWithoutBroadcastAndReturnFromQuickSettings() throws Throwable {
        open(MainActivity.class, NfcRadio.Power.OFF);
        runTestOnUiThread(() -> {
            assertEquals("NFC 已关闭", title());
            assertBadge("NFC 已关闭，打开设置");
            assertFalse(radio.reader);
            radio.state = NfcRadio.Power.ON;
        });
        assertTrue(radio.started.await(3, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertEquals("准备发送", title());
            assertBadge("NFC 已开启，打开设置");
            assertTrue(radio.dispatch);
            assertEquals(1, radio.starts);
            page.onWindowFocusChanged(true);
            assertEquals(1, radio.starts);
            radio.state = NfcRadio.Power.OFF;
            page.onWindowFocusChanged(true);
            assertEquals("NFC 已关闭", title());
            assertFalse(radio.reader);
            radio.state = NfcRadio.Power.ON;
            page.onWindowFocusChanged(true);
            assertEquals("准备发送", title());
            assertTrue(radio.dispatch);
            assertEquals(2, radio.starts);
        });
    }

    public void testSettingsReturnRestoresSelectedUpload() throws Throwable {
        open(UploadActivity.class, NfcRadio.Power.OFF);
        runTestOnUiThread(() -> {
            assertEquals("NFC 已关闭", title());
            page.onPause();
            assertFalse(radio.reader || radio.dispatch);
            radio.state = NfcRadio.Power.ON;
            page.onResume();
            assertTrue(radio.reader && radio.dispatch);
            assertBadge("NFC 已开启，打开设置");
            assertEquals("贴近 Mono", title());
            assertEquals(Uri.fromFile(file), page.getIntent().getData());
        });
    }

    public void testUploadKeepsDispatchAcrossReaderRestart() throws Throwable {
        open(UploadActivity.class, NfcRadio.Power.ON);
        runTestOnUiThread(() -> {
            assertEquals("贴近 Mono", title());
            page.restartReaderMode();
            assertTrue(radio.reader);
            assertEquals(2, radio.starts);
            assertEquals(1, radio.registrations);
            assertFalse(radio.uncovered);
            radio.failReader = true;
            page.restartReaderMode();
            assertTrue(radio.dispatch);
            assertTrue(page.foregroundNfcActive());
            assertEquals("贴近 Mono", title());
            radio.failReader = false;
            page.onWindowFocusChanged(true);
            assertTrue(radio.reader);
        });
        // 模拟编辑页切换后系统迟到的分发，不应重新拉起 Activity 或改变待发送文件。
        PendingIntent pending = radio.dispatchIntent();
        if (android.os.Build.VERSION.SDK_INT >= 31) assertTrue(pending.isBroadcast());
        pending.send(page, 0, new Intent(NfcAdapter.ACTION_TAG_DISCOVERED));
        getInstrumentation().waitForIdleSync();
        runTestOnUiThread(() -> {
            assertFalse(page.isFinishing());
            assertTrue(radio.reader && radio.dispatch);
            assertEquals("贴近 Mono", title());
            assertEquals(Uri.fromFile(file), page.getIntent().getData());
        });
    }

    private TagDiscovery lockUploadTarget() throws Exception {
        Field target = UploadActivity.class.getDeclaredField("selectedId");
        Field discovery = UploadActivity.class.getDeclaredField("discovery");
        target.setAccessible(true);
        discovery.setAccessible(true);
        target.set(page, new byte[]{2, -2, -19, -53, 0, 4, 5, 6});
        return (TagDiscovery) discovery.get(page);
    }

    private void scheduleRecovery(long session, long delayMs) throws Exception {
        Method method = UploadActivity.class.getDeclaredMethod("scheduleReaderRestart", long.class, long.class);
        method.setAccessible(true);
        method.invoke(page, session, delayMs);
    }

    public void testWakeWaitsOnFBeforeSingleRecovery() throws Throwable {
        open(UploadActivity.class, NfcRadio.Power.ON);
        ConnectionBudget budget = new ConnectionBudget();
        budget.startHandshake(1000);
        runTestOnUiThread(() -> {
            try {
                TagDiscovery tags = lockUploadTarget();
                scheduleRecovery(tags.epoch(), budget.readerRestartDelayMs(1000, false));
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        });
        // 覆盖旧的 350ms 强制重启以及空闲时的 A/F 轮询切换。
        assertFalse(radio.restarted.await(5, TimeUnit.SECONDS));
        assertTrue(radio.restarted.await(4, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertTrue(radio.f && radio.reader && radio.dispatch);
            assertEquals(2, radio.starts);
            assertEquals(1, radio.registrations);
            assertFalse(radio.uncovered);
        });
    }

    public void testBleCancelsWakeRecoveryAndRestoresNfcOnFailure() throws Throwable {
        open(UploadActivity.class, NfcRadio.Power.ON);
        Method connected = UploadActivity.class.getDeclaredMethod("onBleConnected", long.class);
        connected.setAccessible(true);
        runTestOnUiThread(() -> {
            try {
                TagDiscovery tags = lockUploadTarget();
                scheduleRecovery(tags.epoch(), 100);
                connected.invoke(page, tags.epoch());
                assertTrue(tags.usingBle());
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        });
        assertFalse(radio.restarted.await(450, TimeUnit.MILLISECONDS));
        runTestOnUiThread(() -> {
            try {
                TagDiscovery tags = lockUploadTarget();
                assertTrue(tags.usingBle() && radio.reader && radio.dispatch);
                scheduleRecovery(tags.epoch(), 350);
                assertFalse(tags.usingBle());
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        });
        assertTrue(radio.restarted.await(2, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertTrue(radio.reader && radio.dispatch && radio.f);
            assertFalse(radio.uncovered);
        });
    }

    public void testDiscoveryAlternatesWithoutDispatchGap() throws Throwable {
        open(MainActivity.class, NfcRadio.Power.ON);
        runTestOnUiThread(() -> assertTrue(radio.f && radio.reader && radio.dispatch));
        assertTrue(radio.sawA.await(4, TimeUnit.SECONDS));
        runTestOnUiThread(() -> {
            assertTrue(radio.reader && radio.dispatch);
            assertFalse(radio.overlap || radio.uncovered);
            assertEquals(1, radio.registrations);
        });
    }

    public void testEditorReleasesBothChannelsWhilePaused() throws Throwable {
        open(ImageEditorActivity.class, NfcRadio.Power.ON);
        runTestOnUiThread(() -> {
            assertTrue(radio.reader && radio.dispatch);
            page.onPause();
            assertFalse(radio.reader || radio.dispatch);
            page.onWindowFocusChanged(true);
            assertFalse(radio.reader || radio.dispatch);
            page.onResume();
            assertTrue(radio.reader && radio.dispatch);
        });
    }
}
