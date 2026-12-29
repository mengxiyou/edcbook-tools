package cn.edc.flash;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.util.Base64;

/** 一个已获本次授权的串口。所有调用在同一 I/O 线程按顺序执行。 */
final class WebSerial implements Closeable {
    interface Port extends EspFlasher.Port, Closeable {
        JSONObject signals() throws IOException, JSONException;
    }
    interface Opener { Port open() throws IOException; }
    private final Opener opener;
    private final byte[] buffer = new byte[16384];
    private Port port;

    WebSerial(Opener opener) { this.opener = opener; }

    boolean isOpen() { return port != null; }

    Object execute(String operation, JSONObject request) throws IOException, JSONException {
        if (operation.equals("open")) {
            int baud = request.getInt("baudRate");
            if (port != null || baud <= 0 || baud > 4000000) throw new IOException();
            port = opener.open();
            try { port.baud(baud); }
            catch (IOException | RuntimeException e) { close(); throw e; }
            return true;
        }
        if (operation.equals("close")) { close(); return true; }
        if (port == null) throw new IOException();
        switch (operation) {
            case "setSignals":
                if (request.has("dataTerminalReady")) port.dtr(request.getBoolean("dataTerminalReady"));
                if (request.has("requestToSend")) port.rts(request.getBoolean("requestToSend"));
                return true;
            case "getSignals":
                return port.signals();
            case "read":
                // 短轮询让出队列，允许写入、切波特率和关闭。
                int count = port.read(buffer, 20);
                if (count == 0) return "";
                if (count < 0 || count > buffer.length) throw new IOException();
                return Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(buffer, count));
            case "write":
                String data = request.getString("data");
                if (data.isEmpty() || data.length() > 21848) throw new IOException();
                byte[] bytes = Base64.getDecoder().decode(data);
                if (bytes.length > buffer.length) throw new IOException();
                port.write(bytes, 10000);
                return true;
            default: throw new IOException();
        }
    }

    @Override public void close() {
        if (port != null) {
            try { port.close(); } catch (IOException ignored) { }
            port = null;
        }
    }
}
