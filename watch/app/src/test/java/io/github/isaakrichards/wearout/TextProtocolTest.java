package io.github.isaakrichards.wearout;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.json.JSONObject;
import org.junit.Test;

public class TextProtocolTest {
    @Test
    public void textSurvivesTheLink() throws Exception {
        String words = "Zoë said \"ok\"\nsee you 👑";
        byte[] sent = BangleProtocol.encode(TextProtocol.send("id1", "+18505550100", "", words));
        LineAssembler phone = new LineAssembler();
        JSONObject got = null;
        for (byte[] packet : BangleProtocol.split(sent, 20)) {
            List<String> lines = phone.feed(packet);
            if (!lines.isEmpty()) got = new JSONObject(lines.get(0));
        }
        assertEquals("send", got.getString("t"));
        assertEquals("+18505550100", got.getString("to"));
        assertEquals(words, got.getString("text"));
    }

    @Test
    public void recognisesPhoneNumbers() {
        assertEquals("+18505550100", TextProtocol.number("+1 (850) 555-0100"));
        assertEquals("72645", TextProtocol.number("72645"));
        assertNull(TextProtocol.number("Mom"));
        assertNull(TextProtocol.number("12"));
        assertNull(TextProtocol.number(""));
    }
}
