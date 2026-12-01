/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.converter.client;

import com.mycompany.entapp.snowman.infrastructure.messaging.converter.project.ProjectDTOConverter;

import com.mycompany.entapp.snowman.domain.client.model.Client;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.client.ClientDTO;

public final class ClientDTOConverter {

    private ClientDTOConverter() {
    }

    // One-Way conversion as we're only sending data one-way to external system
    // at the moment

    public static ClientDTO convertToClientDTO(Client client){
        ClientDTO clientDTO = new ClientDTO();
        clientDTO.setClientId(client.getId());
        clientDTO.setClientName(client.getClientName());
        clientDTO.setProjectDTOS(ProjectDTOConverter.convertToProjectDTOS(client.getProjects()));
        return clientDTO;
    }
}
