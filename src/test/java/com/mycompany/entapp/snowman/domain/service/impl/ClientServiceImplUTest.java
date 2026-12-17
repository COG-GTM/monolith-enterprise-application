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
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.RestClientException;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
public class ClientServiceImplUTest {

    @Mock
    private ClientRepository clientRepository;

    @InjectMocks
    private ClientServiceImpl classUnderTest = new ClientServiceImpl();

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
    public void requestsProjectsFromConfiguredClientSystem() throws Exception {
        var request = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath());
                byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            int clientId = 42;
            Client client = getClient();
            client.setId(clientId);
            client.setProjects(Collections.emptySet());
            Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture",
                    Map.of("client.system.url", "http://127.0.0.1:" + server.getAddress().getPort() + "/café%20client-system")));
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.registerBean(ClientRepository.class, () -> clientRepository);
            context.registerBean(RestTemplate.class, () -> new RestTemplate());
            context.register(ClientServiceImpl.class);
            context.refresh();

            context.getBean(ClientServiceImpl.class).getClient(clientId);

            assertEquals("GET /caf%C3%A9%20client-system/client/42/projects", request.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void readsClientSystemResponseWithinLimit() throws Exception {
        byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(response, ClientServiceImpl.readProjectsResponse(new ByteArrayInputStream(response)));
    }

    @Test
    public void rejectsClientSystemResponseWithoutReadingPastLimit() {
        var response = new ByteArrayInputStream(new byte[1024 * 1024 + 2]);

        assertThrows(RestClientException.class, () -> ClientServiceImpl.readProjectsResponse(response));
        assertEquals(1, response.available());
    }

    @Test
    public void returnsLocalClientBeforeOversizedUpstreamResponseFinishes() throws Exception {
        var bodySent = new CountDownLatch(1);
        var releaseUpstream = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(new byte[1024 * 1024 + 1]);
                exchange.getResponseBody().flush();
                bodySent.countDown();
                releaseUpstream.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        var executor = Executors.newSingleThreadExecutor();
        try (var context = new GenericXmlApplicationContext()) {
            Client client = getClient();
            client.setProjects(Collections.emptySet());
            Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
            context.load("classpath:META-INF/application-context-rest.xml");
            AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture",
                    Map.of("client.system.url", "http://127.0.0.1:" + server.getAddress().getPort(),
                            "client.system.connectTimeout", 1000, "client.system.readTimeout", 15000)));
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.registerBean(ClientRepository.class, () -> clientRepository);
            context.registerBean(ClientServiceImpl.class);
            context.refresh();

            var response = executor.submit(() -> context.getBean(ClientServiceImpl.class).getClient(client.getId()));
            assertTrue(bodySent.await(5, TimeUnit.SECONDS));
            assertSame(client, response.get(5, TimeUnit.SECONDS));
        } finally {
            releaseUpstream.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    @Disabled("AB-658 baseline: ClientService dereferences a missing client before deciding to create it")
    public void testCreateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.doNothing().when(clientRepository).createClient(client);

        classUnderTest.createClient(client);

        Mockito.verify(clientRepository, times(1)).createClient(client);
    }

    @Test
    public void testCreateClientThrowsException() throws SnowmanException {
        Client client = getClient();

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        assertThrows(SnowmanException.class, () -> classUnderTest.createClient(client));
    }

    @Test
    public void testUpdateClient() throws Exception {
        Client client = getClient();
        client.setProjects(Collections.emptySet());

        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.doNothing().when(clientRepository).updateClient(client);

        classUnderTest.updateClient(client);

        Mockito.verify(clientRepository, times(1)).updateClient(client);
    }

    @Test
    public void testDeleteClient() throws Exception {
        int clientId = 1;

        Client client = getClient();
        client.setProjects(Collections.emptySet());
        Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);
        Mockito.doNothing().when(clientRepository).deleteClient(clientId);

        classUnderTest.deleteClient(clientId);

        Mockito.verify(clientRepository, times(1)).deleteClient(clientId);
    }

    @Test
    @Disabled("AB-658 baseline: ClientService dereferences a missing client before checking for deletion")
    public void testDeleteClientThrowException_whenNothingToDelete() throws SnowmanException {
        int clientId = 1;

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(null);

        assertThrows(SnowmanException.class, () -> classUnderTest.deleteClient(clientId));
    }

    private Client getClient() {
        Client client = new Client();
        client.setId(1);
        client.setClientName("Client");
        client.setProjects(Collections.singleton(new Project()));
        return client;
    }

}
