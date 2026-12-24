package io.github.isaakrichards.wearout;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/** Keeps the link alive and turns Amazfish messages into watch notifications. */
public final class BridgeService extends Service implements BleUart.Listener {
    static final String[] PERMISSIONS = {
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.POST_NOTIFICATIONS,
    };

    /** Amazfish recognises the watch by this prefix. Keep it under 29 bytes. */
    private static final String BLUETOOTH_NAME = "Bangle.js Watch4";
    private static final String NAME_PREFIX = "Bangle.js";

    private static final String ACTION_ANSWER = "answer";
    private static final String ACTION_REJECT = "reject";
    private static final String CHANNEL_LINK = "link";
    private static final String CHANNEL_MESSAGES = "messages";
    private static final String CHANNEL_CALLS = "calls";
    private static final String TAG_MESSAGE = "message";
    private static final String TAG_UNSENT = "unsent";
    private static final int ID_LINK = 1;
    private static final int ID_CALL = 2;
    private static final int ID_UPDATE = 3;

    /** Set while the service lives. Main thread only. */
    static BridgeService instance;

    String track = "";
    boolean playing;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager notifications;
    Texts texts;
    private BleUart uart;
    private int battery = -1;
    /** Recent notifications, so that a Reply button can be added when the helper names the sender. */
    private final Map<Integer, JSONObject> shown = new LinkedHashMap<>();
    private final Map<Integer, Long> arrivals = new HashMap<>();
    private boolean charging;

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("bridge", MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static boolean hasPermissions(Context context) {
        // Notifications may be refused: the link still works without them.
        return granted(context, PERMISSIONS[0]) && granted(context, PERMISSIONS[1]);
    }

    private static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static void start(Context context) {
        if (!hasPermissions(context)) {
            BridgeLog.add(context, "Bluetooth permission is missing");
            return;
        }
        context.startForegroundService(new Intent(context, BridgeService.class));
    }

    boolean isConnected() {
        return uart != null && uart.isReady(uart.amazfish);
    }

    boolean isPairing() {
        return uart != null && uart.isPairing();
    }

    void allowPairing() {
        if (uart != null) uart.allowPairing();
    }

    void send(JSONObject message) {
        if (uart != null) uart.send(uart.amazfish, BangleProtocol.encode(message));
    }

    void cancelMessage(int id) {
        notifications.cancel(TAG_MESSAGE, id);
    }

    /** The helper has told us who sent this notification. */
    private void addReply(int id) {
        JSONObject message = shown.get(id);
        if (message == null) return; // it has not arrived yet
        for (StatusBarNotification active : notifications.getActiveNotifications()) {
            if (TAG_MESSAGE.equals(active.getTag()) && active.getId() == id) {
                postMessage(message);
                return;
            }
        }
    }

    private void showUpdate(String version) {
        notifications.notify(ID_UPDATE, new Notification.Builder(this, CHANNEL_LINK)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentTitle("WearOut " + version + " is available")
                .setContentText("Open to update")
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build());
    }

    private void showUnsent(Drafts.Draft draft) {
        PendingIntent open = PendingIntent.getActivity(this, draft.to.hashCode(),
                ComposeActivity.intent(this, draft.person(), 0),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        notifications.notify(TAG_UNSENT, draft.to.hashCode(), new Notification.Builder(this, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentTitle("Text to " + draft.name)
                .setContentText(draft.why)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        notifications = getSystemService(NotificationManager.class);
        createChannels();
        BridgeLog.add(this, "Service created");
        if (!hasPermissions(this)) {
            stopSelf();
            return;
        }
        startForeground(ID_LINK, linkNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);

        uart = new BleUart(this, this);
        texts = new Texts(this, message -> uart.send(uart.texts, BangleProtocol.encode(message)));
        texts.onReplyable = this::addReply;
        texts.onUnsent = this::showUnsent;
        texts.onSent = this::cancelMessage;
        texts.onUpdate = this::showUpdate;
        IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
        // Bluetooth runs under its own UID, so NOT_EXPORTED would block its broadcasts.
        // All of these are protected: other apps cannot send them.
        registerReceiver(systemEvents, filter, RECEIVER_EXPORTED);
        startUart();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_ANSWER.equals(action) || ACTION_REJECT.equals(action)) {
            send(BangleProtocol.call(ACTION_ANSWER.equals(action)));
            notifications.cancel(ID_CALL);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        BridgeLog.add(this, "Service stopped");
        main.removeCallbacksAndMessages(null);
        if (uart != null) {
            unregisterReceiver(systemEvents);
            uart.stop();
            texts.close();
            notifications.cancel(ID_CALL);
            notifications.cancel(ID_LINK); // stopping the link has just updated it
            if (!isEnabled(this)) restoreName();
        }
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void startUart() {
        BluetoothAdapter adapter = adapter();
        if (adapter != null && adapter.isEnabled() && applyName(adapter)) {
            main.postDelayed(uart::start, 2000); // the rename is asynchronous
        } else {
            uart.start();
        }
    }

    private BluetoothAdapter adapter() {
        return getSystemService(BluetoothManager.class).getAdapter();
    }

    /** Returns true if the name had to change. */
    @SuppressLint("MissingPermission")
    private boolean applyName(BluetoothAdapter adapter) {
        String current = adapter.getName();
        if (current != null && current.startsWith(NAME_PREFIX)) return false;
        prefs(this).edit().putString("original_name", current).apply();
        BridgeLog.add(this, "Renaming Bluetooth to " + BLUETOOTH_NAME + ": " + adapter.setName(BLUETOOTH_NAME));
        return true;
    }

    @SuppressLint("MissingPermission")
    private void restoreName() {
        String original = prefs(this).getString("original_name", null);
        BluetoothAdapter adapter = adapter();
        if (original != null && adapter != null && adapter.isEnabled()) adapter.setName(original);
    }

    private final BroadcastReceiver systemEvents = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                int scale = Math.max(1, intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale;
                boolean plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                if (level == battery && plugged == charging) return;
                battery = level;
                charging = plugged;
                send(BangleProtocol.battery(battery, charging));
                return;
            }
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) {
                BluetoothDevice device = intent.getParcelableExtra(
                        BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
                int bond = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                BridgeLog.add(context, "Bond " + device + " is now "
                        + (bond == BluetoothDevice.BOND_BONDED ? "paired"
                                : bond == BluetoothDevice.BOND_BONDING ? "in progress" : "none")
                        + ", reason " + intent.getIntExtra("android.bluetooth.device.extra.REASON", -1));
                if (device != null) uart.onBondState(device, bond);
                return;
            }
            if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(intent.getAction())) {
                BridgeLog.add(context, "Watch received a pairing prompt, variant "
                        + intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1));
                return;
            }
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_ON) {
                BridgeLog.add(context, "Bluetooth on");
                startUart();
            } else if (state == BluetoothAdapter.STATE_TURNING_OFF) {
                BridgeLog.add(context, "Bluetooth off");
                main.removeCallbacksAndMessages(null);
                uart.stop();
            }
        }
    };

    @Override
    public void onReady(BleUart.Channel channel, boolean ready) {
        if (channel == uart.texts) {
            BridgeLog.add(this, ready ? "Texting ready" : "Texting unavailable");
            texts.setReady(ready);
            return;
        }
        BridgeLog.add(this, ready ? "Amazfish connected" : "Amazfish disconnected");
        if (ready) {
            send(BangleProtocol.version("WearOut " + BuildInfo.version(this)));
            if (battery >= 0) send(BangleProtocol.battery(battery, charging));
        } else {
            notifications.cancel(ID_CALL);
            track = "";
            playing = false;
        }
        notifications.notify(ID_LINK, linkNotification());
    }

    @Override
    public void onLog(String text) {
        BridgeLog.add(this, text);
    }

    @Override
    public void onLine(BleUart.Channel channel, String line) {
        if (channel == uart.texts) {
            texts.onLine(line);
            return;
        }
        JSONObject message = BangleProtocol.parse(line);
        if (message == null) return; // JavaScript meant for a real Bangle.js, such as setTime()
        String type = message.optString("t");
        BridgeLog.add(this, "Received " + type);
        JSONObject reply = BangleProtocol.emptySyncReply(type);
        if (reply != null) {
            send(reply);
            return;
        }
        switch (type) {
            case "notify":
                showMessage(message);
                break;
            case "notify-":
                cancelMessage(message.optInt("id"));
                break;
            case "call":
                if ("incoming".equals(message.optString("cmd"))) showCall(message);
                else notifications.cancel(ID_CALL);
                break;
            case "musicinfo":
                String artist = message.optString("artist");
                String title = message.optString("track");
                track = artist.isEmpty() ? title : title + "\n" + artist;
                break;
            case "musicstate":
                playing = "play".equals(message.optString("state"));
                break;
            default:
                break; // weather, calendar and alarms come in a later version
        }
    }

    private void showMessage(JSONObject message) {
        String app = message.optString("sender");
        String title = message.optString("title"); // for a text, the contact's name or number
        String body = message.optString("body");
        // Lengths only: enough to tell a missing name from one the watch does not show.
        BridgeLog.add(this, "Notification from " + app + ": title " + title.length()
                + " characters, body " + body.length());

        int id = message.optInt("id");
        shown.remove(id); // so that it counts as the newest
        shown.put(id, message);
        if (shown.size() > 30) shown.remove(shown.keySet().iterator().next());
        arrivals.put(id, System.currentTimeMillis());
        arrivals.keySet().retainAll(shown.keySet());
        postMessage(message);
    }

    private void postMessage(JSONObject message) {
        int id = message.optInt("id");
        String app = message.optString("sender");
        String title = message.optString("title");
        String body = message.optString("body");
        long when = arrivals.getOrDefault(id, System.currentTimeMillis());
        String from = title.isEmpty() ? app : title;
        Texts.Person replyable = texts.replyable(id);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentTitle(from)
                .setContentText(body)
                .setSubText(app)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setWhen(when)
                .setOnlyAlertOnce(replyable != null) // adding Reply must not buzz again
                .setAutoCancel(true);
        if (replyable != null) {
            PendingIntent reply = PendingIntent.getActivity(this, id,
                    ComposeActivity.intent(this, replyable, id),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            builder.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_watch), "Reply", reply).build());
        }
        if (!from.isEmpty() && !body.isEmpty()) {
            // Wear OS shows the sender of a message, but may leave out a plain title.
            Person sender = new Person.Builder().setName(from).build();
            Person wearer = new Person.Builder().setName("Me").build();
            builder.setStyle(new Notification.MessagingStyle(wearer)
                    .addMessage(body, when, sender));
        }
        notifications.notify(TAG_MESSAGE, id, builder.build());
    }

    private void showCall(JSONObject message) {
        String name = message.optString("name");
        if (name.isEmpty()) name = message.optString("number");
        notifications.notify(ID_CALL, new Notification.Builder(this, CHANNEL_CALLS)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentTitle(name.isEmpty() ? "Unknown caller" : name)
                .setContentText("Incoming call")
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .addAction(action("Answer on phone", ACTION_ANSWER))
                .addAction(action("Reject", ACTION_REJECT))
                .build());
    }

    private Notification.Action action(String label, String action) {
        PendingIntent intent = PendingIntent.getForegroundService(this, 0,
                new Intent(this, BridgeService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_watch), label, intent).build();
    }

    private Notification linkNotification() {
        return new Notification.Builder(this, CHANNEL_LINK)
                .setSmallIcon(R.drawable.ic_watch)
                .setContentTitle(isConnected() ? "Connected to Amazfish" : "Waiting for Amazfish")
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
    }

    private void createChannels() {
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL_LINK, "Link status", NotificationManager.IMPORTANCE_LOW));
        NotificationChannel messages = new NotificationChannel(
                CHANNEL_MESSAGES, "Phone notifications", NotificationManager.IMPORTANCE_HIGH);
        messages.enableVibration(true);
        notifications.createNotificationChannel(messages);
        NotificationChannel calls = new NotificationChannel(
                CHANNEL_CALLS, "Phone calls", NotificationManager.IMPORTANCE_HIGH);
        calls.setVibrationPattern(new long[] {0, 700, 500, 700, 500, 700, 500, 700});
        notifications.createNotificationChannel(calls);
    }
}
