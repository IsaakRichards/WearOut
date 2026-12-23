package io.github.isaakrichards.wearout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;

public class ProtocolTest {
    /** Mirrors UARTService::tx in Amazfish: 20-byte packets. */
    private static List<String> fromAmazfish(LineAssembler lines, String text) {
        List<String> out = new ArrayList<>();
        for (byte[] p : BangleProtocol.split(text.getBytes(StandardCharsets.UTF_8), 20)) out.addAll(lines.feed(p));
        return out;
    }

    /** Mirrors UARTService::characteristicChanged in Amazfish: mid(0, p - 1). */
    private static List<String> toAmazfish(List<byte[]> packets) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (byte[] p : packets) all.write(p, 0, p.length);
        String s = new String(all.toByteArray(), StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>();
        for (int p; (p = s.indexOf('\n')) >= 0; s = s.substring(p + 1)) out.add(s.substring(0, p - 1));
        return out;
    }

    @Test
    public void readsNotificationAfterConnectNoise() throws Exception {
        List<String> got = fromAmazfish(new LineAssembler(), "\u0003\u0010setTime(1);E.setTimeZone(-6);\n"
                + "\u0010GB({\"t\":\"notify\",\"id\":7,\"title\":\"Zoë 👑\",\"body\":\"line1\\nline (2)\"})\n");
        assertEquals(2, got.size());
        assertNull(BangleProtocol.parse(got.get(0)));
        JSONObject m = BangleProtocol.parse(got.get(1));
        assertEquals("notify", m.getString("t"));
        assertEquals("Zoë 👑", m.getString("title"));
        assertEquals("line1\nline (2)", m.getString("body"));
    }

    @Test
    public void ctrlCDropsHalfALine() throws Exception {
        List<String> got = fromAmazfish(new LineAssembler(), "GB({\"t\":\"no\u0003\u0010GB({\"t\":\"call\"})\n");
        assertEquals("call", BangleProtocol.parse(got.get(0)).getString("t"));
    }

    @Test
    public void overlongLineIsDroppedAndRecovers() throws Exception {
        LineAssembler lines = new LineAssembler();
        assertTrue(lines.feed(new byte[LineAssembler.MAX_LINE + 10]).isEmpty());
        assertEquals(List.of("ok"), lines.feed("x\nok\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void brokenJsonIsIgnored() throws Exception {
        assertNull(BangleProtocol.parse("GB({\"t\":)"));
        assertNull(BangleProtocol.parse("GB("));
        assertNull(BangleProtocol.parse(""));
    }

    @Test
    public void repliesSurviveAmazfishParser() throws Exception {
        List<byte[]> packets = new ArrayList<>();
        packets.addAll(BangleProtocol.split(BangleProtocol.encode(BangleProtocol.battery(83, true)), 20));
        packets.addAll(BangleProtocol.split(BangleProtocol.encode(BangleProtocol.call(false)), 20));
        List<String> got = toAmazfish(packets);
        assertEquals(83, new JSONObject(got.get(0)).getInt("bat"));
        assertEquals("REJECT", new JSONObject(got.get(1)).getString("n"));
    }

    @Test
    public void syncRequestsAlwaysEnd() throws Exception {
        assertEquals("end", BangleProtocol.emptySyncReply("actfetch").getString("state"));
        JSONObject tracks = BangleProtocol.emptySyncReply("listRecs");
        assertEquals("actTrk", tracks.getString("t"));
        assertFalse(tracks.has("lines"));
        assertNull(BangleProtocol.emptySyncReply("notify"));
    }
}
