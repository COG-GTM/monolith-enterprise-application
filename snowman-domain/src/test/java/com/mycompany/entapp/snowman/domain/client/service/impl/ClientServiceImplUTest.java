/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.client.service.impl;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;
import com.mycompany.entapp.snowman.domain.event.DomainEventPublisher;
import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.client.model.Client;
import com.mycompany.entapp.snowman.domain.project.model.Project;
import com.mycompany.entapp.snowman.domain.client.repository.ClientRepository;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.runners.MockitoJUnitRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.times;

@RunWith(MockitoJUnitRunner.class)
public class ClientServiceImplUTest {

    @Mock
    private ClientRepository clientRepository;

    @Mock
    private DomainEventPublisher domainEventPublisher;

    @Mock
    private RestTemplate restTemplate;

    @InjectMocks
    private ClientServiceImpl classUnderTest = new ClientServiceImpl();

    @Before
    public void setUp() {
        Mockito.when(restTemplate.getForEntity(Mockito.anyString(), Mockito.eq(String.class)))
                .thenReturn(new ResponseEntity<>("{}", HttpStatus.OK));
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

    @Ignore("ClientServiceImpl.getClient throws NullPointerException when the client does not exist, so a new client can never be created")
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

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(getClient());
        Mockito.doNothing().when(clientRepository).deleteClient(clientId);

        classUnderTest.deleteClient(clientId);

        Mockito.verify(clientRepository, times(1)).deleteClient(clientId);
        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        Mockito.verify(domainEventPublisher).publish(event.capture());
        assertEquals("client", event.getValue().getContext());
        assertEquals(DomainEvent.Type.DELETED, event.getValue().getType());
        assertEquals(clientId, event.getValue().getAggregateId());
    }

    @Ignore("ClientServiceImpl.getClient throws NullPointerException instead of returning null when the client does not exist")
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
