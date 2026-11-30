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
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ProjectResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

@Service
public class ClientServiceImpl implements ClientService {

    private static final Logger LOG = LoggerFactory.getLogger(ClientServiceImpl.class);

    private static final int MAX_RETRIES = 3;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Value("${client.system.projectsUrl:http://localhost:8080/client-system/client/{clientId}/projects}")
    private String projectsUrl = "http://localhost:8080/client-system/client/{clientId}/projects";

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private ClientRepository clientRepository;

    @Override
    public Client getClient(int clientId) {
        Client client = clientRepository.getClient(clientId);

        LOG.info("Retrieved client: {}", client);

        if (client != null && (client.getProjects() == null || client.getProjects().isEmpty())) {
            for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
                try {
                    ResponseEntity<String> response = restTemplate.getForEntity(projectsUrl, String.class, clientId);
                    if (response.getStatusCode() == HttpStatus.OK) {
                        return processResponse(response.getBody(), client);
                    }
                } catch (ResourceAccessException | RestClientResponseException e) {
                    LOG.debug("Client-system attempt {} failed for client {}", attempt + 1, clientId);
                }
            }
            LOG.warn("Unable to retrieve projects from client-system for client {}", clientId);
        }

        return client;
    }

    private Client processResponse(String body, Client client) {
        Set<Project> projects = new HashSet<>();
        try {
            if (body != null && !body.isBlank()) {
                JsonNode projectData = OBJECT_MAPPER.readTree(body).path("project");
                Iterable<JsonNode> entries = projectData.isObject()
                    ? Collections.singleton(projectData) : projectData;
                for (JsonNode entry : entries) {
                    ProjectResource resource = OBJECT_MAPPER.treeToValue(entry, ProjectResource.class);
                    projects.add(ProjectResourceMapper.mapToProject(resource));
                }
            }
        } catch (IOException e) {
            LOG.warn("Unable to read projects from client-system for client {}", client.getId());
            projects.clear();
        }

        Client enrichedClient = new Client();
        enrichedClient.setId(client.getId());
        enrichedClient.setClientName(client.getClientName());
        enrichedClient.setProjects(projects);
        return enrichedClient;
    }

    @Override
    @Transactional
    public void createClient(Client client) throws SnowmanException {

        LOG.info("Creating client {}", client);

        if (clientRepository.getClient(client.getId()) != null) {
            throw new SnowmanException("Client already exists");
        }

        clientRepository.createClient(client);
    }

    @Override
    @Transactional
    public void updateClient(Client client) throws SnowmanException {

        LOG.info("Updating client {}", client);

        if (clientRepository.getClient(client.getId()) == null) {
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.updateClient(client);
    }

    @Override
    @Transactional
    public void deleteClient(int clientId) throws SnowmanException {

        LOG.info("Deleting client with id {}", clientId);

        if (clientRepository.getClient(clientId) == null) {
            LOG.error("Trying to delete a client with id {} that doesn't exist", clientId);
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.deleteClient(clientId);
    }
}
