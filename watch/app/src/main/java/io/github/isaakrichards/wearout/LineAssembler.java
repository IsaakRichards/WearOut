package io.github.isaakrichards.wearout;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Rebuilds text lines from the 20-byte packets Amazfish writes. */
final class LineAssembler {
    static final int MAX_LINE = 64 * 1024;

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private boolean overflow;

    /** Returns every line completed by this packet. Splits on bytes, so UTF-8 cut by a packet edge survives. */
    List<String> feed(byte[] packet) {
        List<String> lines = new ArrayList<>();
        for (byte b : packet) {
            if (b == '\n') {
                if (!overflow) lines.add(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                reset();
            } else if (b == 0x03) { // Ctrl-C: Espruino clears the line being typed
                reset();
            } else if (b != 0x10 && b != '\r') { // 0x10 only turns echo off
                if (buffer.size() < MAX_LINE) buffer.write(b);
                else overflow = true;
            }
        }
        return lines;
    }

    void reset() {
        buffer.reset();
        overflow = false;
    }
}
