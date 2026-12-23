package io.github.isaakrichards.wearout;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import java.util.ArrayDeque;
import java.util.UUID;

/**
 * Nordic UART peripheral. All state lives on the main thread.
 * "The phone" is whichever device subscribes to our service: the server callback
 * also reports unrelated links, such as earbuds, which must be left alone.
 */
@SuppressLint("MissingPermission") // BridgeService checks before starting
final class BleUart {
    interface Listener {
        void onReady(boolean ready);
        void onLine(String line);
        void onLog(String text);
    }

    static final UUID SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID FROM_PHONE = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID TO_PHONE = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int MAX_QUEUED_PACKETS = 2000;
    private static final int RETRY_MS = 15_000;
    static final int PAIRING_WINDOW_MS = 120_000;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LineAssembler lines = new LineAssembler();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();

    private BluetoothGattServer server;
    private BluetoothGattCharacteristic toPhone;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothDevice phone;
    private BluetoothDevice newcomer; // connected but not bonded
    private long pairingUntil;
    private int mtu = 23;
    private boolean sending;
    private boolean running;

    BleUart(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    boolean isReady() {
        return phone != null;
    }

    boolean isPairing() {
        return SystemClock.elapsedRealtime() < pairingUntil;
    }

    /**
     * Wear OS may ignore a pairing request from a phone, so the watch asks instead.
     * Only inside a short window opened by the wearer: a bond we start ourselves
     * may complete without any prompt here.
     */
    void allowPairing() {
        pairingUntil = SystemClock.elapsedRealtime() + PAIRING_WINDOW_MS;
        listener.onLog("Pairing allowed for 2 minutes");
        if (newcomer != null) bond(newcomer);
    }

    private void bond(BluetoothDevice device) {
        listener.onLog("Asking " + device.getAddress() + " to pair: " + device.createBond());
    }

    void onBondState(BluetoothDevice device, int state) {
        if (state != BluetoothDevice.BOND_BONDED) return;
        if (device.equals(newcomer)) newcomer = null;
        pairingUntil = 0;
    }

    void start() {
        if (running) return;
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            listener.onLog("Bluetooth is off; waiting");
            return;
        }
        server = manager.openGattServer(context, callback);
        if (server == null) {
            listener.onLog("Could not open the GATT server");
            main.postDelayed(this::start, RETRY_MS);
            return;
        }
        running = true;

        // Encrypted access forces a bond, so a passer-by cannot read or inject messages.
        BluetoothGattCharacteristic fromPhone = new BluetoothGattCharacteristic(FROM_PHONE,
                BluetoothGattCharacteristic.PROPERTY_WRITE
                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED);
        toPhone = new BluetoothGattCharacteristic(TO_PHONE,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED);
        toPhone.addDescriptor(new BluetoothGattDescriptor(CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED
                        | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED));
        BluetoothGattService service =
                new BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        service.addCharacteristic(fromPhone);
        service.addCharacteristic(toPhone);
        if (!server.addService(service)) {
            listener.onLog("Could not add the UART service");
            restartLater();
        }
    }

    void stop() {
        main.removeCallbacksAndMessages(null);
        running = false;
        stopAdvertising();
        setPhone(null);
        newcomer = null;
        pairingUntil = 0;
        if (server != null) server.close();
        server = null;
    }

    void send(byte[] message) {
        if (phone == null) return;
        if (queue.size() > MAX_QUEUED_PACKETS) {
            listener.onLog("Send queue is full; message dropped");
            return;
        }
        // Fixed when queued. An MTU never shrinks during a connection.
        queue.addAll(BangleProtocol.split(message, Math.min(mtu - 3, 244)));
        sendNext();
    }

    private void sendNext() {
        if (sending || phone == null || queue.isEmpty()) return;
        int result = server.notifyCharacteristicChanged(phone, toPhone, false, queue.peek());
        if (result == BluetoothStatusCodes.SUCCESS) {
            queue.remove();
            sending = true; // until onNotificationSent
        } else {
            main.postDelayed(this::sendNext, 100);
        }
    }

    private void setPhone(BluetoothDevice device) {
        boolean changed = (phone == null) != (device == null);
        phone = device;
        queue.clear();
        lines.reset();
        sending = false;
        if (changed) listener.onReady(device != null);
    }

    private void restartLater() {
        main.postDelayed(() -> {
            stop();
            start();
        }, RETRY_MS);
    }

    private void startAdvertising() {
        if (!running) return;
        stopAdvertising();
        advertiser = context.getSystemService(BluetoothManager.class).getAdapter().getBluetoothLeAdvertiser();
        if (advertiser == null) {
            listener.onLog("This watch refuses BLE advertising");
            return;
        }
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        // The UUID fills most of the 31 bytes, so the name goes in the scan response.
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build();
        AdvertiseData scanResponse = new AdvertiseData.Builder().setIncludeDeviceName(true).build();
        advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback);
    }

    private void stopAdvertising() {
        if (advertiser != null) {
            try {
                advertiser.stopAdvertising(advertiseCallback);
            } catch (IllegalStateException ignored) {
                // Bluetooth is already off
            }
        }
        advertiser = null;
    }

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settings) {
            main.post(() -> listener.onLog("Advertising"));
        }

        @Override
        public void onStartFailure(int error) {
            main.post(() -> {
                listener.onLog("Advertising failed, code " + error);
                main.postDelayed(() -> {
                    if (phone == null) startAdvertising();
                }, RETRY_MS);
            });
        }
    };

    private final BluetoothGattServerCallback callback = new BluetoothGattServerCallback() {
        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            main.post(() -> {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    startAdvertising();
                } else {
                    listener.onLog("Adding the service failed, status " + status);
                    restartLater();
                }
            });
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int state) {
            main.post(() -> {
                listener.onLog((state == BluetoothProfile.STATE_CONNECTED ? "Link up " : "Link down ")
                        + device.getAddress() + " status " + status + " bond " + device.getBondState());
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    if (device.getBondState() == BluetoothDevice.BOND_NONE) {
                        newcomer = device;
                        if (isPairing()) bond(device);
                    }
                } else if (device.equals(newcomer)) {
                    newcomer = null;
                }
                if (state == BluetoothProfile.STATE_DISCONNECTED && device.equals(phone)) {
                    setPhone(null);
                    mtu = 23;
                    startAdvertising();
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int value) {
            main.post(() -> {
                if (phone == null || device.equals(phone)) mtu = value;
            });
        }

        @Override
        public void onDescriptorReadRequest(BluetoothDevice device, int request, int offset,
                BluetoothGattDescriptor descriptor) {
            main.post(() -> respond(device, request, BluetoothGatt.GATT_SUCCESS,
                    device.equals(phone) ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE));
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int request,
                BluetoothGattDescriptor descriptor, boolean prepared, boolean responseNeeded,
                int offset, byte[] value) {
            main.post(() -> {
                boolean enable = value != null && value.length > 0 && (value[0] & 1) != 0;
                boolean busy = phone != null && !device.equals(phone);
                if (responseNeeded) {
                    respond(device, request,
                            busy ? BluetoothGatt.GATT_FAILURE : BluetoothGatt.GATT_SUCCESS, null);
                }
                if (busy) return;
                if (enable) {
                    stopAdvertising();
                    setPhone(device);
                } else if (phone != null) {
                    setPhone(null);
                    startAdvertising();
                }
            });
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int request,
                BluetoothGattCharacteristic characteristic, boolean prepared, boolean responseNeeded,
                int offset, byte[] value) {
            main.post(() -> {
                boolean accept = !prepared && device.equals(phone);
                if (responseNeeded) {
                    respond(device, request, accept ? BluetoothGatt.GATT_SUCCESS
                            : BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, null);
                }
                if (!accept || value == null) return;
                for (String line : lines.feed(value)) listener.onLine(line);
            });
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            main.post(() -> {
                if (!device.equals(phone)) return;
                sending = false;
                sendNext();
            });
        }
    };

    private void respond(BluetoothDevice device, int request, int status, byte[] value) {
        if (server != null) server.sendResponse(device, request, status, 0, value);
    }
}
