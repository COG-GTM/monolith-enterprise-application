/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.mappers.client;

import com.mycompany.entapp.snowman.infrastructure.rest.mappers.project.ProjectResourceMapper;

import com.mycompany.entapp.snowman.infrastructure.rest.resources.client.ClientResource;
import com.mycompany.entapp.snowman.domain.client.model.Client;

public final class ClientResourceMapper {

    private ClientResourceMapper() {
    }

    public static Client mapToClient(ClientResource clientResource) {
        Client client = new Client();
        client.setId(clientResource.getClientId());
        client.setClientName(clientResource.getClientName());
        client.setProjects(ProjectResourceMapper.mapToProjects(clientResource.getProjects()));
        return client;
    }

    public static ClientResource mapToClientResource(Client client) {
        ClientResource clientResource = new ClientResource();
        clientResource.setClientId(client.getId());
        clientResource.setClientName(client.getClientName());
        clientResource.setProjects(ProjectResourceMapper.mapToProjectResources(client.getProjects()));
        return clientResource;
    }
}
