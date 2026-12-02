/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.security;

import java.util.Arrays;

/**
 * Strict RFC 4648 base64 codec. The build targets Java 7, which has no {@code java.util.Base64}.
 */
final class Base64Codec {

    private static final char[] ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    private static final int[] VALUES = new int[128];

    static {
        Arrays.fill(VALUES, -1);
        for (int i = 0; i < ALPHABET.length; i++) {
            VALUES[ALPHABET[i]] = i;
        }
    }

    private Base64Codec() {
    }

    static String encode(byte[] data) {
        StringBuilder out = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int remaining = data.length - i;
            int chunk = (data[i] & 0xff) << 16
                | (remaining > 1 ? (data[i + 1] & 0xff) << 8 : 0)
                | (remaining > 2 ? data[i + 2] & 0xff : 0);
            out.append(ALPHABET[chunk >> 18 & 0x3f]).append(ALPHABET[chunk >> 12 & 0x3f]);
            out.append(remaining > 1 ? ALPHABET[chunk >> 6 & 0x3f] : '=');
            out.append(remaining > 2 ? ALPHABET[chunk & 0x3f] : '=');
        }
        return out.toString();
    }

    /**
     * @throws IllegalArgumentException if {@code encoded} is not valid padded base64
     */
    static byte[] decode(String encoded) {
        int length = encoded.length();
        if (length % 4 != 0) {
            throw new IllegalArgumentException("base64 length must be a multiple of 4");
        }
        int padding = length > 0 && encoded.charAt(length - 1) == '=' ? (encoded.charAt(length - 2) == '=' ? 2 : 1) : 0;
        byte[] out = new byte[length / 4 * 3 - padding];
        int outIndex = 0;
        for (int i = 0; i < length; i += 4) {
            int chunk = 0;
            for (int j = 0; j < 4; j++) {
                char c = encoded.charAt(i + j);
                boolean paddingPosition = i + j >= length - padding;
                int value = paddingPosition ? (c == '=' ? 0 : -1) : (c < 128 ? VALUES[c] : -1);
                if (value < 0) {
                    throw new IllegalArgumentException("invalid base64 character at " + (i + j));
                }
                chunk = chunk << 6 | value;
            }
            for (int shift = 16; shift >= 0 && outIndex < out.length; shift -= 8) {
                out[outIndex++] = (byte) (chunk >> shift);
            }
        }
        return out;
    }
}
