package io.github.isaakrichards.wearout;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;

/** Log that survives the process being killed. Never put message contents in it. */
final class BridgeLog {
    private static final String TAG = "WearOut";
    private static final long MAX_BYTES = 128 * 1024;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");

    private BridgeLog() {}

    static synchronized void add(Context context, String text) {
        Log.i(TAG, text);
        File file = file(context);
        if (file.length() > MAX_BYTES) file.renameTo(new File(context.getFilesDir(), "bridge.old.log"));
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write((LocalDateTime.now().format(TIME) + " " + text + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "log write failed", e);
        }
    }

    static synchronized String tail(Context context, int count) {
        try {
            List<String> lines = Files.readAllLines(file(context).toPath());
            List<String> last = lines.subList(Math.max(0, lines.size() - count), lines.size());
            Collections.reverse(last);
            return String.join("\n", last);
        } catch (IOException e) {
            return "";
        }
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "bridge.log");
    }
}
