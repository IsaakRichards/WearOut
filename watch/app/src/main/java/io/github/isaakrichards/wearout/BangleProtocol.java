package io.github.isaakrichards.wearout;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** The Bangle.js ("Gadgetbridge") text protocol, as spoken by Amazfish. */
final class BangleProtocol {
    private BangleProtocol() {}

    /** The JSON inside a GB({...}) line, or null for raw JavaScript, which we cannot run. */
    static JSONObject parse(String line) {
        String s = line.trim();
        if (!s.startsWith("GB(") || !s.endsWith(")")) return null;
        try {
            return new JSONObject(s.substring(3, s.length() - 1));
        } catch (JSONException e) {
            return null;
        }
    }

    /** Amazfish drops the byte before each newline, so the line must end in CR LF. */
    static byte[] encode(JSONObject message) {
        return (message + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    static List<byte[]> split(byte[] data, int size) {
        List<byte[]> packets = new ArrayList<>();
        for (int i = 0; i < data.length; i += size) {
            packets.add(Arrays.copyOfRange(data, i, Math.min(data.length, i + size)));
        }
        return packets;
    }

    static JSONObject version(String firmware) {
        return json("t", "ver", "fw", firmware, "hw", 4);
    }

    static JSONObject battery(int percent, boolean charging) {
        return json("t", "status", "bat", percent, "chg", charging ? 1 : 0);
    }

    static JSONObject music(String action) {
        return json("t", "music", "n", action);
    }

    static JSONObject call(boolean accept) {
        return json("t", "call", "n", accept ? "ACCEPT" : "REJECT");
    }

    static JSONObject findPhone(boolean ring) {
        return json("t", "findPhone", "n", ring);
    }

    /**
     * Reply to requests that Amazfish waits on. It blocks further syncs until
     * answered, so say "nothing to send". Returns null if no reply is due.
     */
    static JSONObject emptySyncReply(String type) {
        switch (type) {
            case "actfetch":
                return json("t", "actfetch", "state", "end", "count", 0);
            case "listRecs":
                // An empty actTrksList would leave Amazfish waiting. A track without lines ends the sync.
                return json("t", "actTrk", "log", "", "cnt", 0);
            default:
                return null;
        }
    }

    private static JSONObject json(Object... pairs) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
