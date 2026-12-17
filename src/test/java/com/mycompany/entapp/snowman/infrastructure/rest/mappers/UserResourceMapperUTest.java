/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.mappers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.UserResource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class UserResourceMapperUTest {

    @Test
    public void testMapUserResourceToUser() {

        int userId = 1;
        String username = "Username";
        String password = "Password1";
        String email = "Email";
        String firstName = "Firstname";
        String secondName = "SecondName";

        UserResource userResource = new UserResource();
        userResource.setUserId(userId);
        userResource.setUsername(username);
        userResource.setPassword(password);
        userResource.setEmail(email);
        userResource.setFirstName(firstName);
        userResource.setSecondName(secondName);

        User user = UserResourceMapper.mapUserResourceToUser(userResource);

        assertEquals(userId, user.getUserId());
        assertEquals(username, user.getUsername());
        assertEquals(password, user.getPassword());
        assertEquals(email, user.getEmail());
        assertEquals(firstName, user.getFirstname());
        assertEquals(secondName, user.getLastname());

    }

    @Test
    public void testMapUserToUserResource(){
        int userId = 1;
        String username = "Username";
        String password = "Password1";
        String email = "Email";
        String firstName = "Firstname";
        String secondName = "SecondName";

        User user = new User();
        user.setUserId(userId);
        user.setUsername(username);
        user.setPassword(password);
        user.setEmail(email);
        user.setFirstname(firstName);
        user.setLastname(secondName);

        UserResource userResource = UserResourceMapper.mapUserToUserResource(user);

        assertEquals(userId, userResource.getUserId());
        assertEquals(username, userResource.getUsername());
        assertNull(userResource.getPassword());
        assertNull(userResource.getEmail());
        assertNull(userResource.getFirstName());
        assertNull(userResource.getSecondName());
    }

    @Test
    public void userResourceDoesNotSerializeSensitiveFieldsEvenWhenSet() {
        UserResource userResource = new UserResource();
        userResource.setUserId(1);
        userResource.setUsername("synthetic-user");
        userResource.setPassword("synthetic-password");
        userResource.setEmail("synthetic@example.invalid");
        userResource.setFirstName("Synthetic");
        userResource.setSecondName("Person");

        JsonNode response = new ObjectMapper().valueToTree(userResource);
        assertEquals(2, response.size());
        assertEquals(1, response.get("userId").asInt());
        assertEquals("synthetic-user", response.get("username").asText());
    }
}
