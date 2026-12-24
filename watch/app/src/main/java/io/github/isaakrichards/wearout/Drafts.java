package io.github.isaakrichards.wearout;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Unsent texts, one per phone number, kept on the watch. */
final class Drafts {
    static final String WRITING = "";
    static final String SENDING = "sending";
    static final String FAILED = "failed";
    /** It may have gone out: the phone never confirmed. */
    static final String UNSURE = "unsure";

    static final class Draft {
        String to = "";
        String name = "";
        String account = "";
        String text = "";
        /** Names this exact text to the phone, which never sends the same id twice. */
        String id = "";
        String state = WRITING;
        String why = "";
        int notification;
        long time;

        Texts.Person person() {
            return new Texts.Person(name, to, account);
        }
    }

    private final SharedPreferences prefs;

    Drafts(Context context) {
        prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE);
    }

    Draft get(String to) {
        String saved = prefs.getString(to, null);
        if (saved == null) return null;
        try {
            JSONObject o = new JSONObject(saved);
            Draft d = new Draft();
            d.to = to;
            d.name = o.optString("name", to);
            d.account = o.optString("account");
            d.text = o.optString("text");
            d.id = o.optString("id");
            d.state = o.optString("state");
            d.why = o.optString("why");
            d.notification = o.optInt("notification");
            d.time = o.optLong("time");
            return d;
        } catch (JSONException e) {
            return null;
        }
    }

    Draft byId(String id) {
        for (Draft d : all()) {
            if (!id.isEmpty() && d.id.equals(id)) return d;
        }
        return null;
    }

    /** Newest first. */
    List<Draft> all() {
        List<Draft> all = new ArrayList<>();
        for (String to : prefs.getAll().keySet()) {
            Draft d = get(to);
            if (d != null) all.add(d);
        }
        all.sort((a, b) -> Long.compare(b.time, a.time));
        return all;
    }

    void save(Draft d) {
        d.time = System.currentTimeMillis();
        try {
            prefs.edit().putString(d.to, new JSONObject()
                    .put("name", d.name)
                    .put("account", d.account)
                    .put("text", d.text)
                    .put("id", d.id)
                    .put("state", d.state)
                    .put("why", d.why)
                    .put("notification", d.notification)
                    .put("time", d.time)
                    .toString()).apply();
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
    }

    void remove(String to) {
        prefs.edit().remove(to).apply();
    }
}
