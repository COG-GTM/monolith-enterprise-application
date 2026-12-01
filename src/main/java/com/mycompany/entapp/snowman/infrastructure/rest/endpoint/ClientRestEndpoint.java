/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.exception.UnsignedClientReadLimitException;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ClientResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ClientResource;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.UnsignedApiReadBudget;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserIapInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.Collections;
import java.util.IdentityHashMap;

@RestController
@RequestMapping("/client")
public class ClientRestEndpoint {

    private static final int MYSQL_MAX_EXECUTION_TIME_EXCEEDED = 3024;

    @Autowired
    private ClientService clientService;

    @RequestMapping(value = "/{clientId}", method = RequestMethod.GET)
    public ResponseEntity<ClientResource> getClientInfo(@PathVariable("clientId") Integer clientId,
            @RequestAttribute(name = UserIapInterceptor.CALLER_ATTRIBUTE, required = false) IapIdentity.Caller caller) {
        Client client;
        try {
            client = caller == null ? clientService.getLocalClient(clientId) : clientService.getClient(clientId);
        } catch (UnsignedClientReadLimitException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, UnsignedApiReadBudget.RETRY_AFTER_SECONDS).build();
        } catch (RuntimeException e) {
            if (isLookupTimeout(e)) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            throw e;
        }
        if (caller == null && client != null && (client.getProjects() == null || client.getProjects().isEmpty())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ClientResource clientResource = ClientResourceMapper.mapToClientResource(client);
        return ResponseEntity.ok(clientResource);
    }

    private static boolean isLookupTimeout(Throwable failure) {
        var visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof QueryTimeoutException || cause instanceof TransientDataAccessResourceException
                    || cause instanceof SQLTimeoutException || cause instanceof SQLTransientConnectionException
                    || cause instanceof SocketTimeoutException
                    || (cause instanceof SQLException sql && sql.getErrorCode() == MYSQL_MAX_EXECUTION_TIME_EXCEEDED)) {
                return true;
            }
        }
        return false;
    }

    @RequestMapping(value = "/new", method = RequestMethod.POST)
    public void createClientInfo(@RequestBody ClientResource clientResource) {
        Client client = ClientResourceMapper.mapToClient(clientResource);
        try {
            clientService.createClient(client);
        } catch (SnowmanException e) {
            throw new RuntimeException(e);
        }
    }

    @RequestMapping(value = "/update", method = RequestMethod.POST)
    public void updateClientInfo(@RequestBody ClientResource clientResource) {
        Client client = ClientResourceMapper.mapToClient(clientResource);
        try {
            clientService.updateClient(client);
        } catch (SnowmanException e) {
            throw new RuntimeException(e);
        }
    }

    @RequestMapping(value = "/{clientId}", method = RequestMethod.DELETE)
    public void deleteClientInfo(@PathVariable("clientId") Integer clientId) {
        try {
            clientService.deleteClient(clientId);
        } catch (SnowmanException e) {
            throw new RuntimeException(e);
        }
    }
}
