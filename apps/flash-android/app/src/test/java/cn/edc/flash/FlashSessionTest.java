package cn.edc.flash;

import android.content.ContentResolver;
import android.content.Context;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static cn.edc.flash.FlashSession.Stage;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class FlashSessionTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void errorsDoNotExposeShareCodesTokensOrPrivatePaths() {
        String generic = "操作失败，请重试";
        String code = "TEST01";
        assertEquals(generic, FlashSession.safeMessage("download failed for TEST01", code));
        assertEquals(generic, FlashSession.safeMessage("failed https://example.invalid/test", code));
        assertEquals(generic, FlashSession.safeMessage("failed ?captchaToken=example", code));
        assertEquals(generic, FlashSession.safeMessage("/data/user/0/test/cache", code));
        assertEquals("网络超时", FlashSession.safeMessage("网络超时", code));
    }

    @Test public void rejectedShareThenBadFileClearsTargetAndPrivateCache() throws Exception {
        Context context = mock(Context.class);
        ContentResolver resolver = mock(ContentResolver.class);
        UsbManager usb = mock(UsbManager.class);
        Uri uri = mock(Uri.class);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getCacheDir()).thenReturn(temp.getRoot());
        when(context.getSystemService(Context.USB_SERVICE)).thenReturn(usb);
        when(context.getContentResolver()).thenReturn(resolver);
        when(uri.getScheme()).thenReturn("content");
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        JSONObject error = new JSONObject().put("data", new JSONObject().put("errorCode", "REQUEST_SIGNATURE_INVALID"));
        LinkedBlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
        try (MockedStatic<Looper> looper = mockStatic(Looper.class);
             MockedConstruction<Handler> handlers = mockConstruction(Handler.class,
                     (handler, ignored) -> when(handler.post(any())).thenAnswer(call -> events.offer(call.getArgument(0))));
             MockedConstruction<IntentFilter> filters = mockConstruction(IntentFilter.class);
             MockedConstruction<ShareSource> sources = mockConstruction(ShareSource.class, (source, ignored) ->
                     when(source.resolve("TEST01")).thenThrow(new ShareSource.ServiceError(403, error)));
             MockedStatic<UsbLink> links = mockStatic(UsbLink.class)) {
            links.when(() -> UsbLink.list(usb)).thenReturn(Collections.singletonList(mock(UsbLink.Target.class)));
            FlashSession session = new FlashSession(context);
            try {
                session.fetch("TEST01");
                drain(session, events);
                assertTrue(session.offerWebBurn);
                assertNull(session.target);
                session.editCode("TEST02");
                assertFalse(session.offerWebBurn);
                assertFalse(session.error);
                session.fetch("TEST01");
                drain(session, events);
                assertTrue(session.offerWebBurn);
                session.importFile(uri);
                drain(session, events);
                assertEquals(Stage.INPUT, session.stage);
                assertTrue(session.error);
                assertFalse(session.offerWebBurn);
                assertEquals("", session.code);
                assertNull(session.share);
                assertNull(session.image);
                assertNull(session.target);
                assertArrayEquals(new String[0], session.workspace.list());
                verify(usb, never()).openDevice(any());
            } finally {
                session.close();
            }
        }
    }

    private static void drain(FlashSession session, LinkedBlockingQueue<Runnable> events) throws Exception {
        while (session.stage == Stage.FETCH) {
            Runnable event = events.poll(5, TimeUnit.SECONDS);
            assertNotNull("missing main-thread update", event);
            event.run();
        }
    }

    @Test public void attachingRetryingAndReselectingNeverOpenThePort() throws Exception {
        Context context = mock(Context.class);
        UsbManager usb = mock(UsbManager.class);
        UsbDevice device = mock(UsbDevice.class);
        UsbLink.Target port = new UsbLink.Target(device, null);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getCacheDir()).thenReturn(temp.getRoot());
        when(context.getSystemService(Context.USB_SERVICE)).thenReturn(usb);
        when(device.getDeviceName()).thenReturn("test");
        HashMap<String, UsbDevice> devices = new HashMap<>();
        devices.put("test", device);
        when(usb.getDeviceList()).thenReturn(devices);
        when(usb.hasPermission(device)).thenReturn(true);

        try (MockedStatic<Looper> looper = mockStatic(Looper.class);
             MockedConstruction<Handler> handlers = mockConstruction(Handler.class);
             MockedConstruction<IntentFilter> filters = mockConstruction(IntentFilter.class);
             MockedStatic<UsbLink> links = mockStatic(UsbLink.class)) {
            links.when(() -> UsbLink.list(usb)).thenReturn(Collections.singletonList(port));
            FlashSession session = new FlashSession(context);
            try {
                session.image = mock(FirmwareImage.class);
                session.stage = Stage.WAIT_DEVICE;
                session.refreshDevices();
                assertEquals(Stage.CONFIRM, session.stage);
                session.stage = Stage.RETRY;
                session.retry();
                assertEquals(Stage.CONFIRM, session.stage);
                devices.clear();
                session.confirmWrite();
                assertEquals(Stage.CHOOSE_DEVICE, session.stage);
                devices.put("test", device);
                session.chooseDevice(port);
                assertEquals(Stage.CONFIRM, session.stage);
                when(usb.hasPermission(device)).thenReturn(false);
                session.confirmWrite();
                assertEquals(Stage.RETRY, session.stage);
                session.confirmWrite();
                assertEquals(Stage.RETRY, session.stage);
                verify(usb, never()).openDevice(any());
            } finally {
                session.close();
            }
        }
    }
}
