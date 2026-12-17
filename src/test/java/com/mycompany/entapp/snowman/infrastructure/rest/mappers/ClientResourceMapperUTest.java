/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.mappers;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ClientResource;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
public class ClientResourceMapperUTest {

    @Mock
    private MockedStatic<ProjectResourceMapper> projectResourceMapper;

    @Test
    public void testMapToClient() throws Exception {
        int clientId = 1;
        String clientName = "Client";

        ClientResource clientResource = new ClientResource();
        clientResource.setClientId(clientId);
        clientResource.setClientName(clientName);
        clientResource.setProjects(List.of(new ProjectResource()));

        Set<Project> projects = new HashSet<>();
        projects.add(new Project());

        projectResourceMapper.when(() -> ProjectResourceMapper.mapToProjects(clientResource.getProjects()))
            .thenReturn(projects);

        Client client = ClientResourceMapper.mapToClient(clientResource);

        assertEquals(clientId, client.getId());
        assertEquals(clientName, client.getClientName());
        assertEquals(projects, client.getProjects());
    }

    @Test
    public void testMapToClientResource() throws Exception {
        int clientId = 1;
        String clientName = "Client";

        Client client = new Client();
        client.setId(clientId);
        client.setClientName(clientName);
        client.setProjects(Set.of(new Project()));

        List<ProjectResource> projectResources = new ArrayList<>();
        ProjectResource projectResource = new ProjectResource();
        projectResource.setProjectId(1);
        projectResource.setTitle("Project");
        projectResources.add(projectResource);

        projectResourceMapper.when(() -> ProjectResourceMapper.mapToProjectResources(client.getProjects()))
            .thenReturn(projectResources);

        ClientResource clientResource = ClientResourceMapper.mapToClientResource(client);

        assertEquals(clientId, clientResource.getClientId());
        assertEquals(clientName, clientResource.getClientName());
        assertEquals(projectResources, clientResource.getProjects());
    }

}
