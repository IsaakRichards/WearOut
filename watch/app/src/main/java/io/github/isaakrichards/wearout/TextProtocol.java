package io.github.isaakrichards.wearout;

import org.json.JSONException;
import org.json.JSONObject;

/** Messages exchanged with phone/daemon. */
final class TextProtocol {
    private TextProtocol() {}

    static JSONObject people(String query) {
        return json("t", "people", "q", query);
    }

    static JSONObject send(String id, String to, String account, String text) {
        return json("t", "send", "id", id, "to", to, "acct", account, "text", text);
    }

    static JSONObject hello(String version) {
        return json("t", "hello", "v", version);
    }

    static JSONObject log(String text) {
        return json("t", "log", "text", text);
    }

    /** The digits of a typed phone number, or null if it is not one. */
    static String number(String typed) {
        String s = typed.replaceAll("[ ().\\-]", "");
        return s.matches("\\+?[0-9]{3,20}") ? s : null;
    }

    private static JSONObject json(String... pairs) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) o.put(pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
