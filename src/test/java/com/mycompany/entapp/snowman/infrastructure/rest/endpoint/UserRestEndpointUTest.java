/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.domain.service.impl.UserServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.UserResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.UserResource;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(MockitoJUnitRunner.class)
public class UserRestEndpointUTest {

    private static final String OWNER_SUBJECT = "accounts.google.com:1001";

    @Mock
    private UserServiceImpl userService;

    @Mock
    private IapIdentity iapIdentity;

    @InjectMocks
    private UserRestEndpoint classInTest;


    @Test
    public void getUserWithUserIdShouldReturnTheUser() {
        try (MockedStatic<UserResourceMapper> mockedMapper = Mockito.mockStatic(UserResourceMapper.class)) {
            User user = new User();
            user.setEmail("Email");
            user.setIapSubject(OWNER_SUBJECT);

            UserResource userResource = new UserResource();
            userResource.setUserId(1);
            userResource.setUsername("Username");
            userResource.setPassword("Password");
            userResource.setFirstName("Firstname");
            userResource.setSecondName("Secondname");
            userResource.setEmail("Email");

            Mockito.when(userService.findUser("1")).thenReturn(user);
            Mockito.when(iapIdentity.authenticate("assertion")).thenReturn(new IapIdentity.Caller(OWNER_SUBJECT, false));

            mockedMapper.when(() -> UserResourceMapper.mapUserToUserResource(user)).thenReturn(userResource);

            ResponseEntity<UserResource> responseEntity = classInTest.getUser(1, "assertion");

            assertTrue(responseEntity.getStatusCode() == HttpStatus.OK);
            assertEquals(userResource, responseEntity.getBody());
        }
    }

    @Test
    public void createUserShouldCreateUser(){
        try (MockedStatic<UserResourceMapper> mockedMapper = Mockito.mockStatic(UserResourceMapper.class)) {
            UserResource userResource = new UserResource();

            User user = new User();
            user.setUserId(1);
            user.setUsername("Username");
            user.setPassword("Password");
            user.setFirstname("Firstname");
            user.setLastname("Lastname");
            user.setEmail("Email");

            mockedMapper.when(() -> UserResourceMapper.mapUserResourceToUser(userResource)).thenReturn(user);
            Mockito.doNothing().when(userService).createUser(user);

            classInTest.createNewUser(userResource);

            Mockito.verify(userService, Mockito.times(1)).createUser(user);
        }
    }

    @Test
    public void testUpdateUser(){
        try (MockedStatic<UserResourceMapper> mockedMapper = Mockito.mockStatic(UserResourceMapper.class)) {
            UserResource userResource = new UserResource();
            userResource.setUserId(1);

            User user = new User();
            user.setUserId(1);
            user.setUsername("Username");
            user.setPassword("Password");
            user.setFirstname("Firstname");
            user.setLastname("Lastname");
            user.setEmail("Email");

            mockedMapper.when(() -> UserResourceMapper.mapUserResourceToUser(userResource)).thenReturn(user);
            Mockito.doNothing().when(userService).updateUser(user);
            user.setIapSubject(OWNER_SUBJECT);
            Mockito.when(userService.findUser("1")).thenReturn(user);
            Mockito.when(iapIdentity.authenticate("assertion")).thenReturn(new IapIdentity.Caller(OWNER_SUBJECT, false));

            classInTest.updateExistingUser(userResource, "assertion");

            Mockito.verify(userService, Mockito.times(1)).updateUser(user);
        }
    }

    @Test
    public void testDeleteUser(){
        int userId = 1;

        Mockito.doNothing().when(userService).deleteUser(userId);
        Mockito.when(userService.findUser("1")).thenReturn(new User());
        Mockito.when(iapIdentity.authenticate("assertion")).thenReturn(new IapIdentity.Caller("accounts.google.com:1002", true));

        classInTest.deleteUser(userId, "assertion");

        Mockito.verify(userService, Mockito.times(1)).deleteUser(userId);
    }
}
