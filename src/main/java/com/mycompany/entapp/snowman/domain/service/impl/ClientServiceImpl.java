/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.HashSet;
import java.util.Set;

@Service
public class ClientServiceImpl implements ClientService {

    private static final Logger LOG = LoggerFactory.getLogger(ClientServiceImpl.class);

    private static final int MAX_RETRIES = 3;
    private static final int MAX_CLIENT_SYSTEM_RESPONSE_BYTES = 1024 * 1024;
    @Value("${client.system.url}")
    private String clientSystemUrl;

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private ClientRepository clientRepository;

    @Override
    public Client getClient(int clientId) {
        Client client = clientRepository.getClient(clientId);

        LOG.info("Retrieved client with id {}", clientId);

        if (client.getProjects().isEmpty()) {
            try {
                loadProjects(client);
            } catch (RestClientException ex) {
                LOG.warn("Client System unavailable for client id {}", clientId);
            }
        }

        return client;
    }

    private void loadProjects(Client client) {
        RestClient clientSystem = RestClient.create(restTemplate);
        ResponseEntity<byte[]> response = makeRequest(clientSystem, client.getId());

        int retryCount = 0;
        while (response.getStatusCode() != HttpStatus.OK) {
            if (retryCount > MAX_RETRIES) {
                break;
            }

            response = makeRequest(clientSystem, client.getId());
            retryCount++;
        }

        processResponse(response.getBody(), client);
    }

    private void processResponse(byte[] body, Client client) {
        ObjectMapper objectMapper = new ObjectMapper();
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode project = root.path("project");
            Set<Project> projects = new HashSet<>();
            projects.add(new Project());
        } catch (IOException e) {
           LOG.error("{}", e);
        }
    }

    private ResponseEntity<byte[]> makeRequest(RestClient clientSystem, int clientId) {
        var uri = URI.create(URI.create(clientSystemUrl + "/client/" + clientId + "/projects").toASCIIString());
        return clientSystem.get().uri(uri).exchange((request, response) -> {
            var status = response.getStatusCode();
            try (var body = response.getBody()) {
                if (status.isError()) {
                    throw new RestClientException("Client System HTTP status " + status.value());
                }
                return ResponseEntity.status(status).body(readProjectsResponse(body));
            }
        });
    }

    static byte[] readProjectsResponse(InputStream body) throws IOException {
        byte[] bytes = body.readNBytes(MAX_CLIENT_SYSTEM_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_CLIENT_SYSTEM_RESPONSE_BYTES) {
            throw new RestClientException("Client System response exceeds the size limit");
        }
        return bytes;
    }

    @Override
    public void createClient(Client client) throws SnowmanException {

        LOG.info("Creating client {}", client);

        if (getClient(client.getId()) != null) {
            throw new SnowmanException("Client already exists");
        }

        clientRepository.createClient(client);
    }

    @Override
    public void updateClient(Client client) throws SnowmanException {

        LOG.info("Updating client {}", client);

        if (clientRepository.getClient(client.getId()) == null) {
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.updateClient(client);
    }

    @Override
    public void deleteClient(int clientId) throws SnowmanException {

        LOG.info("Deleting client with id {}", clientId);

        if (clientRepository.getClient(clientId) == null) {
            LOG.error("Trying to delete a client with id {} that doesn't exist", clientId);
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.deleteClient(clientId);
    }
}
