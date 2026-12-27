package cn.edcbook.nfc;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.nfc.Tag;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static cn.edcbook.nfc.SignalView.State;

public final class UploadActivity extends NfcForegroundActivity {
    static final String KIND = "kind";
    private static final String PIXELS = "pixels";
    private static final String WIDTH = "width";
    private static final String HEIGHT = "height";
    static final String RECEIPT = "receipt";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final TagDiscovery discovery = new TagDiscovery();
    private final AtomicBoolean sending = new AtomicBoolean();
    private final NfcBleTransport bleTransport = new NfcBleTransport();
    private final Object blePermissionLock = new Object();
    private Boolean blePermissionResult;
    private NfcLink activeConnection;
    private byte[] selectedId;

    @Override boolean acceptsTarget(Tag tag) {
        return !discovery.usingBle()
                && (selectedId == null || java.util.Arrays.equals(selectedId, tag.getId()));
    }

    @Override boolean targetLocked() { return selectedId != null; }
    private int kind;
    private Uri uri;
    private String fileName = "";
    private TextView fileLabel;
    private boolean readingName;
    private int width;
    private int height;
    private byte[] pixels;
    private Bundle imageEdit;
    private boolean present = true;
    private boolean finished;
    private boolean failed;
    private volatile boolean cancelled;
    private boolean resumeUpload;
    private String failureMessage;
    private boolean deviceCancelled;
    private long contentId = NfcContentProtocol.newContentId();
    private int readerResetGeneration;
    private long sent;
    private long total;
    private TransferScreen root;
    private Button cancel;
    private Button retry;
    private View edit;
    private String channel;
    private boolean reconnecting;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SessionLog.init(this);
        SessionLog.d("UploadActivity onCreate kind=" + getIntent().getIntExtra(KIND, 0));
        kind = getIntent().getIntExtra(KIND, 0);
        uri = getIntent().getData();
        if (state != null) {
            uri = state.getParcelable("uri");
            width = state.getInt(WIDTH);
            height = state.getInt(HEIGHT);
            pixels = state.getByteArray(PIXELS);
            imageEdit = state.getBundle(ImageEditorActivity.EDIT);
            present = state.getBoolean("present", true);
            finished = state.getBoolean("finished");
            failed = state.getBoolean("failed");
            cancelled = state.getBoolean("cancelled");
            failureMessage = state.getString("failure_message");
            deviceCancelled = state.getBoolean("device_cancelled");
            contentId = state.getLong("content_id", contentId);
            resumeUpload = state.getBoolean("resume_upload") && !finished && !failed && !cancelled;
            sent = state.getLong("sent");
            total = state.getLong("total");
        } else {
            width = getIntent().getIntExtra(WIDTH, 0);
            height = getIntent().getIntExtra(HEIGHT, 0);
            pixels = getIntent().getByteArrayExtra(PIXELS);
            imageEdit = getIntent().getBundleExtra(ImageEditorActivity.EDIT);
            present = imageEdit == null || imageEdit.getBoolean(ImageEditorActivity.PRESENT, true);
        }
        if (uri == null || (kind != NfcContentProtocol.KIND_IMAGE_FILE
                && kind != NfcContentProtocol.KIND_BOOK && kind != NfcContentProtocol.KIND_FONT)) {
            finish();
            return;
        }
        readFileName();
        buildUi();
    }

    private void readFileName() {
        // 部分文档提供方查询文件名会阻塞约一秒。先接管 NFC，名称校验完成后再发送。
        readingName = true;
        Uri selected = uri;
        executor.execute(() -> {
            String name;
            try {
                name = UploadFiles.fileName(getContentResolver(), selected, kind);
            } catch (IOException | SecurityException error) {
                name = "";
            }
            final String resolved = name;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing() || cancelled || uri != selected) return;
                readingName = false;
                fileName = resolved;
                fileLabel.setText(fileName.isEmpty() ? "文件不可用" : fileName);
                if (fileName.isEmpty()) {
                    showError("文件名或格式不支持");
                    return;
                }
                render();
                if (discovery.current() != null) startUpload();
            });
        });
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        // 保持原 Tag、GATT 连接和上传任务，只替换可见控件。
        buildUi();
        render();
    }

    private void buildUi() {
        root = new TransferScreen(this);
        Ui ui = root.ui;
        LinearLayout card = ui.stack(false);
        card.setBackground(ui.shape(ui.panel, 22, ui.line));
        card.setPadding(ui.dp(14), ui.dp(16), ui.dp(8), ui.dp(16));
        root.actions.addView(card, new LinearLayout.LayoutParams(-1, -2));

        ImageView icon = root.fileIcon(kind);
        boolean image = kind == NfcContentProtocol.KIND_IMAGE_FILE;
        if (image && pixels != null && pixels.length > 0) {
            icon.clearColorFilter();
            icon.setPadding(0, 0, 0, 0);
            icon.setBackground(ui.shape(ui.line, 7, 0));
            icon.setClipToOutline(true);
            icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            options.inSampleSize = 4;
            icon.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(pixels, 0, pixels.length, options));
        }
        card.addView(icon, ui.dp(image ? 39 : 44), ui.dp(image ? 65 : 44));

        LinearLayout file = ui.stack(true);
        file.setPadding(ui.dp(12), 0, ui.dp(4), 0);
        file.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        fileLabel = ui.text(readingName ? "正在读取…" : fileName.isEmpty() ? "文件不可用" : fileName,
                15, ui.ink, true);
        fileLabel.setSingleLine();
        fileLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        fileLabel.setGravity(Gravity.START);
        file.addView(fileLabel, -1, -2);
        String type = kind == NfcContentProtocol.KIND_BOOK ? "书籍" : "字体";
        if (image) type = present ? "关机保活时显示" : "关机保活时仅保存";
        TextView detail = ui.text(type, 13, ui.muted, false);
        detail.setGravity(Gravity.START);
        detail.setPadding(0, ui.dp(5), 0, 0);
        file.addView(detail);
        card.addView(file, new LinearLayout.LayoutParams(0, -2, 1));
        if (image) {
            edit = ui.iconButton(R.drawable.ic_edit, "重新编辑", this::openEditor);
            card.addView(edit, ui.dp(48), ui.dp(48));
        }
        retry = ui.button("重试", ui.blue, 0, this::retry);
        card.addView(retry, ui.dp(52), ui.dp(48));
        cancel = ui.button("取消", ui.muted, 0, this::exitUpload);
        cancel.setContentDescription("取消上传");
        card.addView(cancel, ui.dp(52), ui.dp(48));
        setContentView(root);
    }

    @Override protected void onNfcChanged() {
        if (!foregroundNfcActive()) discovery.discard(discovery.current());
        if (root != null) render();
    }

    private void render() {
        root.syncNfc();
        boolean active = sending.get() && !resumeUpload && !failed;
        // NFC 和蓝牙都在 BEGIN 成功后才上报总长度，此前重新发现标签仍属于首次连接。
        boolean waitingForResume = total > 0 && (resumeUpload || reconnecting);
        boolean saving = active && channel != null && total > 0 && sent >= total && !reconnecting;
        if (edit != null) edit.setVisibility(!active && !readingName && !cancelled && !finished ? View.VISIBLE : View.GONE);
        retry.setVisibility(failed && !fileName.isEmpty() ? View.VISIBLE : View.GONE);
        cancel.setEnabled(!cancelled && !saving);
        cancel.setAlpha(saving ? .35f : 1f);
        cancel.setText(failed ? "返回" : "取消");
        cancel.setContentDescription(failed ? "返回" : "取消上传");
        if (cancelled) {
            root.display(State.WAIT, "已取消", "");
        } else if (failed && deviceCancelled) {
            root.display(State.WAIT, failureMessage, "点按重试可重新发送");
        } else if (failed) {
            root.display(State.ERROR, "上传未完成", failureMessage);
        } else if (finished) {
            finishWithReceipt();
        } else if (active && channel != null && !reconnecting) {
            if (total > 0) root.setProgress(sent, total, channel);
            else root.display(State.CONNECTING, "已连接 Mono", channel + " · 准备上传");
        } else if (!foregroundNfcActive()) {
            root.showOffline();
        } else if (waitingForResume) {
            root.display(State.WAIT, "等待重连", "重新贴近 Mono 即可继续");
        } else if (active || resumeUpload) {
            root.display(State.CONNECTING, "正在连接", "请保持贴近 Mono");
        } else if (readingName && discovery.current() != null) {
            root.display(State.NEAR, "已感应设备", "正在准备文件");
        } else {
            root.display(State.WAIT, "贴近 Mono", "感应后自动上传");
        }
    }

    private void retry() {
        if (sending.get() || !failed || fileName.isEmpty()) return;
        if (deviceCancelled) {
            // 设备已清除断点，只在用户主动重试时分配新 ID。
            contentId = NfcContentProtocol.newContentId();
            sent = total = 0;
            deviceCancelled = false;
        }
        failed = false;
        failureMessage = null;
        resumeUpload = sent > 0;
        reconnecting = false;
        channel = null;
        selectedId = null;
        discovery.resume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        restartReaderMode();
        render();
    }

    private void openEditor() {
        if (sending.get() || finished || cancelled) return;
        Intent intent = new Intent(this, ImageEditorActivity.class).setData(uri);
        intent.putExtra(ImageEditorActivity.EDIT, imageEdit);
        startActivityForResult(protectPageChange(intent), 1);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 1 || data == null) return;
        Tag held = data.getParcelableExtra(QUIET_TAG);
        if (held != null) getIntent().putExtra(QUIET_TAG, held);
        if (resultCode != RESULT_OK || data.getData() == null) return;
        uri = data.getData();
        width = data.getIntExtra(WIDTH, 0);
        height = data.getIntExtra(HEIGHT, 0);
        pixels = data.getByteArrayExtra(PIXELS);
        imageEdit = data.getBundleExtra(ImageEditorActivity.EDIT);
        present = imageEdit == null || imageEdit.getBoolean(ImageEditorActivity.PRESENT, true);
        finished = false;
        failed = false;
        cancelled = false;
        deviceCancelled = false;
        failureMessage = null;
        resumeUpload = false;
        contentId = NfcContentProtocol.newContentId();
        sent = 0;
        total = 0;
        channel = null;
        selectedId = null;
        reconnecting = false;
        readFileName();
        buildUi();
        render();
    }

    @Override
    protected void onResume() {
        long session = discovery.resume();
        super.onResume();
        resumeDiscovery(getIntent());
        if (root == null || cancelled) {
            finish();
            return;
        }
        SessionLog.d("UploadActivity onResume session=" + session + " kind=" + kind
                + " resume=" + resumeUpload + " sending=" + sending.get()
                + " finished=" + finished + " failed=" + failed);
        ++readerResetGeneration;
        if (!finished && !failed) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    protected void onForegroundTag(Tag tag) {
        long session = discovery.epoch();
        SessionLog.d("Tag 回调 session=" + session + " uid=" + SessionLog.hex(tag.getId())
                + " active=" + discovery.active(session) + " sending=" + sending.get()
                + " finished=" + finished);
        if (finished || failed || cancelled || !discovery.found(session, tag)) return;
        ++readerResetGeneration;
        if (!sending.get()) startUpload();
    }

    @Override
    protected void onPause() {
        SessionLog.d("UploadActivity onPause kind=" + kind + " sending=" + sending.get());
        if (sending.get() && !finished && !failed && !cancelled) resumeUpload = true;
        ++readerResetGeneration;
        discovery.pause();
        NfcLink connection;
        synchronized (discovery) { connection = activeConnection; }
        close(connection);
        bleTransport.closeActive();
        super.onPause();
    }

    private void startUpload() {
        if (finished || failed || cancelled || sending.get()) return;
        Tag selected = discovery.current();
        if (selected == null || readingName) {
            render();
            return;
        }
        if (fileName.isEmpty()) {
            showError("文件名或格式不支持");
            return;
        }
        if (!sending.compareAndSet(false, true)) return;
        selectedId = selected.getId().clone();
        SessionLog.d("自动开始上传 kind=" + kind + " name=" + fileName + " id=" + contentId
                + " uid=" + SessionLog.hex(selected.getId()));
        resumeUpload = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        finished = false;
        failed = false;
        failureMessage = null;
        channel = null;
        reconnecting = false;
        render();
        final long session = discovery.epoch();
        executor.execute(() -> {
            NfcContentProtocol.Content content = null;
            try {
                content = createContent();
                sendToTag(session, selected, content);
            } catch (java.util.concurrent.CancellationException error) {
                SessionLog.d("用户中止传输");
            } catch (NfcContentProtocol.DeviceCancelledException error) {
                showDeviceCancellation(session);
            } catch (IOException error) {
                showError(session, error.getMessage());
            } catch (SecurityException error) {
                showError(session, "无法访问文件或设备，请重新选择");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                showError(session, "发送已取消");
            } finally {
                if (content != null) content.close();
                sending.set(false);
                runOnUiThread(() -> {
                    if (cancelled) {
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        if (!isFinishing()) finish();
                        return;
                    }
                    if (!discovery.active(session)) {
                        if (resumeUpload && !finished && !failed
                                && discovery.active(discovery.epoch())) {
                            if (discovery.current() != null) {
                                startUpload();
                            } else {
                                render();
                            }
                        } else if (!resumeUpload) {
                            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        }
                        return;
                    }
                    if (finished || failed) {
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                    if (!finished) render();
                });
            }
        });
    }

    private boolean hasBlePermissions() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    boolean ensureBlePermissions() throws InterruptedException {
        if (hasBlePermissions()) return true;
        synchronized (blePermissionLock) {
            if (blePermissionResult == null) {
                runOnUiThread(() -> {
                    if (Build.VERSION.SDK_INT >= 31) {
                        requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, 42);
                    }
                });
            }
            final long deadline = SystemClock.elapsedRealtime() + 20000;
            while (blePermissionResult == null) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) return false;
                blePermissionLock.wait(remaining);
            }
            return blePermissionResult;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != 42) return;
        boolean granted = grantResults.length > 0;
        for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
        synchronized (blePermissionLock) {
            blePermissionResult = granted;
            blePermissionLock.notifyAll();
        }
    }

    private NfcContentProtocol.Content createContent() throws IOException {
        final long started = System.nanoTime();
        SessionLog.d("文件准备开始 kind=" + kind + " name=" + fileName);
        if (kind != NfcContentProtocol.KIND_IMAGE_FILE) {
            return UploadFiles.open(getContentResolver(), uri, kind, contentId);
        }
        if (pixels == null || width <= 0 || height <= 0) throw new IOException("请先编辑图片");
        Bitmap bitmap = EditableImage.decode(pixels);
        try {
            if (bitmap.getWidth() != width || bitmap.getHeight() != height
                    || width != NfcContentProtocol.MAX_IMAGE_WIDTH
                    || height != NfcContentProtocol.MAX_IMAGE_HEIGHT) {
                throw new IOException("请重新编辑图片，输出尺寸需为480×800");
            }
            if (pixels.length > NfcContentProtocol.MAX_IMAGE_BYTES) throw new IOException("图片文件过大");
        } finally {
            bitmap.recycle();
        }
        final int mode = imageEdit == null ? EditableImage.MODE_SHARPEN
                : imageEdit.getInt(ImageEditorActivity.MODE, EditableImage.MODE_SHARPEN);
        SessionLog.d("图片 PNG 准备完成 bytes=" + pixels.length + " size=" + width + "x" + height
                + " format=" + (mode == EditableImage.MODE_ORIGINAL ? "color" : "png8")
                + " elapsedMs=" + (System.nanoTime() - started) / 1000000 + " mode=" + mode);
        return new NfcContentProtocol.Content(kind, width, height, pixels, fileName,
                present ? NfcContentProtocol.OPTION_PRESENT : 0, contentId);
    }

    private void sendToTag(long session, Tag selected, NfcContentProtocol.Content content)
            throws IOException, InterruptedException {
        byte[] uid = selected.getId();
        ConnectionBudget budget = new ConnectionBudget();
        budget.startHandshake(SystemClock.elapsedRealtime());
        final long[] confirmedOffset = {0};
        final boolean[] transferStarted = {false};
        while (discovery.active(session)) {
            final long now = SystemClock.elapsedRealtime();
            if (budget.handshakeExpired(now, transferStarted[0])) {
                throw new IOException("连接 Mono 超时，请确认设备仍在手机附近");
            }
            final long awaitMs = transferStarted[0] ? 15000 : Math.max(1,
                    Math.min(1000, budget.remainingHandshakeMs(now, false)));
            Tag target = discovery.await(session, uid, awaitMs);
            if (target == null) {
                showReconnecting(session);
                continue;
            }
            final int attempt = budget.nextConnection();
            final long before = confirmedOffset[0];
            NfcLink nfc = NfcLink.from(target);
            if (nfc == null) throw new NfcContentProtocol.ProtocolException("目标不支持 NFC 推送");
            synchronized (discovery) {
                if (!discovery.active(session)) return;
                activeConnection = nfc;
            }
            try {
                SessionLog.d("NFC 连接尝试 attempt=" + attempt + " stalled="
                        + budget.stalledAttempts() + " id=" + content.id);
                nfc.connect();
                if (!discovery.active(session)) return;
                final boolean useBle = content.length > NfcContentProtocol.BLE_THRESHOLD_BYTES;
                SessionLog.d("传输通道选择 channel=" + (useBle ? "ble" : "nfc")
                        + " bytes=" + content.length);
                try {
                    if (useBle) {
                        bleTransport.send(this, nfc, content, SessionLog::d,
                                () -> onBleConnected(session),
                                (offset, length) -> {
                                    transferStarted[0] = true;
                                    confirmedOffset[0] = Math.max(confirmedOffset[0], offset);
                                    showProgress(session, offset, length);
                                });
                    } else {
                        NfcContentProtocol.send(nfc, content, () -> cancelled, SessionLog::d,
                                () -> connected(session, "NFC"),
                                (offset, length) -> {
                                    transferStarted[0] = true;
                                    confirmedOffset[0] = Math.max(confirmedOffset[0], offset);
                                    showProgress(session, offset, length);
                                });
                    }
                } catch (NfcContentProtocol.BleUnavailableException error) {
                    // 已交给蓝牙的标签可能已被系统断开，恢复时必须重新发现。
                    if (discovery.usingBle()) throw error;
                    SessionLog.e("BLE 不可用，回退 NFC 直传", error);
                    NfcContentProtocol.send(nfc, content, () -> cancelled, SessionLog::d,
                            () -> connected(session, "NFC"),
                            (offset, length) -> {
                                transferStarted[0] = true;
                                confirmedOffset[0] = Math.max(confirmedOffset[0], offset);
                                showProgress(session, offset, length);
                            });
                }
                complete(session);
                return;
            } catch (NfcContentProtocol.ProtocolException error) {
                throw error;
            } catch (IOException error) {
                final boolean progressed = confirmedOffset[0] > before;
                final boolean started = transferStarted[0];
                final boolean aborted = budget.failed(progressed, started, SystemClock.elapsedRealtime());
                SessionLog.e("连接中断 attempt=" + attempt + " phase=" + (started ? "data" : "handshake")
                        + " stalled=" + budget.stalledAttempts() + " handshakeRetries="
                        + budget.handshakeRetries() + " progressed=" + progressed
                        + " offset=" + confirmedOffset[0], error);
                discovery.discard(target);
                if (aborted) {
                    throw new IOException(started ? "连续多次连接无进展，上传已中止"
                            : "连接 Mono 超时，请确认设备仍在手机附近", error);
                }
            } finally {
                close(nfc);
                synchronized (discovery) { activeConnection = null; }
            }
            long delayMs = budget.readerRestartDelayMs(SystemClock.elapsedRealtime(),
                    transferStarted[0] || discovery.usingBle());
            scheduleReaderRestart(session, delayMs);
        }
    }

    private void onBleConnected(long session) {
        if (!discovery.beginBle(session)) return;
        runOnUiThread(() -> {
            if (!discovery.active(session) || !discovery.usingBle()) return;
            ++readerResetGeneration;
            holdCurrentTag();
            connected(session, "蓝牙");
        });
    }

    private void scheduleReaderRestart(long session, long delayMs) {
        runOnUiThread(() -> {
            if (!discovery.active(session)) return;
            discovery.resumeNfc(session);
            releaseHeldTag();
            if (discovery.current() != null) return;
            showReconnecting(session);
            final int generation = ++readerResetGeneration;
            getWindow().getDecorView().postDelayed(() -> {
                if (generation != readerResetGeneration || !discovery.active(session)
                        || discovery.current() != null) return;
                try {
                    restartReaderMode();
                } catch (RuntimeException error) {
                    SessionLog.e("重新开启 NFC 失败", error);
                }
            }, delayMs);
        });
    }

    private void complete(long session) {
        runOnUiThread(() -> {
            if (!discovery.active(session)) return;
            finished = true;
            failed = false;
            resumeUpload = false;
            finishWithReceipt();
        });
    }

    private void finishWithReceipt() {
        if (isFinishing()) return;
        String directory = kind == NfcContentProtocol.KIND_BOOK ? "/book/"
                : kind == NfcContentProtocol.KIND_FONT ? "/font/" : "/pic/";
        String receipt = "已保存到 " + directory;
        setResult(RESULT_OK, protectPageChange(new Intent().putExtra(RECEIPT, receipt)));
        finish();
        overridePendingTransition(0, 0);
    }

    private void showReconnecting(long session) {
        runOnUiThread(() -> {
            if (!discovery.active(session) || reconnecting) return;
            reconnecting = true;
            render();
        });
    }

    private void connected(long session, String channel) {
        runOnUiThread(() -> {
            if (!discovery.active(session)) return;
            this.channel = channel;
            reconnecting = false;
            render();
        });
    }

    private void showProgress(long session, long offset, long length) {
        runOnUiThread(() -> {
            if (!discovery.active(session)) return;
            sent = Math.max(0, offset);
            total = length;
            if (sent >= total) render();
            else root.setProgress(sent, total, channel);
        });
    }

    private void showDeviceCancellation(long session) {
        runOnUiThread(() -> {
            if (!discovery.active(session) || cancelled) return;
            deviceCancelled = true;
            showError("Mono 已取消上传");
        });
    }

    private void showError(String message) {
        failed = true;
        resumeUpload = false;
        failureMessage = message == null ? "请重新贴近 Mono" : message;
        SessionLog.d("界面错误：" + failureMessage);
        releaseHeldTag();
        ++readerResetGeneration;
        discovery.pause();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        render();
    }

    private void showError(long session, String message) {
        runOnUiThread(() -> {
            if (!discovery.active(session) || cancelled) return;
            showError(message);
        });
    }

    private void exitUpload() {
        if (finished || failed) finish();
        else if (cancel.isEnabled()) cancelUpload();
    }

    private void cancelUpload() {
        if (cancelled) return;
        cancelled = true;
        resumeUpload = false;
        SessionLog.d("用户取消上传 id=" + contentId + " sent=" + sent);
        ++readerResetGeneration;
        discovery.pause();
        NfcLink connection;
        synchronized (discovery) { connection = activeConnection; }
        render();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (connection == null) {
            finish();
            return;
        }
        // 在上传线程的下一帧边界发 ABORT，避免与进行中的收发抢占同一个连接。
        bleTransport.requestAbort();
        getWindow().getDecorView().postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) finish();
        }, 1500);
    }

    @Override
    public void onBackPressed() {
        exitUpload();
    }

    @Override public void finish() {
        if (!finished && !isFinishing()) setResult(RESULT_CANCELED, protectPageChange(new Intent()));
        super.finish();
    }

    private void close(NfcLink nfc) {
        if (nfc == null) return;
        try { nfc.close(); }
        catch (IOException | SecurityException error) { SessionLog.e("关闭 NFC 失败", error); }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("uri", uri);
        state.putInt(WIDTH, width);
        state.putInt(HEIGHT, height);
        state.putByteArray(PIXELS, pixels);
        state.putBundle(ImageEditorActivity.EDIT, imageEdit);
        state.putBoolean("present", present);
        state.putBoolean("finished", finished);
        state.putBoolean("failed", failed);
        state.putBoolean("cancelled", cancelled);
        state.putString("failure_message", failureMessage);
        state.putBoolean("device_cancelled", deviceCancelled);
        state.putLong("content_id", contentId);
        state.putBoolean("resume_upload", !finished && !failed && !cancelled
                && (resumeUpload || sending.get()));
        state.putLong("sent", sent);
        state.putLong("total", total);
    }

    @Override
    protected void onDestroy() {
        bleTransport.closeActive();
        executor.shutdownNow();
        super.onDestroy();
    }
}
