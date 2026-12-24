package io.github.isaakrichards.wearout;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Fetches new versions from GitHub over the watch's own Wi-Fi. State is for the main thread. */
final class Updater {
    private static final String LATEST =
            "https://api.github.com/repos/IsaakRichards/WearOut/releases/latest";
    private static final String FILES =
            "https://github.com/IsaakRichards/WearOut/releases/download/";
    private static final String APK = "wearout-watch.apk";
    private static final long MAX_BYTES = 100L << 20;
    private static final int WIFI_TIMEOUT_MS = 30_000;

    /** What to tell the wearer. */
    static String message = "";
    /** The newer version that was found, or empty. */
    static String available = "";
    static boolean busy;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static JSONObject asset;

    private Updater() {}

    private interface Job {
        void run(Network network) throws IOException, JSONException, GeneralSecurityException;
    }

    static void check(Context context) {
        Context app = context.getApplicationContext();
        available = "";
        start(app, "Checking…", network -> {
            JSONObject release;
            try (InputStream in = open(network, LATEST)) {
                release = new JSONObject(new String(readAll(in), "UTF-8"));
            }
            String version = release.getString("tag_name").replaceFirst("^v", "");
            JSONObject found = null;
            JSONArray assets = release.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                if (APK.equals(assets.getJSONObject(i).getString("name"))) found = assets.getJSONObject(i);
            }
            if (found == null) throw new IOException("release has no watch app");
            JSONObject apk = found;
            boolean newer = Version.isNewer(version, BuildInfo.version(app));
            MAIN.post(() -> {
                asset = newer ? apk : null;
                available = newer ? version : "";
                finish(newer ? "Version " + version + " is available" : "This is the newest version");
            });
        });
    }

    static void install(Context context) {
        Context app = context.getApplicationContext();
        JSONObject apk = asset;
        if (apk == null) return;
        start(app, "Downloading…", network -> {
            File file = new File(app.getCacheDir(), APK);
            try {
                download(network, apk, file);
                hand(app, file);
            } finally {
                file.delete();
            }
            // Android now asks the wearer, or installs and restarts the app.
            MAIN.post(() -> finish("Installing… Confirm if asked"));
        });
    }

    static void finish(String text) {
        busy = false;
        message = text;
    }

    private static void start(Context app, String text, Job job) {
        if (busy) return;
        busy = true;
        message = text;
        withWifi(app, network -> new Thread(() -> {
            try {
                if (network == null) throw new IOException("no Wi-Fi");
                job.run(network);
            } catch (IOException | JSONException | GeneralSecurityException | RuntimeException e) {
                BridgeLog.add(app, "Update: " + e);
                MAIN.post(() -> finish(network == null ? "No Wi-Fi. Connect the watch to Wi-Fi first"
                        : "The update failed. See the log"));
            }
        }, "updater").start());
    }

    /** Wear OS keeps Wi-Fi off until an app asks for it. */
    private static void withWifi(Context app, Consumer<Network> use) {
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        manager.requestNetwork(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build(), new ConnectivityManager.NetworkCallback() {
            private boolean used;

            @Override
            public void onAvailable(Network network) {
                once(network);
            }

            @Override
            public void onUnavailable() {
                once(null);
            }

            private void once(Network network) {
                if (used) return;
                used = true;
                use.accept(network);
                if (network != null) {
                    // Keep Wi-Fi up while the job runs, then let it sleep again.
                    MAIN.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (busy) MAIN.postDelayed(this, 2000);
                            else release();
                        }
                    }, 2000);
                }
            }

            private void release() {
                manager.unregisterNetworkCallback(this);
            }
        }, MAIN, WIFI_TIMEOUT_MS);
    }

    private static InputStream open(Network network, String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) network.openConnection(new URL(url));
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(30_000);
        connection.setRequestProperty("User-Agent", "WearOut");
        if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
            throw new IOException("GitHub answered " + connection.getResponseCode());
        }
        return connection.getInputStream();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, n);
            if (out.size() > 1 << 20) throw new IOException("answer is too long");
        }
        return out.toByteArray();
    }

    private static void download(Network network, JSONObject apk, File file)
            throws IOException, JSONException, GeneralSecurityException {
        String url = apk.getString("browser_download_url");
        String digest = apk.optString("digest");
        long size = apk.getLong("size");
        if (!url.startsWith(FILES) || !digest.startsWith("sha256:") || size <= 0 || size > MAX_BYTES) {
            throw new IOException("the release's watch app looks wrong");
        }
        MessageDigest sum = MessageDigest.getInstance("SHA-256");
        long done = 0;
        try (InputStream in = open(network, url); OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                done += n;
                if (done > size) throw new IOException("the download is too long");
                sum.update(buffer, 0, n);
                out.write(buffer, 0, n);
                int percent = (int) (done * 100 / size);
                MAIN.post(() -> {
                    if (busy) message = "Downloading… " + percent + "%";
                });
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : sum.digest()) hex.append(String.format("%02x", b));
        if (!digest.equals("sha256:" + hex)) throw new IOException("the download is damaged");
    }

    private static void hand(Context app, File file) throws IOException {
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        // Takes effect once this app has installed itself before. Until then Android asks.
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (OutputStream out = session.openWrite(APK, 0, file.length())) {
                Files.copy(file.toPath(), out);
                session.fsync(out);
            }
            // Android fills in the result, so this one intent has to be mutable.
            session.commit(PendingIntent.getBroadcast(app, id,
                    new Intent(app, UpdateReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE).getIntentSender());
        }
    }
}
