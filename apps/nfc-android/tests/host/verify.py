from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
JAVA = ROOT / 'app/src/main/java/cn/edcbook/nfc'
workspace = tempfile.TemporaryDirectory(prefix='edcbook-ble-')
OUT = Path(workspace.name)
(OUT / 'android/nfc/tech').mkdir(parents=True, exist_ok=True)
(OUT / 'cn/edcbook/nfc').mkdir(parents=True, exist_ok=True)
(OUT / 'classes').mkdir(exist_ok=True)
(OUT / 'cn/edcbook/nfc/SessionLog.java').write_text('''package cn.edcbook.nfc;
final class SessionLog {
    static void d(String message) {}
    static void e(String message, Throwable error) {}
}
''', encoding='utf-8')
stubs = {
    'android/nfc/Tag.java': '''package android.nfc;
public final class Tag {
    private final byte[] id;
    public int calls;
    public Tag(byte[] id) { this.id = id; }
    public byte[] getId() { return id; }
}
''',
    'android/nfc/TagLostException.java': '''package android.nfc;
public final class TagLostException extends java.io.IOException {}
''',
    'android/nfc/tech/TagTechnology.java': '''package android.nfc.tech;
import android.nfc.Tag;
public abstract class TagTechnology {
    final Tag tag;
    private boolean active;
    TagTechnology(Tag tag) { this.tag = tag; }
    public void connect() { active = true; }
    public void close() { active = false; }
    public boolean isConnected() { return active; }
    public void setTimeout(int timeout) {}
    public int getMaxTransceiveLength() { return 253; }
    public byte[] transceive(byte[] data) throws java.io.IOException {
        tag.calls++;
        if (!active) throw new IllegalStateException("Call connect() first!");
        throw new android.nfc.TagLostException();
    }
}
''',
    'android/nfc/tech/NfcA.java': '''package android.nfc.tech;
import android.nfc.Tag;
public final class NfcA extends TagTechnology {
    NfcA(Tag tag) { super(tag); }
    public static NfcA get(Tag tag) { return new NfcA(tag); }
    public short getSak() { return 0; }
}
''',
    'android/nfc/tech/NfcF.java': '''package android.nfc.tech;
import android.nfc.Tag;
public final class NfcF extends TagTechnology {
    NfcF(Tag tag) { super(tag); }
    public static NfcF get(Tag tag) { return new NfcF(tag); }
}
''',
    'android/os/SystemClock.java': '''package android.os;
public final class SystemClock { public static void sleep(long millis) {} }
''',
    'android/os/Build.java': '''package android.os;
public final class Build { public static final class VERSION { public static int SDK_INT = 35; } }
''',
    'android/content/Context.java': '''package android.content;
public class Context {
    public static final String BLUETOOTH_SERVICE = "bluetooth";
    public Object getSystemService(String name) { return null; }
}
''',
    'android/bluetooth/BluetoothDevice.java': '''package android.bluetooth;
import android.content.Context;
public class BluetoothDevice {
    public static final int TRANSPORT_LE = 2;
    public static final int PHY_LE_2M_MASK = 2;
    public static final int PHY_OPTION_NO_PREFERRED = 0;
    public BluetoothGatt connectGatt(Context context, boolean auto, BluetoothGattCallback callback, int transport) {
        return new BluetoothGatt();
    }
}
''',
    'android/bluetooth/BluetoothAdapter.java': '''package android.bluetooth;
public class BluetoothAdapter {
    public BluetoothDevice getRemoteDevice(String address) { return new BluetoothDevice(); }
    public boolean isEnabled() { return true; }
    public boolean isLe2MPhySupported() { return true; }
}
''',
    'android/bluetooth/BluetoothManager.java': '''package android.bluetooth;
public class BluetoothManager { public BluetoothAdapter getAdapter() { return new BluetoothAdapter(); } }
''',
    'android/bluetooth/BluetoothGattCallback.java': '''package android.bluetooth;
public abstract class BluetoothGattCallback {
    public void onConnectionStateChange(BluetoothGatt gatt, int status, int state) {}
    public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {}
    public void onServicesDiscovered(BluetoothGatt gatt, int status) {}
    public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, int status) {}
    public void onPhyUpdate(BluetoothGatt gatt, int tx, int rx, int status) {}
    public void onCharacteristicWrite(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic, int status) {}
    public void onCharacteristicChanged(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic) {}
}
''',
    'android/bluetooth/BluetoothStatusCodes.java': '''package android.bluetooth;
public final class BluetoothStatusCodes { public static final int SUCCESS = 0; }
''',
    'android/bluetooth/BluetoothGatt.java': '''package android.bluetooth;
public class BluetoothGatt {
    public static final int GATT_SUCCESS = 0;
    public static final int STATE_CONNECTED = 2;
    public static final int STATE_DISCONNECTED = 0;
    public static final int CONNECTION_PRIORITY_HIGH = 1;
    public int writeCalls = 0;
    public boolean requestConnectionPriority(int priority) { return true; }
    public boolean requestMtu(int mtu) { return true; }
    public boolean discoverServices() { return true; }
    public BluetoothGattService getService(java.util.UUID uuid) { return null; }
    public boolean setCharacteristicNotification(BluetoothGattCharacteristic characteristic, boolean enable) { return true; }
    public int writeDescriptor(BluetoothGattDescriptor descriptor, byte[] value) { return GATT_SUCCESS; }
    public boolean writeDescriptor(BluetoothGattDescriptor descriptor) { return true; }
    public boolean setPreferredPhy(int tx, int rx, int options) { return true; }
    public int writeCharacteristic(BluetoothGattCharacteristic characteristic, byte[] value, int type) {
        ++writeCalls;
        return GATT_SUCCESS;
    }
    public boolean writeCharacteristic(BluetoothGattCharacteristic characteristic) { return true; }
    public void disconnect() {}
    public void close() {}
}
''',
    'android/bluetooth/BluetoothGattService.java': '''package android.bluetooth;
public class BluetoothGattService {
    public BluetoothGattCharacteristic getCharacteristic(java.util.UUID uuid) { return null; }
}
''',
    'android/bluetooth/BluetoothGattCharacteristic.java': '''package android.bluetooth;
public class BluetoothGattCharacteristic {
    public static final int WRITE_TYPE_DEFAULT = 2;
    public static final int WRITE_TYPE_NO_RESPONSE = 1;
    public BluetoothGattDescriptor getDescriptor(java.util.UUID uuid) { return new BluetoothGattDescriptor(); }
    public void setWriteType(int type) {}
    public void setValue(byte[] value) {}
    public byte[] getValue() { return new byte[0]; }
}
''',
    'android/bluetooth/BluetoothGattDescriptor.java': '''package android.bluetooth;
public class BluetoothGattDescriptor {
    public static final byte[] ENABLE_NOTIFICATION_VALUE = {1, 0};
    public BluetoothGattCharacteristic getCharacteristic() { return null; }
    public void setValue(byte[] value) {}
}
''',
    'cn/edcbook/nfc/UploadActivity.java': '''package cn.edcbook.nfc;
final class UploadActivity extends android.content.Context {
    boolean ensureBlePermissions() { return true; }
}
''',
}
for relative, contents in stubs.items():
    path = OUT / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(contents, encoding='utf-8')
sources = [
    *OUT.glob('android/**/*.java'),
    OUT / 'cn/edcbook/nfc/SessionLog.java',
    OUT / 'cn/edcbook/nfc/UploadActivity.java',
    JAVA / 'NfcContentProtocol.java',
    JAVA / 'NfcLink.java',
    JAVA / 'NfcFFrame.java',
    JAVA / 'TagDiscovery.java',
    JAVA / 'ConnectionBudget.java',
    JAVA / 'BleContentUuids.java',
    JAVA / 'BleTransferManager.java',
    JAVA / 'BleTransferSession.java',
    JAVA / 'NfcBleTransport.java',
    HERE / 'BleTransferSessionHostTest.java',
    HERE / 'BleTransferManagerHostTest.java',
    HERE / 'NfcTransferHostTest.java',
]
subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(OUT / 'classes'),
                *map(str, sources)], cwd=ROOT, check=True, timeout=120)
for suite in ('NfcTransferHostTest', 'BleTransferSessionHostTest'):
    subprocess.run(['java', '-cp', str(OUT / 'classes'), 'cn.edcbook.nfc.' + suite],
                   cwd=OUT, check=True, timeout=30)
workspace.cleanup()
