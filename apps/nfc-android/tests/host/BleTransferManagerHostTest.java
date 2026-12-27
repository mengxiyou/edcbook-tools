package cn.edcbook.nfc;

import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

final class BleTransferManagerHostTest {
    private static void set(BleTransferManager manager, String name, Object value) throws Exception {
        Field field = BleTransferManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(manager, value);
    }

    @SuppressWarnings("unchecked")
    private static LinkedBlockingQueue<byte[]> events(BleTransferManager manager) throws Exception {
        Field field = BleTransferManager.class.getDeclaredField("events");
        field.setAccessible(true);
        return (LinkedBlockingQueue<byte[]>) field.get(manager);
    }

    private static BleTransferManager manager(BluetoothGatt gatt) throws Exception {
        BleTransferManager manager = new BleTransferManager(null);
        set(manager, "gatt", gatt);
        set(manager, "control", new BluetoothGattCharacteristic());
        set(manager, "connected", true);
        return manager;
    }

    private static byte[] response(int command, int status) {
        return new byte[] {(byte) command, (byte) status, 0, 0, 0, 0};
    }

    private static void busyBeginRetries() throws Exception {
        BluetoothGatt gatt = new BluetoothGatt();
        BleTransferManager manager = manager(gatt);
        events(manager).add(response(1, 7));
        events(manager).add(response(1, 0));
        int offset = manager.awaitResponse(1, 500, new byte[] {1});
        check(offset == 0 && gatt.writeCalls == 1, "BEGIN BUSY must resend the original frame");
    }

    private static void committedBeforeDisconnect() throws Exception {
        BluetoothGatt gatt = new BluetoothGatt();
        BleTransferManager manager = manager(gatt);
        events(manager).add(response(3, 7));
        events(manager).add(new byte[]{3, 0, 0, 0, 1, 0});
        set(manager, "failure", new IOException("断开"));
        set(manager, "connected", false);
        events(manager).add(new byte[0]);
        int offset = manager.awaitResponse(3, 700, new byte[] {3});
        check(offset == 65536 && gatt.writeCalls == 0, "先前已收到的 COMMIT_OK 不得被断开覆盖");
    }

    private static void timeoutStaysBounded() throws Exception {
        BluetoothGatt gatt = new BluetoothGatt();
        BleTransferManager manager = manager(gatt);
        boolean timedOut = false;
        try {
            manager.awaitResponse(1, 20, new byte[] {1});
        } catch (IOException expected) {
            timedOut = true;
        }
        check(timedOut && gatt.writeCalls == 0, "missing responses must not retry forever");
    }

    private static void writesWaitForCallbacksAndCancel() throws Exception {
        LinkedBlockingQueue<byte[]> sent = new LinkedBlockingQueue<>();
        BluetoothGatt gatt = new BluetoothGatt() {
            @Override public int writeCharacteristic(BluetoothGattCharacteristic characteristic,
                                                      byte[] bytes, int type) {
                sent.add(bytes.clone());
                return GATT_SUCCESS;
            }
        };
        BleTransferManager manager = manager(gatt);
        NfcContentProtocol.BleInfo info = new NfcContentProtocol.BleInfo();
        info.token = new byte[16];
        info.token[0] = 42;
        set(manager, "info", info);
        set(manager, "mtu", 247);
        Field callbacks = BleTransferManager.class.getDeclaredField("callbacks");
        callbacks.setAccessible(true);
        BluetoothGattCallback cb = (BluetoothGattCallback) callbacks.get(manager);
        FutureTask<Integer> upload = new FutureTask<>(() -> manager.write(null, 0, new byte[300], 300));
        new Thread(upload).start();
        byte[] first = sent.poll(1, TimeUnit.SECONDS);
        check(first != null && first.length <= 244 && sent.poll(30, TimeUnit.MILLISECONDS) == null,
                "写回调前只能有一帧在途");
        cb.onCharacteristicWrite(gatt, null, BluetoothGatt.GATT_SUCCESS);
        byte[] last = sent.poll(1, TimeUnit.SECONDS);
        check(last != null && NfcContentProtocol.u32(last, 0) == first.length - 4
                && first.length + last.length == 308, "尾帧偏移及长度错误");
        cb.onCharacteristicWrite(gatt, null, BluetoothGatt.GATT_SUCCESS);
        events(manager).add(new byte[]{2, 0, 44, 1, 0, 0});
        check(upload.get(2, TimeUnit.SECONDS) == 300, "尾片确认错误");
        manager.requestAbort();
        events(manager).add(response(4, 0));
        try {
            manager.commit(null);
            throw new AssertionError("取消后不能提交");
        } catch (java.util.concurrent.CancellationException expected) {
            byte[] abort = sent.poll();
            check(abort != null && abort.length == 17 && abort[0] == 4 && abort[1] == 42
                    && sent.isEmpty(), "显式取消只发送一次带令牌的 ABORT");
        }
    }

    private static void deviceCancellation() throws Exception {
        for (int command : new int[]{1, 2, 3, 5}) {
            BluetoothGatt gatt = new BluetoothGatt();
            BleTransferManager manager = manager(gatt);
            events(manager).add(response(4, 9));
            try {
                manager.awaitResponse(command, 200, new byte[]{1});
                throw new AssertionError("设备取消后仍等待上传");
            } catch (NfcContentProtocol.DeviceCancelledException expected) {
                check(gatt.writeCalls == 0, "取消不得自动重试");
            }
        }
    }

    private static void permissionRevoked() throws Exception {
        class DeniedGatt extends BluetoothGatt {
            boolean released;
            @Override public boolean requestMtu(int mtu) { throw new SecurityException(); }
            @Override public int writeCharacteristic(BluetoothGattCharacteristic ch, byte[] bytes, int type) {
                throw new SecurityException();
            }
            @Override public void disconnect() { throw new SecurityException(); }
            @Override public void close() { released = true; }
        }
        for (boolean duringConnect : new boolean[] {true, false}) {
            DeniedGatt gatt = new DeniedGatt();
            BleTransferManager manager = manager(gatt);
            if (duringConnect) {
                Field field = BleTransferManager.class.getDeclaredField("callbacks");
                field.setAccessible(true);
                BluetoothGattCallback callbacks = (BluetoothGattCallback) field.get(manager);
                callbacks.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothGatt.STATE_CONNECTED);
            } else {
                events(manager).add(response(1, 7));
            }
            try {
                manager.awaitResponse(1, 500, new byte[] {1});
                throw new AssertionError("撤销蓝牙权限后仍能传输");
            } catch (NfcContentProtocol.BleUnavailableException expected) {
                check(expected.getCause() instanceof SecurityException, "丢失权限异常原因");
            } finally {
                manager.close();
            }
            check(gatt.released, "断开连接被拒绝后仍需释放 GATT");
        }
    }

    static void run() throws Exception {
        permissionRevoked();
        deviceCancellation();
        busyBeginRetries();
        committedBeforeDisconnect();
        writesWaitForCallbacksAndCancel();
        timeoutStaysBounded();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
