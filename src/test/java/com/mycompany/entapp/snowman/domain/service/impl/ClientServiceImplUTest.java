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
import com.mycompany.entapp.snowman.infrastructure.clientsystem.ClientSystemPort;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.times;

@RunWith(MockitoJUnitRunner.Silent.class)
public class ClientServiceImplUTest {

    @Mock
    private ClientRepository clientRepository;

    @Mock
    private ClientSystemPort clientSystemPort;

    @InjectMocks
    private ClientServiceImpl classUnderTest = new ClientServiceImpl();

    @Before
    public void setUp() {
        Mockito.when(clientSystemPort.getClientProjects(Mockito.anyInt())).thenReturn("{}");
    }

    @Test
    public void testGetClient() throws Exception {
        int clientId = 1;

        Client client = getClient();

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);

        Client actualClient = classUnderTest.getClient(clientId);

        assertTrue(actualClient != null);
        assertEquals(client, actualClient);
        Mockito.verify(clientRepository, times(1)).getClient(clientId);
    }

    @Test
    public void testGetClient_fetchesClientSystemProjects_whenClientHasNoProjects() throws Exception {
        int clientId = 1;
        Mockito.when(clientRepository.getClient(clientId)).thenReturn(getClient());

        classUnderTest.getClient(clientId);

        Mockito.verify(clientSystemPort, times(1)).getClientProjects(clientId);
    }

    @Test
    public void testGetClient_skipsClientSystem_whenClientHasProjects() throws Exception {
        int clientId = 1;
        Client client = getClient();
        client.setProjects(Collections.singleton(new Project()));
        Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);

        classUnderTest.getClient(clientId);

        Mockito.verifyZeroInteractions(clientSystemPort);
    }

    @Test
    public void testCreateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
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
    }

    @Test
    public void testDeleteClient() throws Exception {
        int clientId = 1;

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(new Client());
        Mockito.doNothing().when(clientRepository).deleteClient(clientId);

        classUnderTest.deleteClient(clientId);

        Mockito.verify(clientRepository, times(1)).deleteClient(clientId);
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
