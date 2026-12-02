/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.security;

import org.junit.Test;

import java.nio.charset.Charset;
import java.util.Arrays;

import static org.junit.Assert.*;

public class Base64CodecUTest {

    private static final Charset UTF_8 = Charset.forName("UTF-8");

    @Test
    public void encodesAndDecodesRfc4648Vectors() {
        String[][] vectors = {{"", ""}, {"f", "Zg=="}, {"fo", "Zm8="}, {"foo", "Zm9v"}, {"foob", "Zm9vYg=="},
            {"fooba", "Zm9vYmE="}, {"foobar", "Zm9vYmFy"}};
        for (String[] vector : vectors) {
            assertEquals(vector[1], Base64Codec.encode(vector[0].getBytes(UTF_8)));
            assertEquals(vector[0], new String(Base64Codec.decode(vector[1]), UTF_8));
        }
    }

    @Test
    public void roundTripsBinaryAndUtf8() {
        byte[] all = new byte[256];
        for (int i = 0; i < all.length; i++) {
            all[i] = (byte) i;
        }
        assertTrue(Arrays.equals(all, Base64Codec.decode(Base64Codec.encode(all))));
        assertEquals("üser:pässwörd", new String(Base64Codec.decode(Base64Codec.encode("üser:pässwörd".getBytes(UTF_8))), UTF_8));
    }

    @Test
    public void rejectsMalformedInput() {
        for (String input : Arrays.asList("Zg=", "Zg", "Z===", "Zm9v!", "!!!not-base64!!!", "Zg==Zg==", "Zm=v", "Zm\u00e9v")) {
            try {
                Base64Codec.decode(input);
                fail("expected rejection of " + input);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }
}
