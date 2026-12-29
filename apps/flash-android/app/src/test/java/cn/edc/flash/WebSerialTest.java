package cn.edc.flash;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.Base64;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public final class WebSerialTest {
    @Test public void onlyRequestedUsbDevicesAreOffered() throws Exception {
        JSONArray filters = new JSONArray().put(new JSONObject().put("usbVendorId", 0x303a))
                .put(new JSONObject().put("usbVendorId", 0x1a86).put("usbProductId", 0x55d3));
        assertTrue(WebUsbSession.matches(filters, 0x303a, 0x1001));
        assertTrue(WebUsbSession.matches(filters, 0x1a86, 0x55d3));
        assertFalse(WebUsbSession.matches(filters, 0x1a86, 0x7523));
        assertFalse(WebUsbSession.matches(filters, 0, 0));
        assertTrue(WebUsbSession.matches(new JSONArray(), 0x303a, 0x1001));
    }

    @Test public void requiresOpenSupportsResetAndReopensAtNewBaud() throws Exception {
        WebSerial.Port port = mock(WebSerial.Port.class);
        JSONObject empty = new JSONObject();
        JSONObject args = new JSONObject().put("baudRate", 1500000);
        try (WebSerial link = new WebSerial(() -> port)) {
            assertThrows(IOException.class, () -> link.execute("write", empty));
            assertThrows(IOException.class, () -> link.execute("open", new JSONObject().put("baudRate", 0)));
            verifyNoInteractions(port);
            link.execute("open", args);
            verify(port).baud(1500000);
            assertThrows(IOException.class, () -> link.execute("open", args));
            link.execute("setSignals", new JSONObject().put("dataTerminalReady", false).put("requestToSend", true));
            verify(port).dtr(false);
            verify(port).rts(true);
            link.execute("close", empty);
            assertFalse(link.isOpen());
            assertThrows(IOException.class, () -> link.execute("read", empty));
            link.execute("open", args.put("baudRate", 115200));
            verify(port).baud(115200);
        }
        verify(port, times(2)).close();
    }

    @Test public void exactBytesAndBoundsOnBothStreams() throws Exception {
        WebSerial.Port port = mock(WebSerial.Port.class);
        byte[] data = new byte[16384];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        String payload = Base64.getEncoder().encodeToString(data);
        when(port.read(any(), anyInt())).thenReturn(0).thenAnswer(call -> {
            System.arraycopy(data, 0, call.getArgument(0), 0, data.length);
            return data.length;
        }).thenReturn(-1);
        try (WebSerial link = new WebSerial(() -> port)) {
            link.execute("open", new JSONObject().put("baudRate", 921600));
            assertEquals("", link.execute("read", new JSONObject()));
            assertEquals(payload, link.execute("read", new JSONObject()));
            assertThrows(IOException.class, () -> link.execute("read", new JSONObject()));
            link.execute("write", new JSONObject().put("data", payload));
            verify(port).write(eq(data), anyInt());
            assertThrows(IOException.class, () -> link.execute("write", new JSONObject().put("data",
                    Base64.getEncoder().encodeToString(new byte[16385]))));
            assertThrows(IOException.class, () -> link.execute("unsupported", new JSONObject()));
            verify(port, times(1)).write(any(), anyInt());
        }
    }

    @Test public void badBaudClosesTheNewPort() throws Exception {
        WebSerial.Port port = mock(WebSerial.Port.class);
        doThrow(new IOException()).when(port).baud(anyInt());
        try (WebSerial link = new WebSerial(() -> port)) {
            assertThrows(IOException.class, () -> link.execute("open", new JSONObject().put("baudRate", 1500000)));
            assertFalse(link.isOpen());
        }
        verify(port).close();
    }
}
