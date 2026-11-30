/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.times;

@RunWith(MockitoJUnitRunner.class)
public class ClientServiceImplUTest {

    private static final String URL_TEMPLATE = "http://localhost:8080/client-system/client/{clientId}/projects";

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private ClientRepository clientRepository;

    @InjectMocks
    private ClientServiceImpl classUnderTest = new ClientServiceImpl();

    @Test
    public void testGetClient() throws Exception {
        int clientId = 1;

        Client client = getClient();

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);
        Mockito.when(restTemplate.getForEntity(URL_TEMPLATE, String.class, clientId))
                .thenThrow(new ResourceAccessException("Read timed out"))
                .thenReturn(ResponseEntity.ok("{\"project\":[{\"projectId\":42,\"title\":\"External project\"}]}"));

        Client actualClient = classUnderTest.getClient(clientId);

        assertTrue(actualClient != null);
        assertEquals(client, actualClient);
        assertEquals(1, actualClient.getProjects().size());
        Project project = actualClient.getProjects().iterator().next();
        assertEquals(42, project.getId());
        assertEquals("External project", project.getProjectTitle());
        assertTrue(client.getProjects().isEmpty());
        Mockito.verify(clientRepository, times(1)).getClient(clientId);
    }

    @Test
    public void returnsLocalClientAfterClientSystemRetriesAreExhausted() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(restTemplate.getForEntity(URL_TEMPLATE, String.class, client.getId()))
                .thenThrow(new ResourceAccessException("Read timed out"));

        assertSame(client, classUnderTest.getClient(client.getId()));
        assertTrue(client.getProjects().isEmpty());
        Mockito.verify(restTemplate, times(4)).getForEntity(URL_TEMPLATE, String.class, client.getId());
    }

    @Test
    public void testCreateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(null);
        Mockito.doNothing().when(clientRepository).createClient(client);

        classUnderTest.createClient(client);

        Mockito.verify(clientRepository, times(1)).createClient(client);
    }

    @Test(expected = SnowmanException.class)
    public void testCreateClientThrowsException() throws SnowmanException {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        classUnderTest.createClient(client);
    }

    @Test
    public void testUpdateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.doNothing().when(clientRepository).updateClient(client);

        classUnderTest.updateClient(client);

        Mockito.verify(clientRepository, times(1)).updateClient(client);
        Mockito.verifyNoInteractions(restTemplate);
    }

    @Test
    public void testDeleteClient() throws Exception {
        int clientId = 1;

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(new Client());
        Mockito.doNothing().when(clientRepository).deleteClient(clientId);

        classUnderTest.deleteClient(clientId);

        Mockito.verify(clientRepository, times(1)).deleteClient(clientId);
        Mockito.verifyNoInteractions(restTemplate);
    }

    @Test(expected = SnowmanException.class)
    public void testDeleteClientThrowException_whenNothingToDelete() throws SnowmanException {
        int clientId = 1;

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(null);

        classUnderTest.deleteClient(clientId);
    }

    private Client getClient() {
        Client client = new Client();
        client.setId(1);
        client.setClientName("Client");
        client.setProjects(Collections.<Project>emptySet());
        return client;
    }

}
