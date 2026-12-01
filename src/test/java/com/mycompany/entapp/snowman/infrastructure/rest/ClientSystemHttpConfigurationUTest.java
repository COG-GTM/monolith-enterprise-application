package com.mycompany.entapp.snowman.infrastructure.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mycompany.entapp.snowman.ForkedProbe;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class ClientSystemHttpConfigurationUTest {

    @Test
    public void leavesRedirectHandlingToTheClientService() throws Exception {
        runInFork("redirects");
    }

    @Test
    public void doesNotReplayAnExchangeClosedBeforeResponseHeaders() throws Exception {
        runInFork("headers");
    }

    @Test
    public void logsExactlyOneRetryForTwoTransportAttemptsWhenTheFirstConnectionCloses() throws Exception {
        runInFork("retry");
    }

    private static void runInFork(String check) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = Files.createTempFile("snowman-http-retry-", ".log");
        Path ready = output.resolveSibling(output.getFileName() + ".ready");
        var command = new ProcessBuilder(java, "-cp", classpath, RetryProbe.class.getName(), check, ready.toString());
        command.environment().remove("JDK_JAVA_OPTIONS");
        command.environment().remove("JAVA_TOOL_OPTIONS");
        command.environment().remove("_JAVA_OPTIONS");
        try {
            var process = command.redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                ForkedProbe.awaitReady(process, ready, output, "HTTP check (" + check + ")");
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    throw new AssertionError("HTTP check timed out: " + check + "\n" + Files.readString(output));
                }
                if (process.exitValue() != 0) {
                    assertEquals("HTTP check failed: " + check + "\n" + Files.readString(output), 0, process.exitValue());
                }
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            Files.deleteIfExists(ready);
            Files.deleteIfExists(output);
        }
    }

    public static class RetryProbe {
        public static void main(String[] args) throws Exception {
            Path ready = Path.of(args[1]);
            switch (args[0]) {
                case "redirects" -> checkRedirectHandling(ready);
                case "headers" -> checkNoHeaderReplay(ready);
                case "retry" -> checkRetryLogging(ready);
                default -> throw new IllegalArgumentException(args[0]);
            }
        }
    }

    private static void checkRedirectHandling(Path ready) throws IOException {
        var client = new ClientSystemHttpConfiguration().clientSystemHttpClient(2000);
        ForkedProbe.ready(ready);
        assertEquals(HttpClient.Redirect.NEVER, client.followRedirects());
    }

    private static void checkNoHeaderReplay(Path ready) throws Exception {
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
            ForkedProbe.ready(ready);
            assertThrows(IOException.class, () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static void checkRetryLogging(Path ready) throws Exception {
        var clientService = new ClientServiceImpl();
        ReflectionTestUtils.setField(clientService, "clientRepository", new RetryClientRepository());
        ReflectionTestUtils.setField(clientService, "clientSystemHttpClient",
            new ClientSystemHttpConfiguration().clientSystemHttpClient(2000));

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (var socket = new ServerSocket(0, 1, loopback)) {
            socket.setSoTimeout(5000);
            ReflectionTestUtils.invokeMethod(clientService, "setProjectsUrl",
                "http://127.0.0.1:" + socket.getLocalPort() + "/client/{clientId}/projects");

            var logger = (Logger) LoggerFactory.getLogger(ClientServiceImpl.class);
            var previousLevel = logger.getLevel();
            var logs = new ListAppender<ILoggingEvent>();
            logs.start();
            logger.addAppender(logs);
            logger.setLevel(Level.WARN);
            try {
                var attempts = new AtomicInteger();
                ForkedProbe.ready(ready);
                var upstream = CompletableFuture.runAsync(() -> {
                    try {
                        serveProjectResponse(socket, attempts);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
                var projects = clientService.getClient(42).getProjects();
                upstream.get(5, TimeUnit.SECONDS);
                assertEquals(2, attempts.get());
                assertEquals(1, logs.list.stream()
                    .filter(event -> "client_system_rest_retry".equals(event.getFormattedMessage()))
                    .count());
                assertEquals(1, projects.size());
                assertEquals("Remote project", projects.iterator().next().getProjectTitle());
            } finally {
                logger.setLevel(previousLevel);
                logger.detachAppender(logs);
                logs.stop();
            }
        }
    }

    private static class RetryClientRepository implements ClientRepository {
        @Override
        public Client getClient(int clientId) {
            assertEquals(42, clientId);
            var client = new Client();
            client.setId(clientId);
            return client;
        }

        @Override
        public boolean clientExists(int clientId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void createClient(Client client) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateClient(Client client) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteClient(int clientId) {
            throw new UnsupportedOperationException();
        }
    }

    private static void serveProjectResponse(ServerSocket server, AtomicInteger attempts) throws IOException {
        for (int attempt = 0; attempt < 2; attempt++) {
            try (var connection = server.accept()) {
                attempts.incrementAndGet();
                connection.setSoTimeout(5000);
                var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                for (String line; (line = input.readLine()) != null && !line.isEmpty(); ) {
                }
                if (attempt == 1) {
                    byte[] body = "{\"project\":[{\"projectId\":1,\"title\":\"Remote project\"}]}"
                        .getBytes(StandardCharsets.UTF_8);
                    var output = connection.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                    output.write(body);
                }
            }
        }
    }
}
