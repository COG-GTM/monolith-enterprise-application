/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.domain.service.UserService;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.UserResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.UserResource;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserIapInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/user")
public class UserRestEndpoint {

    private final UserService userService;

    public UserRestEndpoint(UserService userService) {
        this.userService = userService;
    }

    @RequestMapping(value = "/{userId}", method = RequestMethod.GET)
    public ResponseEntity<UserResource> getUser(@PathVariable("userId") int userId,
                                                @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) {
        User user = findAuthorizedUser(userId, caller);
        UserResource userResource = UserResourceMapper.mapUserToUserResource(user);
        return ResponseEntity.ok(userResource);
    }

    @RequestMapping(value = "/create", method = RequestMethod.POST, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> createNewUser(@Valid @RequestBody UserResource userResource) {
        User user = UserResourceMapper.mapUserResourceToUser(userResource);
        userService.createUser(user);
        return ResponseEntity.ok().build();
    }

    @RequestMapping(value = "/update", method = RequestMethod.POST, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> updateExistingUser(@Valid @RequestBody UserResource userResource,
                                                    @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) {
        User existing = findAuthorizedUser(userResource.getUserId(), caller);
        User user = UserResourceMapper.mapUserResourceToUser(userResource);
        user.setIapSubject(existing.getIapSubject());
        userService.updateUser(user);
        return ResponseEntity.ok().build();
    }

    @RequestMapping(value = "{userId}/delete", method = RequestMethod.DELETE)
    public ResponseEntity<Void> deleteUser(@PathVariable int userId,
                                           @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) {
        boolean deleted = caller.admin()
            ? userService.deleteUser(userId)
            : userService.deleteUser(userId, caller.subject());
        if (!deleted) {
            throw new ResponseStatusException(caller.admin() ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN);
        }
        return ResponseEntity.ok().build();
    }

    @ModelAttribute
    public void rejectPasswordInQuery(HttpServletRequest request) {
        String query = request.getQueryString();
        if (query == null) {
            return;
        }
        try {
            for (String parameter : query.split("[&;]")) {
                String key = URLDecoder.decode(parameter.split("=", 2)[0], StandardCharsets.UTF_8);
                if ("password".equalsIgnoreCase(key)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
            }
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Void> invalidRequestBody() {
        return ResponseEntity.badRequest().build();
    }

    private User findAuthorizedUser(int userId, IapIdentity.Caller caller) {
        User user;
        try {
            user = userService.findUser(Integer.toString(userId));
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(caller.admin() ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN);
        }
        if (!caller.admin() && !caller.subject().equals(user.getIapSubject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return user;
    }
}
