package io.github.isaakrichards.wearout;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

/** Status, a few phone controls and the log, stacked in one scrolling column. */
public final class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView music;
    private TextView log;
    private Button toggle;
    private Button battery;
    private Button pair;
    private Button update;
    private TextView updateNote;
    private View controls;
    private boolean ringing;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        // Keeps text clear of the curved edge of a round screen.
        int side = getResources().getDisplayMetrics().widthPixels / 9;
        column.setPadding(side, side * 2, side, side * 3);

        status = text(column, 16);
        toggle = button(column, "", v -> toggle());
        button(column, "Messages", v -> startActivity(new Intent(this, PeopleActivity.class)));
        pair = button(column, "Pair phone", v -> {
            if (BridgeService.instance != null) BridgeService.instance.allowPairing();
        });
        battery = button(column, "Allow background use", v -> askBatteryExemption());

        LinearLayout phone = new LinearLayout(this);
        phone.setOrientation(LinearLayout.VERTICAL);
        music = text(phone, 14);
        LinearLayout keys = new LinearLayout(this);
        mediaKey(keys, "⏮", "Previous track", "previous");
        mediaKey(keys, "⏯", "Play or pause", "playpause");
        mediaKey(keys, "⏭", "Next track", "next");
        phone.addView(keys);
        button(phone, "Find phone", v -> {
            ringing = !ringing;
            send(BangleProtocol.findPhone(ringing));
            ((Button) v).setText(ringing ? "Stop ringing" : "Find phone");
        });
        column.addView(phone, fullWidth());
        controls = phone;

        update = button(column, "", v -> update());
        updateNote = text(column, 13);
        log = text(column, 11);
        log.setGravity(Gravity.START);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);
        scroll.setFocusableInTouchMode(true);
        scroll.requestFocus(); // the crown scrolls whichever view has focus
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onPause() {
        main.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private void refresh() {
        BridgeService service = BridgeService.instance;
        boolean connected = service != null && service.isConnected();
        status.setText(service == null ? "Bridge is off"
                : connected ? "Connected to Amazfish" : "Waiting for Amazfish");
        toggle.setText(service == null ? "Start bridge" : "Stop bridge");
        pair.setVisibility(service != null && !connected ? View.VISIBLE : View.GONE);
        pair.setText(service != null && service.isPairing() ? "Pairing…" : "Pair phone");
        controls.setVisibility(connected ? View.VISIBLE : View.GONE);
        if (connected) {
            music.setText(service.track.isEmpty() ? "No music"
                    : (service.playing ? "▶ " : "⏸ ") + service.track);
        }
        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        battery.setVisibility(exempt ? View.GONE : View.VISIBLE);
        update.setEnabled(!Updater.busy);
        update.setText(Updater.available.isEmpty() ? "Check for updates" : "Install " + Updater.available);
        updateNote.setText(Updater.message.isEmpty() ? "Version " + BuildInfo.version(this) : Updater.message);
        log.setText(BridgeLog.tail(this, 40));
        main.postDelayed(this::refresh, 1000);
    }

    private void update() {
        if (Updater.available.isEmpty()) {
            Updater.check(this);
        } else if (getPackageManager().canRequestPackageInstalls()) {
            Updater.install(this);
        } else {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (ActivityNotFoundException e) {
                Updater.message = "Installing is not allowed yet. See the README for the ADB command";
            }
        }
    }

    private void toggle() {
        if (BridgeService.instance != null) {
            BridgeService.prefs(this).edit().putBoolean("enabled", false).apply();
            stopService(new Intent(this, BridgeService.class));
        } else {
            requestPermissions(BridgeService.PERMISSIONS, 1); // answers at once if already granted
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (!BridgeService.hasPermissions(this)) {
            Toast.makeText(this, "Allow Nearby devices for WearOut in Settings", Toast.LENGTH_LONG).show();
            return;
        }
        BridgeService.prefs(this).edit().putBoolean("enabled", true).apply();
        BridgeService.start(this);
    }

    @SuppressLint("BatteryLife") // a companion link must run all day
    private void askBatteryExemption() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No such screen here. Use the ADB command in the README.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void send(JSONObject message) {
        if (BridgeService.instance != null) BridgeService.instance.send(message);
    }

    private TextView text(LinearLayout parent, int sp) {
        TextView view = new TextView(this);
        view.setTextSize(sp);
        view.setGravity(Gravity.CENTER);
        parent.addView(view, fullWidth());
        return view;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener onClick) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setOnClickListener(onClick);
        parent.addView(view, fullWidth());
        return view;
    }

    private void mediaKey(LinearLayout row, String symbol, String description, String action) {
        Button view = new Button(this);
        view.setText(symbol);
        view.setContentDescription(description);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setOnClickListener(v -> send(BangleProtocol.music(action)));
        row.addView(view, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
    }

    private static LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }
}
