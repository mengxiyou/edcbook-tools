package cn.edc.flash;

import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Main-thread state survives Activity recreation; USB and network I/O share a single worker. */
final class FlashSession {
    enum Stage { INPUT, CHOOSE_DEVICE, FETCH, CAPTCHA, WAIT_DEVICE, PERMISSION, CONFIRM, FLASH, RETRY, DONE }

    final Context context;
    final UsbManager usb;
    private final ShareSource source = new ShareSource();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String permissionAction;
    final File workspace;
    Stage stage = Stage.INPUT;
    String code = "", message = "";
    int percent = -1;
    boolean error, offerWebBurn;
    ShareSource.Share share;
    LocalFirmware local;
    FirmwareImage image;
    JSONObject challenge;
    List<UsbLink.Target> targets = Collections.emptyList();
    UsbLink.Target target;
    Runnable changed;
    private volatile boolean closed;
    private int permissionRequest;
    private static boolean cacheChecked;

    FlashSession(Context context) {
        this.context = context.getApplicationContext();
        usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        // A killed process may have left an interrupted download in app-private cache.
        if (!cacheChecked) {
            cacheChecked = true;
            File[] stale = context.getCacheDir().listFiles(f -> f.isDirectory()
                    && f.getName().matches("share-[a-f0-9-]{36}"));
            if (stale != null) for (File dir : stale) clearFiles(dir);
        }
        workspace = new File(context.getCacheDir(), "share-" + UUID.randomUUID());
        permissionAction = context.getPackageName() + ".USB_GRANT." + UUID.randomUUID();
        IntentFilter filter = new IntentFilter(permissionAction);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) this.context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else this.context.registerReceiver(receiver, filter);
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (closed) return;
            if (permissionAction.equals(intent.getAction())) {
                if (stage != Stage.PERMISSION || intent.getIntExtra("request", -1) != permissionRequest) return;
                if (!present(target)) targetDisconnected();
                else if (!usb.hasPermission(target.device)) state(Stage.RETRY, "未获得 USB 授权，重试时请允许访问", true);
                else requestConfirmation();
            } else refreshDevices();
        }
    };

    private boolean present(UsbLink.Target t) {
        if (t == null) return false;
        UsbDevice d = usb.getDeviceList().get(t.device.getDeviceName());
        return d != null && d.getDeviceId() == t.device.getDeviceId()
                && d.getVendorId() == t.device.getVendorId() && d.getProductId() == t.device.getProductId();
    }

    void refreshDevices() {
        targets = UsbLink.list(usb);
        if (stage == Stage.WAIT_DEVICE) routeImage();
        else if ((stage == Stage.PERMISSION || stage == Stage.CONFIRM) && !present(target)) targetDisconnected();
        else signal();
    }

    private void targetDisconnected() {
        target = null;
        targets = UsbLink.list(usb);
        state(Stage.CHOOSE_DEVICE, "原设备已断开，请重新选择", true);
    }

    private void state(Stage next, String text, boolean failed) {
        stage = next;
        message = text;
        error = failed;
        percent = -1;
        signal();
    }
    void signal() { if (!closed && changed != null) changed.run(); }

    private void progress(String text, int value) {
        main.post(() -> {
            if (closed) return;
            message = text;
            percent = value;
            signal();
        });
    }

    private interface Job { void run() throws Exception; }
    static String safeMessage(String detail, String shareCode) {
        if (detail == null || detail.trim().isEmpty() || detail.contains("://")
                || detail.contains("captchaToken") || detail.contains("/data/")
                || (shareCode.length() >= 6 && detail.contains(shareCode))) {
            return "操作失败，请重试";
        }
        return detail;
    }

    private void launch(Job job, Stage failureStage) {
        final String requested = code;
        worker.execute(() -> {
            try { job.run(); }
            catch (Exception e) {
                String detail = e.getLocalizedMessage();
                if (e instanceof org.json.JSONException) detail = "M5Burner 返回的数据格式无效";
                if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException)
                    detail = "无法连接服务器，请检查网络";
                if (failureStage == Stage.INPUT && e instanceof java.net.SocketTimeoutException)
                    detail = "网络超时，请重试";
                String human = safeMessage(detail, requested);
                boolean needsOfficial = e instanceof ShareSource.ServiceError
                        && ((ShareSource.ServiceError) e).requiresOfficialClient() && ShareSource.webCode(requested);
                main.post(() -> {
                    if (closed) return;
                    if (failureStage == Stage.INPUT) {
                        share = null;
                        challenge = null;
                        target = null;
                        offerWebBurn = needsOfficial;
                    }
                    state(failureStage, human, true);
                });
            } finally {
                if (closed) clearFiles(workspace);
            }
        });
    }

    void editCode(String value) {
        if (stage != Stage.INPUT || value.trim().equals(code)) return;
        code = value.trim();
        offerWebBurn = false;
        if (error) state(Stage.INPUT, "", false);
    }

    void fetch(String input) {
        if (stage != Stage.INPUT) return;
        offerWebBurn = false;
        code = input.trim();
        if (!ShareSource.validCode(code)) {
            state(Stage.INPUT, code.isEmpty() ? "请输入分享码" : code.length() > 128
                    ? "分享码最长 128 位" : "分享码仅支持字母、数字、- 和 _", true);
            return;
        }
        targets = UsbLink.list(usb);
        target = targets.size() == 1 ? targets.get(0) : null;
        if (targets.size() > 1) state(Stage.CHOOSE_DEVICE, "", false);
        else beginDownload();
    }

    private void beginDownload() {
        final String requested = code;
        state(Stage.FETCH, "解析分享码", false);
        launch(() -> prepare(source.resolve(requested), null, null), Stage.INPUT);
    }

    void importFile(Uri uri) {
        if (closed || stage != Stage.INPUT) return;
        offerWebBurn = false;
        code = "";
        target = null;
        state(Stage.FETCH, "读取本地固件", false);
        launch(() -> prepare(null, null, uri), Stage.INPUT);
    }

    private void prepare(ShareSource.Share remote, String token, Uri document) throws Exception {
        if (!workspace.isDirectory() && !workspace.mkdirs()) throw new IOException("无法创建固件缓存");
        File tmp = File.createTempFile("firmware-", ".bin", workspace);
        boolean kept = false;
        try {
            LocalFirmware selected;
            if (remote == null) {
                selected = LocalFirmware.read(context.getContentResolver(), document, tmp, this::progress);
            } else {
                selected = null;
                progress("下载固件", -1);
                try { source.download(remote, token, tmp, this::progress); }
                catch (ShareSource.ServiceError ex) {
                    if (!ex.captcha() || remote.firmwareId.isEmpty()) throw ex;
                    requestChallenge(remote);
                    return;
                }
            }
            progress("校验固件", -1);
            FirmwareImage ready = FirmwareImage.inspect(tmp);
            kept = true;
            main.post(() -> {
                if (closed) { tmp.delete(); return; }
                share = remote;
                local = selected;
                image = ready;
                challenge = null;
                targets = UsbLink.list(usb);
                routeImage();
            });
        } finally { if (!kept) tmp.delete(); }
    }

    private void requestChallenge(ShareSource.Share remote) throws Exception {
        JSONObject next = source.challenge(remote);
        if (next.optInt("width") <= 0 || next.optInt("height") <= 0 || next.optInt("targetCount") <= 0
                || !next.optString("captchaImage").startsWith("data:image/")) throw new IOException("下载验证图片无效");
        main.post(() -> {
            if (closed) return;
            share = remote;
            challenge = next;
            state(Stage.CAPTCHA, "", false);
        });
    }
    void solve(JSONArray clicks) {
        if (stage != Stage.CAPTCHA) return;
        final ShareSource.Share remote = share;
        final JSONObject current = challenge;
        state(Stage.FETCH, "核对点选顺序", false);
        launch(() -> {
            String token;
            try { token = source.verify(current, clicks); }
            catch (ShareSource.ServiceError e) {
                if (!e.captcha()) throw e;
                requestChallenge(remote);
                return;
            }
            prepare(remote, token, null);
        }, Stage.INPUT);
    }
    void refreshChallenge() {
        if (stage != Stage.CAPTCHA) return;
        final ShareSource.Share remote = share;
        state(Stage.FETCH, "刷新验证图", false);
        launch(() -> requestChallenge(remote), Stage.INPUT);
    }

    void chooseDevice(UsbLink.Target chosen) {
        if (stage != Stage.CHOOSE_DEVICE) return;
        if (!present(chosen)) { targetDisconnected(); return; }
        target = chosen;
        if (image == null) beginDownload();
        else authorize();
    }

    void retry() {
        if (stage != Stage.RETRY) return;
        targets = UsbLink.list(usb);
        routeImage();
    }

    private void routeImage() {
        if (target == null && targets.size() == 1) target = targets.get(0);
        if (target != null) authorize();
        else state(targets.isEmpty() ? Stage.WAIT_DEVICE : Stage.CHOOSE_DEVICE, "", false);
    }

    private void authorize() {
        if (!present(target)) { targetDisconnected(); return; }
        try {
            if (usb.hasPermission(target.device)) { requestConfirmation(); return; }
            int request = ++permissionRequest;
            Intent intent = new Intent(permissionAction).setPackage(context.getPackageName()).putExtra("request", request);
            PendingIntent callback = PendingIntent.getBroadcast(context, request, intent,
                    PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
            state(Stage.PERMISSION, "等待 USB 授权", false);
            usb.requestPermission(target.device, callback);
        } catch (RuntimeException e) { state(Stage.RETRY, "USB 授权失败，请重新连接设备后重试", true); }
    }

    private void requestConfirmation() {
        state(Stage.CONFIRM, "请核对固件和目标串口", false);
    }

    // USB 授权只允许访问设备。每一次写入（含重试）均由前台确认按钮发起。
    void confirmWrite() {
        if (closed || stage != Stage.CONFIRM || image == null) return;
        if (!present(target)) { targetDisconnected(); return; }
        if (!usb.hasPermission(target.device)) {
            state(Stage.RETRY, "USB 授权已失效，请重新授权", true);
            return;
        }
        final UsbLink.Target selected = target;
        final FirmwareImage selectedImage = image;
        state(Stage.FLASH, "打开 USB 串口", false);
        launch(() -> {
            String after;
            try (UsbLink link = new UsbLink(usb, selected)) {
                EspFlasher flasher = new EspFlasher(link, name -> context.getAssets().open("stubs/" + name + ".stub"), this::progress);
                after = flasher.flash(selectedImage, workspace);
            }
            String text = "MD5 校验通过 · " + after
                    + (selected.stickyBridge() ? "\nSticky 首次启动，长按电源或 AI 键至出现开机画面" : "");
            main.post(() -> {
                if (!closed) state(Stage.DONE, text, false);
            });
        }, Stage.RETRY);
    }

    void reset() {
        if (stage == Stage.FETCH || stage == Stage.FLASH || stage == Stage.PERMISSION) return;
        if (image != null) image.file.delete();
        image = null;
        share = null;
        local = null;
        offerWebBurn = false;
        target = null;
        challenge = null;
        code = "";
        state(Stage.INPUT, "", false);
    }
    void close() {
        closed = true;
        changed = null;
        context.unregisterReceiver(receiver);
        worker.shutdownNow();
        clearFiles(workspace);
    }
    private static void clearFiles(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        dir.delete();
    }
}
