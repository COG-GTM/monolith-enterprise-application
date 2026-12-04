/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.clientsystem.impl;

import com.mycompany.entapp.snowman.infrastructure.clientsystem.ClientSystemPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

@Component
public class ClientSystemAdapter implements ClientSystemPort {

    private static final Logger LOG = LoggerFactory.getLogger(ClientSystemAdapter.class);
    private static final int MAX_RETRIES = 3;
    private static final String URI = "http://localhost:8080/client-system/client/{clientId}/projects";

    @Autowired
    private RestTemplate restTemplate;

    @Cacheable(value = "clientSystemProjectsCache", key = "#clientId", unless = "#result == null")
    @Override
    public String getClientProjects(int clientId) {
        try {
            ResponseEntity<String> response = restTemplate.getForEntity(URI, String.class, clientId);

            int retryCount = 0;
            while (response.getStatusCode() != HttpStatus.OK) {
                if (retryCount > MAX_RETRIES) {
                    break;
                }

                response = restTemplate.getForEntity(URI, String.class, clientId);
                retryCount++;
            }

            return response.getStatusCode() == HttpStatus.OK ? response.getBody() : null;
        } catch (RestClientResponseException e) {
            throw e;
        } catch (RestClientException e) {
            LOG.warn("Client system unreachable or timed out for client {}: {}", clientId, e.getMessage());
            return null;
        }
    }
}
