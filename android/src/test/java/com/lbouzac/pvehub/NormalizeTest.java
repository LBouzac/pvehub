package com.lbouzac.pvehub;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class NormalizeTest {
    @Test public void adresses() {
        assertEquals("http://192.168.1.10:8080", MainActivity.normalize(" 192.168.1.10:8080/ "));
        assertEquals("https://hub.tail.ts.net", MainActivity.normalize("https://hub.tail.ts.net"));
        assertEquals("HTTP://x", MainActivity.normalize("HTTP://x"));
        assertEquals("", MainActivity.normalize("  "));
    }
}
