package com.mycompany.entapp.snowman.infrastructure.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ClientSystemHttpConfigurationUTest {

    @Test
    public void leavesRedirectHandlingToTheClientService() {
        assertEquals(HttpClient.Redirect.NEVER,
            new ClientSystemHttpConfiguration().clientSystemHttpClient(2000).followRedirects());
    }

    @Test
    public void doesNotReplayAnExchangeClosedBeforeResponseHeaders() throws Exception {
        var requests = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                if (requests.incrementAndGet() > 1) {
                    exchange.sendResponseHeaders(204, -1);
                }
            }
        });
        server.start();
        try {
            var client = new ClientSystemHttpConfiguration().clientSystemHttpClient(2000);
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .timeout(Duration.ofSeconds(3)).build();
            assertThrows(IOException.class, () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void logsExactlyOneRetryWhenTheFirstConnectionIsRefused() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        int port;
        try (var socket = new ServerSocket(0, 1, loopback)) {
            port = socket.getLocalPort();
        }
        var server = HttpServer.create();
        var retries = new AtomicInteger();
        server.createContext("/client/42/projects", exchange -> {
            try (exchange) {
                byte[] body = "{\"project\":[{\"projectId\":1,\"title\":\"Remote project\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });

        var clientService = new ClientServiceImpl();
        var repository = mock(ClientRepository.class);
        var client = new Client();
        client.setId(42);
        when(repository.getClient(42)).thenReturn(client);
        ReflectionTestUtils.setField(clientService, "clientRepository", repository);
        ReflectionTestUtils.setField(clientService, "clientSystemHttpClient",
            new ClientSystemHttpConfiguration().clientSystemHttpClient(2000));
        ReflectionTestUtils.invokeMethod(clientService, "setProjectsUrl",
            "http://127.0.0.1:" + port + "/client/{clientId}/projects");

        var logger = (Logger) LoggerFactory.getLogger(ClientServiceImpl.class);
        var previousLevel = logger.getLevel();
        var retryObserver = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                if ("client_system_rest_retry".equals(event.getFormattedMessage()) && retries.incrementAndGet() == 1) {
                    try {
                        server.bind(new InetSocketAddress(loopback, port), 0);
                        server.start();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }
        };
        retryObserver.start();
        logger.addAppender(retryObserver);
        logger.setLevel(Level.WARN);
        try {
            var projects = clientService.getClient(42).getProjects();
            assertEquals(1, retries.get());
            assertEquals(1, projects.size());
            assertEquals("Remote project", projects.iterator().next().getProjectTitle());
        } finally {
            logger.setLevel(previousLevel);
            logger.detachAppender(retryObserver);
            retryObserver.stop();
            server.stop(0);
        }
    }
}
