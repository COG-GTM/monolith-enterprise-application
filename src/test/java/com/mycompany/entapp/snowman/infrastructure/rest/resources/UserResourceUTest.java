/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.resources;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import static org.junit.Assert.*;

public class UserResourceUTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    public void testPasswordIsNotSerialised() throws Exception {
        UserResource userResource = new UserResource();
        userResource.setUserId(2);
        userResource.setUsername("someone");
        userResource.setPassword("Secret1");

        String json = objectMapper.writeValueAsString(userResource);

        assertFalse(json.contains("password"));
        assertFalse(json.contains("Secret1"));
        assertTrue(json.contains("someone"));
    }

    @Test
    public void testPasswordIsStillDeserialised() throws Exception {
        UserResource userResource = objectMapper.readValue("{\"username\":\"someone\",\"password\":\"Secret1\"}", UserResource.class);

        assertEquals("Secret1", userResource.getPassword());
    }
}
