package cn.edc.flash;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.os.Build;
import android.view.WindowManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.widget.TextView;
import org.json.*;

import java.io.Closeable;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** 每次顶层导航都创建新的通道，网页只能请求用户选择，不能指定设备地址或复用上次授权。 */
final class WebUsbSession extends WebMessagePort.WebMessageCallback implements Closeable {
    private final Activity activity;
    private final UsbManager usb;
    private final WebMessagePort channel;
    private final TextView status;
    private final BooleanSupplier onPage;
    private final String action;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile WebSerial serial;
    private UsbLink.Target selected;
    private int choosing, outstanding;
    private AlertDialog dialog;
    private boolean closed;

    WebUsbSession(Activity activity, WebMessagePort channel, TextView status, BooleanSupplier onPage) {
        this.activity = activity;
        this.channel = channel;
        this.status = status;
        this.onPage = onPage;
        usb = activity.getSystemService(UsbManager.class);
        action = activity.getPackageName() + ".WEB_USB." + UUID.randomUUID();
        IntentFilter filter = new IntentFilter(action);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(receiver, filter);
        channel.setWebMessageCallback(this);
    }

    boolean authorized() { return serial != null; }

    @Override public void onMessage(WebMessagePort port, WebMessage message) {
        String data = message.getData();
        if (closed || activity.isFinishing() || data == null || data.length() > 24576) return;
        if (!onPage.getAsBoolean()) { close(); return; }
        try {
            JSONObject request = new JSONObject(data);
            int id = request.getInt("id");
            String op = request.getString("op");
            if (id <= 0) return;
            if (op.equals("choose")) {
                if (choosing != 0 || !activity.hasWindowFocus()) {
                    reply(id, null, "NotAllowedError", "请在当前页面选择串口");
                    return;
                }
                choosing = id;
                choose(request.optJSONArray("filters"));
            } else if (op.equals("forget")) {
                release();
                reply(id, true, null, null);
            } else if (serial == null) {
                reply(id, null, "NotAllowedError", "请先选择并授权 USB 串口");
            } else if (outstanding >= 16) {
                reply(id, null, "NetworkError", "串口忙");
            } else {
                WebSerial current = serial;
                outstanding++;
                io.execute(() -> transfer(current, id, op, request));
            }
        } catch (JSONException ignored) { /* 不接受非协议消息。 */ }
    }

    private void transfer(WebSerial current, int id, String op, JSONObject request) {
        try {
            if (serial != current) throw new IOException();
            Object value = current.execute(op, request);
            boolean open = current.isOpen();
            activity.runOnUiThread(() -> {
                outstanding--;
                if (current != serial) { reply(id, null, "NetworkError", "串口已断开"); return; }
                if (op.equals("open") || op.equals("close")) {
                    status.setText(open ? R.string.web_active : R.string.web_authorized);
                }
                reply(id, value, null, null);
            });
        } catch (IOException | JSONException | RuntimeException error) {
            activity.runOnUiThread(() -> {
                outstanding--;
                reply(id, null, "NetworkError", "USB 串口操作失败，请检查连接");
            });
        }
    }

    private void reply(int id, Object value, String errorName, String error) {
        if (closed || activity.isFinishing()) return;
        try {
            JSONObject response = new JSONObject().put("id", id).put("value", value)
                    .put("name", errorName).put("error", error);
            channel.postMessage(new WebMessage(response.toString()));
        } catch (JSONException | IllegalStateException ignored) { close(); }
    }

    static boolean matches(JSONArray filters, int vid, int pid) {
        if (filters == null || filters.length() == 0) return true;
        for (int i = 0; i < filters.length(); i++) {
            JSONObject filter = filters.optJSONObject(i);
            if (filter != null && filter.optInt("usbVendorId", -1) == vid
                    && filter.optInt("usbProductId", pid) == pid) return true;
        }
        return false;
    }

    private void choose(JSONArray filters) {
        if (closed || choosing == 0 || activity.isFinishing()) return;
        if (!onPage.getAsBoolean()) { cancel(); return; }
        List<UsbLink.Target> choices = UsbLink.list(usb);
        choices.removeIf(t -> !matches(filters, t.device.getVendorId(), t.device.getProductId()));
        int id = choosing;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(R.string.choose_port)
                .setOnCancelListener(d -> cancel()).setNegativeButton(android.R.string.cancel, (d, w) -> cancel());
        if (choices.isEmpty()) {
            builder.setMessage(R.string.web_usb_missing)
                    .setPositiveButton(R.string.web_rescan, (d, w) -> choose(filters));
        } else {
            String[] labels = new String[choices.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = choices.get(i).label();
            builder.setItems(labels, (d, i) -> {
                if (authorized()) {
                    release();
                    reply(0, null, "NetworkError", "重新选择串口");
                }
                selected = choices.get(i);
                if (usb.hasPermission(selected.device)) confirm();
                else {
                    Intent grant = new Intent(action).setPackage(activity.getPackageName()).putExtra("id", id);
                    PendingIntent token = PendingIntent.getBroadcast(activity, id, grant,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                    try { usb.requestPermission(selected.device, token); }
                    catch (RuntimeException ex) { cancel(); }
                }
            });
        }
        dialog = builder.show();
    }

    private boolean present(UsbLink.Target target) {
        if (target == null) return false;
        UsbDevice device = usb.getDeviceList().get(target.device.getDeviceName());
        return device != null && device.getDeviceId() == target.device.getDeviceId()
                && device.getVendorId() == target.device.getVendorId() && device.getProductId() == target.device.getProductId();
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed || activity.isFinishing()) return;
            if (action.equals(intent.getAction())) {
                if (choosing != 0 && intent.getIntExtra("id", -1) == choosing) confirm();
            } else if (selected != null && !present(selected)) {
                if (dialog != null) dialog.dismiss();
                cancel();
                release();
                status.setText(R.string.disconnected);
                reply(0, null, "NetworkError", "串口已断开");
            }
        }
    };

    private void confirm() {
        if (!present(selected) || !usb.hasPermission(selected.device) || !onPage.getAsBoolean()) { cancel(); return; }
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.web_usb_confirm)
                .setMessage(activity.getString(R.string.web_usb_warning, selected.label()))
                .setOnCancelListener(d -> cancel()).setNegativeButton(android.R.string.cancel, (d, w) -> cancel())
                .setPositiveButton(R.string.web_allow, (d, w) -> grant()).show();
    }

    private void grant() {
        UsbLink.Target target = selected;
        if (closed || choosing == 0 || !present(target) || !usb.hasPermission(target.device)
                || !onPage.getAsBoolean()) { cancel(); return; }
        serial = new WebSerial(() -> {
            if (!present(target) || !usb.hasPermission(target.device)) throw new IOException();
            return new UsbLink(usb, target);
        });
        try {
            JSONObject info = new JSONObject().put("usbVendorId", target.device.getVendorId())
                    .put("usbProductId", target.device.getProductId());
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            status.setText(R.string.web_authorized);
            reply(choosing, info, null, null);
            choosing = 0;
        } catch (JSONException e) { release(); cancel(); }
    }

    private void cancel() {
        if (choosing == 0) return;
        if (!authorized()) selected = null;
        reply(choosing, null, "NotFoundError", "未选择或未授权 USB 串口");
        choosing = 0;
    }

    private void release() {
        WebSerial previous = serial;
        serial = null;
        selected = null;
        if (previous != null) {
            io.execute(previous::close);
            activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            status.setText(R.string.web_select);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (dialog != null) dialog.dismiss();
        activity.unregisterReceiver(receiver);
        release();
        io.shutdown();
        channel.close();
    }
}
