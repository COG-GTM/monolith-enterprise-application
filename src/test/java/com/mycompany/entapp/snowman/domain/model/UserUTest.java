/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UserUTest {

    @Test
    public void toStringDoesNotContainPassword() {
        User user = user("SecretPassword1");

        String text = user.toString();

        assertTrue(text.contains("username=UserName"));
        assertFalse(text.contains("password"));
        assertFalse(text.contains("SecretPassword1"));
    }

    @Test
    public void equalsAndHashCodeIgnorePassword() {
        User a = user("one");
        User b = user("two");

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    private User user(String password) {
        User user = new User();
        user.setUserId(1);
        user.setUsername("UserName");
        user.setPassword(password);
        user.setEmail("Email");
        user.setFirstname("Firstname");
        user.setLastname("Lastname");
        return user;
    }
}
