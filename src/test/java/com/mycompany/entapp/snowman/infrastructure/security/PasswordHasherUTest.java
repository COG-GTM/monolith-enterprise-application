/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.security;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class PasswordHasherUTest {

    @Test
    public void hashIsSaltedPbkdf2AndNotThePassword() {
        String hash = PasswordHasher.hash("Password1");

        assertTrue(hash.matches("pbkdf2_sha256\\$310000\\$[0-9a-f]{32}\\$[0-9a-f]{64}"));
        assertFalse(hash.contains("Password1"));
        assertNotEquals(hash, PasswordHasher.hash("Password1"));
        assertTrue(hash.length() <= 255);
    }

    @Test
    public void matchesOnlyTheOriginalPassword() {
        String hash = PasswordHasher.hash("Password1");

        assertTrue(PasswordHasher.matches("Password1", hash));
        assertFalse(PasswordHasher.matches("password1", hash));
        assertFalse(PasswordHasher.matches(null, hash));
    }

    @Test
    public void plainTextAndMalformedValuesNeverMatch() {
        assertFalse(PasswordHasher.matches("Password1", "Password1"));
        assertFalse(PasswordHasher.matches("Password1", "pbkdf2_sha256$1$zz$zz"));
        assertFalse(PasswordHasher.matches("Password1", "pbkdf2_sha256$999999999$00$00"));
        assertFalse(PasswordHasher.matches("Password1", "pbkdf2_sha256$x"));
    }

    @Test
    public void isHashRecognisesOnlyEncodedHashes() {
        assertTrue(PasswordHasher.isHash(PasswordHasher.hash("Password1")));
        assertFalse(PasswordHasher.isHash("Password1"));
        assertFalse(PasswordHasher.isHash(null));
    }

    @Test(expected = IllegalArgumentException.class)
    public void emptyPasswordIsRejected() {
        PasswordHasher.hash("");
    }

    @Test
    public void hashLengthIsFixed() {
        assertEquals(118, PasswordHasher.hash("x").length());
    }
}
