package io.github.isaakrichards.wearout;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Sends texts through the helper on the phone. Main thread only. */
final class Texts {
    static final class Person {
        final String name;
        final String to;
        final String account;

        Person(String name, String to, String account) {
            this.name = name.isEmpty() ? to : name;
            this.to = to;
            this.account = account;
        }

        static Person from(JSONObject o) {
            return new Person(o.optString("n"), o.optString("to"), o.optString("acct"));
        }
    }

    /** An open screen. */
    interface Screen {
        void onTextsChanged();
        /** Returns true if this screen shows the draft, so no notification is needed. */
        boolean isShowing(String to);
        void onSent(String to, boolean confirmed);
    }

    /** Longer than the helper waits for the phone network. */
    private static final int ANSWER_TIMEOUT_MS = 75_000;

    IntConsumer onReplyable = id -> {};
    IntConsumer onSent = id -> {};
    Consumer<String> onUpdate = version -> {};
    Consumer<Drafts.Draft> onUnsent = draft -> {};
    Screen screen;

    List<Person> people = new ArrayList<>();
    /** The search that the people list answers. */
    String peopleQuery;
    String peopleProblem = "";

    private final Context context;
    private final Predicate<JSONObject> link;
    private final Drafts drafts;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Person> replyable = new LinkedHashMap<>();
    private boolean ready;

    Texts(Context context, Predicate<JSONObject> link) {
        this.context = context;
        this.link = link;
        drafts = new Drafts(context);
        // Left over from a stopped service: nobody is waiting for their answer any more.
        for (Drafts.Draft d : drafts.all()) {
            if (d.state.equals(Drafts.SENDING)) unsure(d);
        }
    }

    boolean isReady() {
        return ready;
    }

    void setReady(boolean ready) {
        this.ready = ready;
        if (ready) {
            link.test(TextProtocol.hello(BuildInfo.version(context)));
        } else {
            for (Drafts.Draft d : drafts.all()) {
                if (d.state.equals(Drafts.SENDING)) unsure(d);
            }
        }
        changed();
    }

    void close() {
        main.removeCallbacksAndMessages(null);
        ready = false;
        changed();
    }

    Person replyable(int notification) {
        return replyable.get(notification);
    }

    void find(String query) {
        link.test(TextProtocol.people(query));
    }

    /** Sends the text, or leaves it as a draft that says what went wrong. */
    void send(Drafts.Draft d) {
        if (d.id.isEmpty()) d.id = UUID.randomUUID().toString();
        d.why = "";
        if (!ready || !link.test(TextProtocol.send(d.id, d.to, d.account, d.text))) {
            // An earlier attempt that may have gone out stays marked as such.
            if (!d.state.equals(Drafts.UNSURE)) d.state = Drafts.FAILED;
            d.why = "Not connected to the phone. Kept as a draft.";
            drafts.save(d);
            changed();
            return;
        }
        d.state = Drafts.SENDING;
        drafts.save(d);
        String id = d.id;
        main.postDelayed(() -> {
            Drafts.Draft late = drafts.byId(id);
            if (late != null && late.state.equals(Drafts.SENDING)) {
                unsure(late);
                changed();
            }
        }, ANSWER_TIMEOUT_MS);
        changed();
    }

    void onLine(String line) {
        JSONObject message;
        try {
            message = new JSONObject(line);
        } catch (JSONException e) {
            return;
        }
        switch (message.optString("t")) {
            case "can":
                int notification = message.optInt("nid");
                replyable.remove(notification);
                replyable.put(notification, Person.from(message));
                if (replyable.size() > 30) replyable.remove(replyable.keySet().iterator().next());
                onReplyable.accept(notification);
                break;
            case "people":
                people = new ArrayList<>();
                JSONArray list = message.optJSONArray("list");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o != null) people.add(Person.from(o));
                }
                peopleQuery = message.optString("q");
                peopleProblem = message.optString("why");
                changed();
                break;
            case "sent":
                onResult(message);
                break;
            case "log":
                link.test(TextProtocol.log(BridgeLog.tail(context, 80)));
                break;
            case "update":
                String version = message.optString("v");
                if (Version.isNewer(version, BuildInfo.version(context))) onUpdate.accept(version);
                break;
            default:
                break;
        }
    }

    private void onResult(JSONObject message) {
        Drafts.Draft d = drafts.byId(message.optString("id"));
        if (d == null) return;
        String state = message.optString("state");
        BridgeLog.add(context, "Text result: " + state);
        switch (state) {
            case "sent":
            case "passed":
                drafts.remove(d.to);
                if (d.notification != 0) onSent.accept(d.notification);
                if (screen != null) screen.onSent(d.to, state.equals("sent"));
                break;
            case "failed":
                d.state = Drafts.FAILED;
                d.why = message.optString("why", "It was not sent") + ".";
                drafts.save(d);
                notifyUnlessShown(d);
                break;
            default:
                unsure(d);
                break;
        }
        changed();
    }

    private void unsure(Drafts.Draft d) {
        d.state = Drafts.UNSURE;
        d.why = "The phone never confirmed this. Check its Messages before sending again.";
        drafts.save(d);
        notifyUnlessShown(d);
    }

    private void notifyUnlessShown(Drafts.Draft d) {
        if (screen == null || !screen.isShowing(d.to)) onUnsent.accept(d);
    }

    private void changed() {
        if (screen != null) screen.onTextsChanged();
    }
}
