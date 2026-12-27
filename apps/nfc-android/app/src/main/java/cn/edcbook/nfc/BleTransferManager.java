package cn.edcbook.nfc;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothStatusCodes;
import android.content.Context;
import android.os.Build;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

final class BleTransferManager implements BleTransferSession.Exchange {
    private static final int CMD_BEGIN = 0x01;
    private static final int CMD_DATA = 0x02;
    private static final int CMD_COMMIT = 0x03;
    private static final int CMD_ABORT = 0x04;
    private static final int CMD_STATUS = 0x05;
    private static final UUID SERVICE = UUID.fromString(BleContentUuids.SERVICE);
    private static final UUID CONTROL = UUID.fromString(BleContentUuids.CONTROL);
    private static final UUID DATA = UUID.fromString(BleContentUuids.DATA);
    private static final UUID EVENT = UUID.fromString(BleContentUuids.EVENT);
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final UploadActivity activity;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final LinkedBlockingQueue<byte[]> events = new LinkedBlockingQueue<>();
    private final Semaphore writeReady = new Semaphore(1);
    private BluetoothAdapter adapter;
    private int initialOffset;
    private int confirmedOffset;
    private volatile BluetoothGatt gatt;
    private volatile boolean connected;
    private volatile boolean closed;
    private volatile boolean abortRequested;
    private volatile IOException failure;
    private volatile int mtu = 23;
    private NfcContentProtocol.BleInfo info;
    private BluetoothGattCharacteristic control;
    private BluetoothGattCharacteristic data;
    private BluetoothGattCharacteristic event;

    private static final class ResponseTimeoutException extends IOException {
        ResponseTimeoutException() { super("等待 BLE 偏移确认超时"); }
    }

    BleTransferManager(UploadActivity activity) {
        this.activity = activity;
    }

    void checkAvailable() throws IOException, InterruptedException {
        if (!activity.ensureBlePermissions()) {
            throw new NfcContentProtocol.BleUnavailableException("未授予蓝牙权限");
        }
        BluetoothManager manager = (BluetoothManager) activity.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        try {
            if (adapter == null || !adapter.isEnabled()) {
                throw new NfcContentProtocol.BleUnavailableException("请开启手机蓝牙");
            }
        } catch (SecurityException error) {
            throw new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙访问", error);
        }
    }

    void connect(NfcContentProtocol.BleInfo info) throws IOException, InterruptedException {
        this.info = info;
        if (closed) throw new InterruptedIOException("BLE 连接已取消");
        try {
            BluetoothDevice device = adapter.getRemoteDevice(info.address);
            synchronized (this) {
                if (closed) throw new InterruptedIOException("BLE 连接已取消");
                gatt = device.connectGatt(activity, false, callbacks, BluetoothDevice.TRANSPORT_LE);
            }
            if (gatt == null) throw new IOException("无法创建 BLE 连接");
            if (!ready.await(20, TimeUnit.SECONDS)) throw new IOException("连接 Mono BLE 超时");
            if (failure != null) throw failure;
            BluetoothGatt socket = gatt;
            if (closed || socket == null) throw new InterruptedIOException("BLE 连接已取消");
            if (adapter.isLe2MPhySupported()) {
                socket.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
                        BluetoothDevice.PHY_OPTION_NO_PREFERRED);
            }
            SessionLog.d("BLE 已连接 address=" + info.address + " mtu=" + mtu
                    + " 2mSupported=" + adapter.isLe2MPhySupported());
        } catch (SecurityException error) {
            throw new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙连接", error);
        }
    }

    private final BluetoothGattCallback callbacks = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt socket, int status, int newState) {
            SessionLog.d("BLE 连接回调 status=" + status + " state=" + newState);
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                connected = true;
                try {
                    socket.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
                    if (!socket.requestMtu(247)) fail(new IOException("无法请求 BLE MTU"));
                } catch (SecurityException error) {
                    fail(new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙连接", error));
                }
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                connected = false;
                if (!closed) fail(new IOException("Mono BLE 连接已断开"));
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt socket, int value, int status) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = value;
            SessionLog.d("BLE MTU 协商 value=" + mtu + " status=" + status);
            try {
                if (!socket.discoverServices()) fail(new IOException("无法发现 BLE 服务"));
            } catch (SecurityException error) {
                fail(new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙连接", error));
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt socket, int status) {
            SessionLog.d("BLE 服务发现 status=" + status);
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail(new IOException("BLE 服务发现失败 status=" + status));
                return;
            }
            BluetoothGattService service = socket.getService(SERVICE);
            control = service == null ? null : service.getCharacteristic(CONTROL);
            data = service == null ? null : service.getCharacteristic(DATA);
            event = service == null ? null : service.getCharacteristic(EVENT);
            if (control == null || data == null || event == null) {
                fail(new IOException("Mono BLE 服务不完整"));
                return;
            }
            try {
                if (!socket.setCharacteristicNotification(event, true)) {
                    fail(new IOException("无法订阅 BLE 事件"));
                    return;
                }
                BluetoothGattDescriptor descriptor = event.getDescriptor(CCCD);
                if (descriptor == null) {
                    fail(new IOException("BLE 事件描述符缺失"));
                    return;
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    if (socket.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            != BluetoothStatusCodes.SUCCESS) {
                        fail(new IOException("无法写入 BLE 订阅"));
                    }
                } else {
                    descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    if (!socket.writeDescriptor(descriptor)) fail(new IOException("无法写入 BLE 订阅"));
                }
            } catch (SecurityException error) {
                fail(new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙连接", error));
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt socket, BluetoothGattDescriptor descriptor, int status) {
            SessionLog.d("BLE 订阅应答 status=" + status);
            if (descriptor.getCharacteristic() == event && status == BluetoothGatt.GATT_SUCCESS) {
                SessionLog.d("BLE 事件订阅完成");
                ready.countDown();
            } else if (status != BluetoothGatt.GATT_SUCCESS) {
                fail(new IOException("BLE 订阅失败 status=" + status));
            }
        }

        @Override
        public void onPhyUpdate(BluetoothGatt socket, int txPhy, int rxPhy, int status) {
            SessionLog.d("BLE PHY tx=" + txPhy + " rx=" + rxPhy + " status=" + status);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt socket, BluetoothGattCharacteristic characteristic,
                                         int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) fail(new IOException("BLE 写入失败 status=" + status));
            writeReady.release();
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt socket, BluetoothGattCharacteristic characteristic) {
            if (characteristic == event) {
                final byte[] value = characteristic.getValue();
                if (value.length == 6 && (value[1] & 0xff) == NfcContentProtocol.CANCELLED) {
                    // 设备按键取消可能插在任意数据帧之间，同时唤醒写入和等待确认的线程。
                    fail(new NfcContentProtocol.DeviceCancelledException());
                    return;
                }
                if (value.length == 6) {
                    SessionLog.d("BLE 事件 cmd=" + (value[0] & 0xff) + " status=" + (value[1] & 0xff));
                }
                events.offer(Arrays.copyOf(value, value.length));
            }
        }
    };

    private void fail(IOException error) {
        if (failure == null) failure = error;
        ready.countDown();
        events.offer(new byte[0]);
        writeReady.release();
    }

    private boolean write(BluetoothGattCharacteristic characteristic, byte[] value, int type) throws IOException {
        // 即使是无响应写，Android 也可能在上一次回调前拒收下一帧。
        try {
            if (!writeReady.tryAcquire(3, TimeUnit.SECONDS)) throw new IOException("BLE 写入回调超时");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("BLE 写入已取消");
        }
        if (failure != null) throw failure;
        BluetoothGatt socket = gatt;
        if (socket == null || !connected || closed) throw new IOException("BLE 连接不可用");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return socket.writeCharacteristic(characteristic, value, type) == BluetoothStatusCodes.SUCCESS;
            }
            characteristic.setWriteType(type);
            characteristic.setValue(value);
            return socket.writeCharacteristic(characteristic);
        } catch (SecurityException error) {
            throw new NfcContentProtocol.BleUnavailableException("系统拒绝蓝牙写入", error);
        }
    }

    private void sendCommand(byte[] frame) throws IOException {
        if (!write(control, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)) {
            throw new IOException("BLE 控制帧发送失败");
        }
    }

    private byte[] tokenFrame(int command) {
        byte[] frame = new byte[17];
        frame[0] = (byte) command;
        System.arraycopy(info.token, 0, frame, 1, info.token.length);
        return frame;
    }

    int awaitResponse(int command, long timeoutMs, byte[] retryFrame) throws IOException {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            final long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new ResponseTimeoutException();
            final byte[] response;
            try {
                response = events.poll(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)), TimeUnit.MILLISECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("BLE 传输已取消");
            }
            if (response == null) throw new ResponseTimeoutException();
            // 断开事件排在已到达的最终通知之后，必须先消费 COMMIT_OK。
            if (response.length == 0) {
                if (failure != null) throw failure;
                throw new InterruptedIOException("BLE 传输已取消");
            }
            if (response.length != 6) throw new IOException("BLE 应答格式错误");
            final int status = response[1] & 0xff;
            if (status == NfcContentProtocol.CANCELLED) throw new NfcContentProtocol.DeviceCancelledException();
            if ((response[0] & 0xff) != command) continue;
            final int offset = (response[2] & 0xff) | ((response[3] & 0xff) << 8)
                    | ((response[4] & 0xff) << 16) | ((response[5] & 0xff) << 24);
            if (status == 0 || ((command == CMD_DATA || command == CMD_STATUS) && status == 4)) return offset;
            if (status == 7) {
                // Mono 已接收提交请求，异步校验后主动通知结果，无须再次写 COMMIT。
                if (command == CMD_COMMIT) continue;
                try {
                    Thread.sleep(150);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("BLE 传输已取消");
                }
                if (command == CMD_BEGIN && retryFrame != null) {
                    sendCommand(retryFrame);
                }
                continue;
            }
            if (status == 8) throw new NfcContentProtocol.ProtocolException("设备保存失败，原有内容已保留");
            throw new NfcContentProtocol.ProtocolException("BLE 请求被拒绝，状态码 " + status);
        }
    }

    @Override
    public int begin(NfcContentProtocol.Content content) throws IOException {
        checkAbort();
        final byte[] frame = NfcContentProtocol.buildBleBegin(content, info.token);
        sendCommand(frame);
        initialOffset = confirmedOffset = awaitResponse(CMD_BEGIN, 10000, frame);
        SessionLog.d("BLE BEGIN offset=" + initialOffset + " bytes=" + content.length);
        return initialOffset;
    }

    int transferredBytes() { return confirmedOffset - initialOffset; }

    @Override
    public int write(NfcContentProtocol.Content content, int offset, byte[] bytes, int length) throws IOException {
        if (length <= 0 || length > BleTransferSession.CHUNK_BYTES || bytes.length < length) {
            throw new IOException("BLE 分片大小无效");
        }
        final int payload = Math.max(1, Math.min(237, mtu - 7));
        int completed = 0;
        while (completed < length) {
            checkAbort();
            final int count = Math.min(payload, length - completed);
            byte[] frame = new byte[count + 4];
            final int position = offset + completed;
            frame[0] = (byte) position;
            frame[1] = (byte) (position >>> 8);
            frame[2] = (byte) (position >>> 16);
            frame[3] = (byte) (position >>> 24);
            System.arraycopy(bytes, completed, frame, 4, count);
            if (!write(data, frame, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)) {
                throw new IOException("BLE 数据帧发送失败");
            }
            completed += count;
        }
        try {
            confirmedOffset = awaitResponse(CMD_DATA, 1000, null);
        } catch (ResponseTimeoutException error) {
            sendCommand(tokenFrame(CMD_STATUS));
            confirmedOffset = awaitResponse(CMD_STATUS, 2000, null);
        }
        return confirmedOffset;
    }

    @Override
    public void commit(NfcContentProtocol.Content content) throws IOException {
        checkAbort();
        final byte[] frame = tokenFrame(CMD_COMMIT);
        sendCommand(frame);
        final int offset = awaitResponse(CMD_COMMIT, 120000, null);
        if (offset != content.length) throw new IOException("BLE 提交偏移不一致");
    }

    void requestAbort() { abortRequested = true; }

    private void checkAbort() throws IOException {
        if (!abortRequested) return;
        if (connected && !closed) {
            sendCommand(tokenFrame(CMD_ABORT));
            awaitResponse(CMD_ABORT, 800, null);
            SessionLog.d("BLE ABORT 已确认");
        }
        throw new java.util.concurrent.CancellationException();
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        connected = false;
        ready.countDown();
        writeReady.release();
        events.offer(new byte[0]);
        BluetoothGatt socket = gatt;
        if (socket != null) {
            try {
                try {
                    socket.disconnect();
                } finally {
                    socket.close();
                }
            } catch (SecurityException error) {
                SessionLog.e("系统拒绝关闭 BLE", error);
            } catch (RuntimeException error) {
                SessionLog.e("关闭 BLE 失败", error);
            }
        }
        gatt = null;
    }
}
