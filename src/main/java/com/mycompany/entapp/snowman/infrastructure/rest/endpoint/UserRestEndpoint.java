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
import com.mycompany.entapp.snowman.infrastructure.rest.security.RequestBodyLimitFilter.ConsumesForm;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserIapInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;

@RestController
@RequestMapping("/user")
public class UserRestEndpoint {

    private final UserService userService;
    private final FormHttpMessageConverter formConverter = new FormHttpMessageConverter();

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

    @ConsumesForm
    @RequestMapping(value = "/update", method = RequestMethod.POST, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Void> updateExistingUserForm(HttpServletRequest request,
            @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) throws IOException {
        var input = new ServletServerHttpRequest(request) {
            @Override
            public InputStream getBody() throws IOException {
                return request.getInputStream();
            }
        };
        var resource = new UserResource();
        try {
            var fields = formConverter.read(null, input);
            resource.setUserId(Integer.parseInt(fields.getFirst("userId")));
            resource.setUsername(fields.getFirst("username"));
            resource.setPassword(fields.getFirst("password"));
            resource.setEmail(fields.getFirst("email"));
            resource.setFirstName(fields.getFirst("firstName"));
            resource.setSecondName(fields.getFirst("secondName"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        return updateExistingUser(resource, caller);
    }

    @RequestMapping(value = "/update", method = RequestMethod.POST, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> updateExistingUser(@Valid @RequestBody UserResource userResource,
                                                    @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) {
        if (UserIapInterceptor.isLegacyDcAccess(caller)) {
            return ResponseEntity.internalServerError().build();
        }
        User existing = findAuthorizedUser(userResource.getUserId(), caller);
        User user = UserResourceMapper.mapUserResourceToUser(userResource);
        user.setIapSubject(existing.getIapSubject());
        userService.updateUser(user);
        return ResponseEntity.ok().build();
    }

    @RequestMapping(value = "{userId}/delete", method = RequestMethod.DELETE)
    public ResponseEntity<Void> deleteUser(@PathVariable int userId,
                                           @RequestAttribute(UserIapInterceptor.CALLER_ATTRIBUTE) IapIdentity.Caller caller) {
        if (UserIapInterceptor.isLegacyDcAccess(caller)) {
            return userService.deleteUnboundUser(userId) ? ResponseEntity.ok().build()
                : ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        boolean deleted = caller.admin()
            ? userService.deleteUser(userId)
            : userService.deleteUser(userId, caller.subject());
        if (!deleted) {
            throw new ResponseStatusException(caller.admin() ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN);
        }
        return ResponseEntity.ok().build();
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
