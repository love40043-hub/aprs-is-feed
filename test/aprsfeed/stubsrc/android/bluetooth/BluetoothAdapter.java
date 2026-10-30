package android.bluetooth;

import java.io.IOException;
import java.util.Set;

/** Compile-time stub for android.bluetooth.BluetoothAdapter. */
public final class BluetoothAdapter {

    public static BluetoothAdapter getDefaultAdapter() {
        return null;
    }

    public boolean isEnabled() {
        return true;
    }

    public void cancelDiscovery() {
    }

    public BluetoothDevice getRemoteDevice(String address) {
        return null;
    }

    public Set<BluetoothDevice> getBondedDevices() {
        return null;
    }
}
