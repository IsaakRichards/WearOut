package io.github.isaakrichards.wearout;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VersionTest {
    @Test
    public void comparesNumbersNotLetters() {
        assertTrue(Version.isNewer("0.10.0", "0.9.9"));
        assertTrue(Version.isNewer("1.0.0", "0.99.99"));
        assertFalse(Version.isNewer("0.3.0", "0.3.0"));
        assertFalse(Version.isNewer("0.2.9", "0.3.0"));
        assertFalse(Version.isNewer("latest", "0.3.0"));
        assertFalse(Version.isNewer("", "0.3.0"));
    }
}
