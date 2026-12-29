package cn.edc.flash;

import android.hardware.usb.*;
import com.hoho.android.usbserial.driver.*;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

final class UsbLink implements WebSerial.Port {
    static final class Target {
        final UsbDevice device;
        final UsbSerialPort port;

        Target(UsbDevice device, UsbSerialPort port) { this.device = device; this.port = port; }
        boolean stickyBridge() { return device.getVendorId() == 0x1A86 && device.getProductId() == 0x55D3; }
        String label() {
            String name = stickyBridge() ? "CH343 · Sticky 兼容" : device.getProductName();
            if (name == null || name.trim().isEmpty()) name = "USB 串口";
            return String.format(Locale.ROOT, "%s  ·  %04X:%04X  ·  #%d/%d", name,
                    device.getVendorId(), device.getProductId(), device.getDeviceId(), port.getPortNumber() + 1);
        }
    }

    static List<Target> list(UsbManager manager) {
        List<Target> targets = new ArrayList<>();
        UsbSerialProber prober = UsbSerialProber.getDefaultProber();
        for (UsbDevice d : manager.getDeviceList().values()) {
            UsbSerialDriver driver;
            if (d.getVendorId() == 0x1A86 && d.getProductId() == 0x55D3)
                driver = new CdcAcmSerialDriver(d); // CH343P uses CDC line coding and line state
            else driver = prober.probeDevice(d);
            if (driver != null) for (UsbSerialPort p : driver.getPorts()) targets.add(new Target(d, p));
        }
        targets.sort(Comparator.comparingInt((Target t) -> t.device.getDeviceId())
                .thenComparingInt(t -> t.port.getPortNumber()));
        return targets;
    }

    private final Target target;
    private final UsbDeviceConnection connection;
    UsbLink(UsbManager manager, Target target) throws IOException {
        this.target = target;
        connection = manager.openDevice(target.device);
        if (connection == null) throw new IOException("无法打开 USB 设备，请重新连接并授权");
        try { target.port.open(connection); }
        catch (IOException | RuntimeException e) { connection.close(); throw e; }
    }
    public boolean usbJtag() {
        return target.device.getVendorId() == 0x303A && target.device.getProductId() == 0x1001;
    }
    public void baud(int rate) throws IOException {
        target.port.setParameters(rate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
    }
    public void dtr(boolean asserted) throws IOException { target.port.setDTR(asserted); }
    public void rts(boolean asserted) throws IOException { target.port.setRTS(asserted); }
    public JSONObject signals() throws IOException, JSONException {
        return new JSONObject().put("clearToSend", target.port.getCTS())
                .put("dataSetReady", target.port.getDSR()).put("ringIndicator", target.port.getRI())
                .put("dataCarrierDetect", target.port.getCD());
    }
    public int read(byte[] bytes, int ms) throws IOException { return target.port.read(bytes, ms); }
    public void write(byte[] bytes, int ms) throws IOException { target.port.write(bytes, ms); }
    public void close() {
        try { target.port.close(); } catch (IOException ignored) { }
        finally { connection.close(); }
    }
}
