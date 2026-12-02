/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.infrastructure.management.CloudLoggingJsonEncoder;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserIapInterceptor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(MockitoJUnitRunner.class)
public class ClientServiceImplUTest {

    @Mock
    private HttpClient clientSystemHttpClient;

    @Mock
    private ClientRepository clientRepository;

    @InjectMocks
    private ClientServiceImpl classUnderTest = new ClientServiceImpl();

    @Test
    public void rejectsInvalidOrRemotePlaintextProjectUrlsDuringSpringStartup() {
        for (String url : List.of("/client/{clientId}/projects", "https:///projects/{clientId}",
                "http://client-system.example.test/client/{clientId}/projects", "http://[::2]/projects/{clientId}",
                "http://localhost.example.test/projects/{clientId}", "ftp://localhost/projects/{clientId}",
                "https://example.test:65536/projects/{clientId}", "https://example.test/{clientId}/{other}")) {
            try (var context = clientServiceContext(url)) {
                var failure = assertThrows(BeanCreationException.class, context::refresh);
                assertTrue(failure.getMostSpecificCause().getMessage().startsWith("CLIENT_SYSTEM_PROJECTS_URL must be"));
            }
        }
    }

    @Test
    public void rejectsClientIdInUpstreamAuthorityEvenWhenAlsoPresentInPath() {
        for (String url : List.of("https://{clientId}.example.test/projects/{clientId}",
                "https://example.test:8{clientId}/projects/{clientId}",
                "https://{clientId}@example.test/projects/{clientId}")) {
            var failure = assertThrows(IllegalArgumentException.class, () -> classUnderTest.setProjectsUrl(url));
            assertEquals("CLIENT_SYSTEM_PROJECTS_URL must not contain {clientId} in its authority", failure.getMessage());
        }
    }

    @Test
    public void rejectsNonNumericClientIdsBeforeStartingAnUpstreamRequest() throws Exception {
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint).build();
        for (String id : List.of("1/2", "1@2", "1:2", "1?2", "1#2")) {
            mvc.perform(get("/client/{id}", id)).andExpect(status().is4xxClientError());
        }
        Mockito.verifyNoInteractions(clientRepository, clientSystemHttpClient);
    }

    @Test
    public void startsWithDefaultLoopbackOrRemoteHttpsProjectUrls() {
        try (var context = clientServiceContext(null)) {
            context.refresh();
        }
        for (String url : List.of("http://localhost:8080/client/{clientId}/projects",
                "http://127.0.0.2/projects/{clientId}", "http://[::1]/projects/{clientId}",
                "https://client-system.example.test/client/{clientId}/projects")) {
            try (var context = clientServiceContext(url)) {
                context.refresh();
            }
        }
    }

    @Test
    public void rejectsUrlWithoutNamedClientPlaceholderDuringSpringStartup() {
        String expected = "CLIENT_SYSTEM_PROJECTS_URL must contain the {clientId} placeholder in its path or query";
        try (var context = clientServiceContext("https://client-system.example.test/projects")) {
            var failure = assertThrows(BeanCreationException.class, context::refresh);
            assertEquals(expected, failure.getMostSpecificCause().getMessage());
        }
        var fragmentOnly = assertThrows(IllegalArgumentException.class,
            () -> classUnderTest.setProjectsUrl("https://client-system.example.test/projects#{clientId}"));
        assertEquals(expected, fragmentOnly.getMessage());
    }

    private AnnotationConfigApplicationContext clientServiceContext(String url) {
        var context = new AnnotationConfigApplicationContext();
        var settings = new HashMap<String, Object>();
        settings.put("client.system.readTimeoutMs", "3000");
        if (url != null) {
            settings.put("client.system.projectsUrl", url);
        }
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("client-system-test", settings));
        context.registerBean(HttpClient.class, () -> clientSystemHttpClient);
        context.registerBean(ClientRepository.class, () -> clientRepository);
        context.register(ClientServiceImpl.class);
        return context;
    }

    @Test
    public void testGetClient() throws Exception {
        int clientId = 1;

        Client client = getClient();

        Mockito.when(clientRepository.getClient(clientId)).thenReturn(client);
        long before = System.nanoTime();
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(CompletableFuture.failedFuture(new SocketTimeoutException()))
                .thenAnswer(invocation -> {
                    assertTrue(System.nanoTime() - before >= TimeUnit.MILLISECONDS.toNanos(100));
                    HttpRequest request = invocation.getArgument(0);
                    assertEquals(URI.create("http://localhost:8080/client-system/client/1/projects"), request.uri());
                    return response(200, "{\"project\":[{\"projectId\":42,\"title\":\"External project\"}]}");
                });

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
    public void retainsProjectsWhenTheUpstreamAddsFields() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> response(200, """
                    {"project":[{"projectId":42,"title":"First project"},
                                {"projectId":43,"title":"Second project","newField":{"value":true}}]}
                    """));

        assertEquals(Set.of(42, 43), classUnderTest.getClient(client.getId()).getProjects().stream()
            .map(Project::getId).collect(Collectors.toSet()));
    }

    @Test
    public void logsOnlyClientIdForReadCreateAndUpdate() throws Exception {
        Client client = getClient();
        client.setClientName("fixture client name");
        client.setProjects(Set.of(new Project()));
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientRepository.clientExists(client.getId())).thenReturn(false, true);

        Logger logger = (Logger) LoggerFactory.getLogger(ClientServiceImpl.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            logger.setLevel(Level.INFO);
            assertSame(client, classUnderTest.getClient(client.getId()));
            classUnderTest.createClient(client);
            classUnderTest.updateClient(client);
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(logs);
            logs.stop();
        }

        assertEquals(List.of("Looked up client ID 1", "Creating client ID 1", "Updating client ID 1"),
            logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test
    public void returnsLocalClientAndLogsOnlyActualRetriesWhenExhausted() throws Exception {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> response(503, null));

        Logger logger = (Logger) LoggerFactory.getLogger(ClientServiceImpl.class);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            logger.setLevel(Level.WARN);
            assertSame(client, classUnderTest.getClient(client.getId()));
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(logs);
            logs.stop();
        }
        assertTrue(client.getProjects().isEmpty());
        Mockito.verify(clientSystemHttpClient, times(4)).sendAsync(any(HttpRequest.class), any());
        CloudLoggingJsonEncoder encoder = new CloudLoggingJsonEncoder();
        encoder.setWithFormattedMessage(true);
        ObjectMapper mapper = new ObjectMapper();
        int retryCount = 0;
        for (ILoggingEvent event : logs.list) {
            var json = mapper.readTree(encoder.encode(event));
            if ("client_system_rest_retry".equals(json.path("formattedMessage").asText())) {
                assertEquals("com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl",
                    json.path("loggerName").asText());
                assertEquals("WARNING", json.path("severity").asText());
                retryCount++;
            }
        }
        assertEquals(3, retryCount);
    }

    @Test
    public void doesNotRetryClientErrors() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenAnswer(invocation -> response(404, null));

        assertSame(client, classUnderTest.getClient(client.getId()));
        Mockito.verify(clientSystemHttpClient).sendAsync(any(HttpRequest.class), any());
    }

    @Test
    public void followsRelativeRedirectOnTheConfiguredOrigin() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> redirect(invocation.getArgument(1), "/canonical"))
            .thenAnswer(invocation -> {
                HttpRequest request = invocation.getArgument(0);
                assertEquals(URI.create("http://localhost:8080/canonical"), request.uri());
                return response(200, "{\"project\":[{\"projectId\":42}]}");
            });

        assertEquals(42, classUnderTest.getClient(client.getId()).getProjects().iterator().next().getId());
        Mockito.verify(clientSystemHttpClient, times(2)).sendAsync(any(HttpRequest.class), any());
    }

    @Test
    public void queryOnlyRedirectKeepsTheCurrentPathAndReplacesTheQuery() {
        Client client = getClient();
        classUnderTest.setProjectsUrl("http://localhost:8080/client/{clientId}/projects?old=1");
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> redirect(invocation.getArgument(1), "?x=a%2Fb"))
            .thenAnswer(invocation -> {
                HttpRequest request = invocation.getArgument(0);
                assertEquals(URI.create("http://localhost:8080/client/" + client.getId() + "/projects?x=a%2Fb"),
                    request.uri());
                return response(200, "{\"project\":[{\"projectId\":42}]}");
            });

        assertEquals(42, classUnderTest.getClient(client.getId()).getProjects().iterator().next().getId());
        Mockito.verify(clientSystemHttpClient, times(2)).sendAsync(any(HttpRequest.class), any());
    }

    @Test
    public void expandsClientIdWithoutReencodingTheConfiguredUrl() {
        Client client = getClient();
        classUnderTest.setProjectsUrl("https://client-system.example.test/a%2Fb/{clientId}?filter=a%2fb&client={clientId}");
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                HttpRequest request = invocation.getArgument(0);
                assertEquals("https://client-system.example.test/a%2Fb/" + client.getId() + "?filter=a%2fb&client="
                    + client.getId(), request.uri().toString());
                return response(200, "{\"project\":[{\"projectId\":42}]}");
            });
        assertEquals(42, classUnderTest.getClient(client.getId()).getProjects().iterator().next().getId());
    }

    @Test
    public void treatsRedirectToDifferentSchemeHostOrPortAsTerminal() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> redirect(invocation.getArgument(1), "https://localhost:8080/canonical"))
            .thenAnswer(invocation -> redirect(invocation.getArgument(1), "//other.example.test:8080/canonical"))
            .thenAnswer(invocation -> redirect(invocation.getArgument(1), "http://localhost:8081/canonical"))
            .thenThrow(new AssertionError("Unexpected request"));

        for (int i = 1; i <= 3; i++) {
            assertSame(client, classUnderTest.getClient(client.getId()));
            Mockito.verify(clientSystemHttpClient, times(i)).sendAsync(any(HttpRequest.class), any());
        }
    }

    private static CompletableFuture<HttpResponse<String>> redirect(HttpResponse.BodyHandler<String> handler, String location) {
        HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
        Mockito.when(info.statusCode()).thenReturn(302);
        Mockito.when(info.headers()).thenReturn(HttpHeaders.of(Map.of("Location", List.of(location)), (name, value) -> true));
        handler.apply(info);
        return new CompletableFuture<>();
    }

    @Test
    public void retriesWhenAnAttemptNeverReceivesHeaders() {
        Client client = getClient();
        ReflectionTestUtils.setField(classUnderTest, "readTimeoutMs", 20L);
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        CompletableFuture<HttpResponse<String>> stalled = new CompletableFuture<>();
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenReturn(stalled)
            .thenAnswer(invocation -> response(200, "{\"project\":[{\"projectId\":42}]}"));

        Client enriched = classUnderTest.getClient(client.getId());

        assertTrue(stalled.isCancelled());
        assertEquals(42, enriched.getProjects().iterator().next().getId());
        Mockito.verify(clientSystemHttpClient, times(2)).sendAsync(any(HttpRequest.class), any());
    }

    @Test
    public void saturatedLookupWaitsUntilDeadlineAndReturns503() throws Exception {
        classUnderTest.setLookupWorkers(1);
        var workerEntered = new CountDownLatch(1);
        var releaseWorker = new Semaphore(0);
        Mockito.when(clientRepository.getClient(1)).thenAnswer(invocation -> {
            workerEntered.countDown();
            releaseWorker.acquireUninterruptibly();
            return null;
        });
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint).build();
        var callers = Executors.newSingleThreadExecutor();
        try {
            var first = callers.submit(() -> mvc.perform(get("/client/1")).andReturn().getResponse().getStatus());
            assertTrue("First lookup never entered its worker", workerEntered.await(3, TimeUnit.SECONDS));
            long started = System.nanoTime();
            mvc.perform(get("/client/2")).andExpect(status().isServiceUnavailable());
            Duration wait = Duration.ofNanos(System.nanoTime() - started);
            assertTrue("Saturated lookup did not wait for its deadline: " + wait,
                wait.compareTo(Duration.ofSeconds(5)) >= 0 && wait.compareTo(Duration.ofSeconds(7)) < 0);
            assertEquals(503, first.get(1, TimeUnit.SECONDS).intValue());
            Mockito.verify(clientRepository, Mockito.never()).getClient(2);
            Mockito.verifyNoInteractions(clientSystemHttpClient);
        } finally {
            releaseWorker.release();
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void rejectsExcessLookupsImmediatelyWhileQueuedLookupsCanSucceed() throws Exception {
        classUnderTest.setLookupWorkers(1);
        var workerEntered = new CountDownLatch(1);
        var releaseWorker = new CountDownLatch(1);
        var client = getClient();
        client.setProjects(Set.of(new Project()));
        Mockito.when(clientRepository.getClient(1)).thenAnswer(invocation -> {
            workerEntered.countDown();
            releaseWorker.await();
            return client;
        });
        Mockito.when(clientRepository.getClient(2)).thenReturn(client);
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
            .build();
        var lookupExecutor = (ThreadPoolExecutor) ReflectionTestUtils.getField(classUnderTest, "clientLookups");
        var caller = new IapIdentity.Caller("subject-a", false);
        var callers = Executors.newFixedThreadPool(5);
        try {
            var first = callers.submit(() -> mvc.perform(get("/client/1")
                .requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE, caller)).andReturn().getResponse().getStatus());
            assertTrue("First lookup never entered its worker", workerEntered.await(3, TimeUnit.SECONDS));
            var queued = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 4; i++) {
                queued.add(callers.submit(() -> mvc.perform(get("/client/2")
                    .requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE, caller)).andReturn().getResponse().getStatus()));
            }
            long waitForQueue = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (lookupExecutor.getQueue().size() < 4 && System.nanoTime() < waitForQueue) {
                Thread.sleep(5);
            }
            assertEquals(4, lookupExecutor.getQueue().size());

            long started = System.nanoTime();
            mvc.perform(get("/client/3").requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE, caller))
                .andExpect(status().isServiceUnavailable());
            assertTrue("Overload should not wait for the lookup deadline",
                System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1));
            Mockito.verify(clientRepository, Mockito.never()).getClient(3);

            releaseWorker.countDown();
            assertEquals(200, first.get(2, TimeUnit.SECONDS).intValue());
            for (var request : queued) {
                assertEquals(200, request.get(2, TimeUnit.SECONDS).intValue());
            }
            Mockito.verify(clientRepository, times(4)).getClient(2);
        } finally {
            releaseWorker.countDown();
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void capsRunningAndQueuedLookupsPerSubjectBeforeCallingTheRepository() throws Exception {
        classUnderTest.setLookupWorkers(3);
        classUnderTest.setMaxLookupSlotsPerCaller(2);
        var workerEntered = new CountDownLatch(3);
        var releaseWorker = new CountDownLatch(1);
        var client = getClient();
        client.setProjects(Set.of(new Project()));
        Mockito.when(clientRepository.getClient(1)).thenAnswer(call -> {
            workerEntered.countDown();
            releaseWorker.await();
            return client;
        });
        Mockito.when(clientRepository.getClient(2)).thenReturn(client);
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint).build();
        var lookupExecutor = (ThreadPoolExecutor) ReflectionTestUtils.getField(classUnderTest, "clientLookups");
        var callers = Executors.newFixedThreadPool(5);
        try {
            var first = callers.submit(() -> classUnderTest.getClient(1, "subject-a"));
            var blockerOne = callers.submit(() -> classUnderTest.getClient(1, "subject-b"));
            var blockerTwo = callers.submit(() -> classUnderTest.getClient(1, "subject-b"));
            assertTrue(workerEntered.await(2, TimeUnit.SECONDS));
            var queued = callers.submit(() -> classUnderTest.getClient(2, "subject-a"));
            var other = callers.submit(() -> classUnderTest.getClient(2, "subject-c"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (lookupExecutor.getQueue().size() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(2, lookupExecutor.getQueue().size());
            mvc.perform(get("/client/3").requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE,
                new IapIdentity.Caller("subject-a", false))).andExpect(status().isServiceUnavailable());
            Mockito.verify(clientRepository, Mockito.never()).getClient(3);
            releaseWorker.countDown();
            for (var result : List.of(first, blockerOne, blockerTwo, queued, other)) {
                assertSame(client, result.get(2, TimeUnit.SECONDS));
            }
            assertSame(client, classUnderTest.getClient(2, "subject-a"));
        } finally {
            releaseWorker.countDown();
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }


    @Test
    public void rejectsExcessProjectEnrichmentsImmediatelyWhileAdmittedRequestsComplete() throws Exception {
        assertProjectEnrichmentLimit(4);
    }

    @Test
    public void canExplicitlyDisablePerSubjectCapsForTheGlobalCapacitySmoke() throws Exception {
        try (var context = clientServiceContext(null)) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("capacity-smoke",
                Map.of("CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER", "0", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER", "0",
                    "jdbc.maximumPoolSize", "3")));
            context.refresh();
            classUnderTest = context.getBean(ClientServiceImpl.class);
            assertOverlappingLookups(false);
            assertProjectEnrichmentLimit(4);
        }
    }

    @Test
    public void enabledLookupCapLeavesAWorkerForAnotherSubject() throws Exception {
        try (var context = clientServiceContext(null)) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lookup-limit",
                Map.of("jdbc.maximumPoolSize", "3", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER", "2")));
            context.refresh();
            classUnderTest = context.getBean(ClientServiceImpl.class);
            assertOverlappingLookups(true);
        }
    }

    private void assertOverlappingLookups(boolean capped) throws Exception {
        var client = getClient();
        client.setProjects(Set.of(new Project()));
        var firstTwoEntered = new CountDownLatch(2);
        var lastEntered = new CountDownLatch(1);
        var releaseWorkers = new CountDownLatch(1);
        Mockito.when(clientRepository.getClient(10)).thenAnswer(call -> {
            firstTwoEntered.countDown();
            releaseWorkers.await();
            return client;
        });
        Mockito.when(clientRepository.getClient(11)).thenAnswer(call -> {
            lastEntered.countDown();
            releaseWorkers.await();
            return client;
        });
        var callers = Executors.newFixedThreadPool(3);
        try {
            var first = callers.submit(() -> classUnderTest.getClient(10, "subject-a"));
            var second = callers.submit(() -> classUnderTest.getClient(10, "subject-a"));
            assertTrue(firstTwoEntered.await(2, TimeUnit.SECONDS));
            if (capped) {
                assertThrows(TransientDataAccessResourceException.class, () -> classUnderTest.getClient(11, "subject-a"));
                Mockito.verify(clientRepository, Mockito.never()).getClient(11);
            }
            var third = callers.submit(() -> classUnderTest.getClient(11, capped ? "subject-b" : "subject-a"));
            assertTrue(lastEntered.await(2, TimeUnit.SECONDS));
            releaseWorkers.countDown();
            for (var result : List.of(first, second, third)) {
                assertSame(client, result.get(2, TimeUnit.SECONDS));
            }
        } finally {
            releaseWorkers.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    public void rejectsStartupWhenLookupCapReachesOrExceedsTheWorkerCount() {
        for (var settings : List.<Map<String, Object>>of(
                Map.of("jdbc.maximumPoolSize", "3", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER", "3"),
                Map.of("jdbc.maximumPoolSize", "20", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER", "16"),
                Map.of("jdbc.maximumPoolSize", "20", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER", "17"))) {
            try (var context = clientServiceContext(null)) {
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lookup-limit", settings));
                var failure = assertThrows(BeanCreationException.class, context::refresh);
                assertEquals("CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER must be less than the lookup worker count",
                    failure.getMostSpecificCause().getMessage());
            }
        }
    }

    @Test
    public void honorsConfiguredProjectEnrichmentLimit() throws Exception {
        try (var context = clientServiceContext(null)) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("enrichment-limit",
                Map.of("client.system.maxConcurrentEnrichments", "2")));
            context.refresh();
            classUnderTest = context.getBean(ClientServiceImpl.class);
            assertProjectEnrichmentLimit(2);
        }
    }

    private void assertProjectEnrichmentLimit(int limit) throws Exception {
        var client = getClient();
        var upstreamEntered = new CountDownLatch(limit);
        var upstreamResponse = new CompletableFuture<HttpResponse<String>>();
        var expected = response(200, "{\"project\":[{\"projectId\":42,\"title\":\"External project\"}]}").join();
        Mockito.when(clientRepository.getClient(org.mockito.ArgumentMatchers.anyInt())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                upstreamEntered.countDown();
                return upstreamResponse;
            });
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
            .build();
        var caller = new IapIdentity.Caller("subject-a", false);
        var callers = Executors.newFixedThreadPool(limit);
        try {
            var admitted = new ArrayList<Future<Integer>>();
            for (int i = 0; i < limit; i++) {
                int id = i + 1;
                admitted.add(callers.submit(() -> mvc.perform(get("/client/" + id)
                    .requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE, caller)).andReturn().getResponse().getStatus()));
            }
            assertTrue("Enrichments never reached the upstream", upstreamEntered.await(2, TimeUnit.SECONDS));

            long started = System.nanoTime();
            mvc.perform(get("/client/" + (limit + 1)).requestAttr(UserIapInterceptor.CALLER_ATTRIBUTE, caller))
                .andExpect(status().isServiceUnavailable());
            assertTrue("Overload should not wait for upstream",
                System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1));
            Mockito.verify(clientSystemHttpClient, times(limit)).sendAsync(any(HttpRequest.class), any());

            upstreamResponse.complete(expected);
            for (var request : admitted) {
                assertEquals(200, request.get(2, TimeUnit.SECONDS).intValue());
            }
            mvc.perform(get("/client/1")).andExpect(status().isOk());
            Mockito.verify(clientSystemHttpClient, times(limit + 1)).sendAsync(any(HttpRequest.class), any());
        } finally {
            upstreamResponse.complete(expected);
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void laterWaiterStillReceivesProjectsAfterTheFirstCallerTimesOut() throws Exception {
        var requestStarted = new CountDownLatch(1);
        var blockedUpstream = new CompletableFuture<HttpResponse<String>>();
        var expected = response(200, "{\"project\":[{\"projectId\":42,\"title\":\"External project\"}]}").join();
        Mockito.when(clientRepository.getClient(1)).thenAnswer(invocation -> getClient());
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                requestStarted.countDown();
                return blockedUpstream;
            });
        var callers = Executors.newFixedThreadPool(2);
        try {
            var first = callers.submit(() ->
                classUnderTest.getClient(1, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200)));
            assertTrue(requestStarted.await(1, TimeUnit.SECONDS));
            var later = callers.submit(() -> classUnderTest.getClient(1));
            awaitProjectWaiters(1, 2);
            assertTrue(first.get(2, TimeUnit.SECONDS).getProjects().isEmpty());
            assertTrue(!blockedUpstream.isCancelled());
            blockedUpstream.complete(expected);
            assertEquals(1, later.get(2, TimeUnit.SECONDS).getProjects().size());
            Mockito.verify(clientSystemHttpClient).sendAsync(any(HttpRequest.class), any());
        } finally {
            blockedUpstream.complete(expected);
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    private void awaitProjectWaiters(int id, int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (classUnderTest.projectWaiterCount(id) != count && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals("Registered enrichment waiters", count, classUnderTest.projectWaiterCount(id));
    }

    @Test
    public void sameClientEnrichmentsShareOneSlotWhileAnotherClientCompletes() throws Exception {
        int count = 5;
        classUnderTest.setMaxConcurrentEnrichments(2);
        var upstreamEntered = new CountDownLatch(1);
        var blockedUpstream = new CompletableFuture<HttpResponse<String>>();
        var expected = response(200, "{\"project\":[{\"projectId\":42,\"title\":\"External project\"}]}");
        Mockito.when(clientRepository.getClient(1)).thenAnswer(invocation -> getClient());
        Mockito.when(clientRepository.getClient(2)).thenReturn(getClient());
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                HttpRequest request = invocation.getArgument(0);
                if (request.uri().getPath().endsWith("/1/projects")) {
                    upstreamEntered.countDown();
                    return blockedUpstream;
                }
                return expected;
            });
        var callers = Executors.newFixedThreadPool(count + 1);
        try {
            var sameClient = new ArrayList<Future<Client>>();
            for (int i = 0; i < count; i++) {
                sameClient.add(callers.submit(() -> classUnderTest.getClient(1)));
            }
            assertTrue(upstreamEntered.await(2, TimeUnit.SECONDS));
            awaitProjectWaiters(1, count);
            assertEquals(1, callers.submit(() -> classUnderTest.getClient(2)).get(2, TimeUnit.SECONDS).getProjects().size());
            blockedUpstream.complete(expected.join());
            for (var call : sameClient) {
                assertEquals(1, call.get(2, TimeUnit.SECONDS).getProjects().size());
            }
            Mockito.verify(clientSystemHttpClient, times(2)).sendAsync(any(HttpRequest.class), any());
        } finally {
            blockedUpstream.complete(expected.join());
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void limitsEachSubjectWithoutBlockingOtherSubjectsOrCancellingSharedResults() throws Exception {
        classUnderTest.setMaxProjectSlotsPerCaller(2);
        var entered = new CountDownLatch(2);
        var pending = new CompletableFuture<HttpResponse<String>>();
        var expected = response(200, "{\"project\":[{\"projectId\":42}]}").join();
        Mockito.when(clientRepository.getClient(org.mockito.ArgumentMatchers.anyInt())).thenAnswer(call -> getClient());
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(call -> {
                entered.countDown();
                return pending;
            });
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint).build();
        String attribute = UserIapInterceptor.CALLER_ATTRIBUTE;
        var caller = new IapIdentity.Caller("subject-a", false);
        var callers = Executors.newFixedThreadPool(5);
        try {
            var first = callers.submit(() -> classUnderTest.getClient(1, "subject-a"));
            var second = callers.submit(() -> classUnderTest.getClient(2, "subject-a"));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            mvc.perform(get("/client/3").requestAttr(attribute, caller)).andExpect(status().isServiceUnavailable());
            var waiterOne = callers.submit(() -> classUnderTest.getClient(1, "subject-a"));
            var waiterTwo = callers.submit(() -> classUnderTest.getClient(2, "subject-a"));
            awaitProjectWaiters(1, 2);
            awaitProjectWaiters(2, 2);
            mvc.perform(get("/client/1").requestAttr(attribute, caller)).andExpect(status().isServiceUnavailable());
            var other = callers.submit(() -> classUnderTest.getClient(1, "subject-b"));
            awaitProjectWaiters(1, 3);
            pending.complete(expected);
            for (var result : List.of(first, second, waiterOne, waiterTwo, other)) {
                assertEquals(1, result.get(2, TimeUnit.SECONDS).getProjects().size());
            }
            mvc.perform(get("/client/3").requestAttr(attribute, caller)).andExpect(status().isOk());
            Mockito.verify(clientSystemHttpClient, times(3)).sendAsync(any(HttpRequest.class), any());
        } finally {
            pending.complete(expected);
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void rejectsExcessWaitersForTheSameClientWithoutCancellingTheirFlight() throws Exception {
        int limit = ClientServiceImpl.MAX_WAITERS_PER_PROJECT_FLIGHT;
        var stalled = new CompletableFuture<HttpResponse<String>>();
        var expected = response(200, "{\"project\":[{\"projectId\":42}]}").join();
        Mockito.when(clientRepository.getClient(1)).thenAnswer(invocation -> getClient());
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenReturn(stalled);
        var endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", classUnderTest);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
            .build();
        var callers = Executors.newFixedThreadPool(limit + 1);
        try {
            var admitted = new ArrayList<Future<Client>>();
            for (int i = 0; i < limit; i++) {
                admitted.add(callers.submit(() -> classUnderTest.getClient(1)));
            }
            awaitProjectWaiters(1, limit);
            callers.submit(() -> mvc.perform(get("/client/1")).andExpect(status().isServiceUnavailable()))
                .get(1, TimeUnit.SECONDS);
            assertEquals(limit, classUnderTest.projectWaiterCount(1));
            assertFalse(stalled.isDone());
            stalled.complete(expected);
            for (var call : admitted) {
                assertEquals(42, call.get(2, TimeUnit.SECONDS).getProjects().iterator().next().getId());
            }
            Mockito.verify(clientSystemHttpClient).sendAsync(any(HttpRequest.class), any());
        } finally {
            stalled.complete(expected);
            callers.shutdownNow();
            classUnderTest.stopClientLookups();
        }
    }

    @Test
    public void skipsClientSystemWhenTheDatabaseReadConsumesTheLookupBudget() {
        Client client = getClient();
        var releaseDatabase = new CountDownLatch(1);
        Mockito.when(clientRepository.getClient(client.getId())).thenAnswer(invocation -> {
            releaseDatabase.await();
            return client;
        });

        try {
            assertThrows(QueryTimeoutException.class, () -> classUnderTest.getClient(client.getId()));
            Mockito.verifyNoInteractions(clientSystemHttpClient);
        } finally {
            releaseDatabase.countDown();
        }
    }

    @Test
    public void cancelsEachStalledBodyAfterHeadersArrive() {
        Client client = getClient();
        ReflectionTestUtils.setField(classUnderTest, "readTimeoutMs", 20L);
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        HttpResponse.ResponseInfo headers = mock(HttpResponse.ResponseInfo.class);
        Mockito.when(headers.statusCode()).thenReturn(200);
        List<CompletableFuture<HttpResponse<String>>> attempts = new ArrayList<>();
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                HttpResponse.BodyHandler<String> handler = invocation.getArgument(1);
                handler.apply(headers);
                CompletableFuture<HttpResponse<String>> stalled = new CompletableFuture<>();
                attempts.add(stalled);
                return stalled;
            });

        assertSame(client, classUnderTest.getClient(client.getId()));
        assertEquals(4, attempts.size());
        assertTrue(attempts.stream().allMatch(CompletableFuture::isCancelled));
    }

    @Test
    public void skipsNullProjectsWithoutDroppingValidProjects() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> response(200, "{\"project\":[null,{\"projectId\":42,\"title\":\"Valid\"},null]}"));

        Client enriched = classUnderTest.getClient(client.getId());
        assertEquals(1, enriched.getProjects().size());
        assertEquals(42, enriched.getProjects().iterator().next().getId());
    }

    @Test
    public void cancelsAndDoesNotRetryAnOversizedProjectBody() {
        Client client = getClient();
        Mockito.when(clientRepository.getClient(client.getId())).thenReturn(client);
        HttpResponse.ResponseInfo headers = mock(HttpResponse.ResponseInfo.class);
        Mockito.when(headers.statusCode()).thenReturn(200);
        Flow.Subscription subscription = mock(Flow.Subscription.class);
        Mockito.when(clientSystemHttpClient.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
            .thenAnswer(invocation -> {
                HttpResponse.BodyHandler<String> handler = invocation.getArgument(1);
                HttpResponse.BodySubscriber<String> subscriber = handler.apply(headers);
                subscriber.onSubscribe(subscription);
                subscriber.onNext(List.of(ByteBuffer.allocate(1024 * 1024)));
                Mockito.verify(subscription, Mockito.never()).cancel();
                subscriber.onNext(List.of(ByteBuffer.allocate(1)));
                return subscriber.getBody().thenCompose(body -> response(200, body)).toCompletableFuture();
            });

        assertSame(client, classUnderTest.getClient(client.getId()));
        Mockito.verify(subscription).cancel();
        Mockito.verify(clientSystemHttpClient).sendAsync(any(HttpRequest.class), any());
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<HttpResponse<String>> response(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        Mockito.when(response.statusCode()).thenReturn(status);
        if (body != null) {
            Mockito.when(response.body()).thenReturn(body);
        }
        return CompletableFuture.completedFuture(response);
    }

    @Test
    public void testCreateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.clientExists(client.getId())).thenReturn(false);
        Mockito.doNothing().when(clientRepository).createClient(client);

        classUnderTest.createClient(client);

        Mockito.verify(clientRepository, times(1)).createClient(client);
        Mockito.verify(clientRepository, Mockito.never()).getClient(client.getId());
    }

    @Test(expected = SnowmanException.class)
    public void testCreateClientThrowsException() throws SnowmanException {
        Client client = getClient();

        Mockito.when(clientRepository.clientExists(client.getId())).thenReturn(true);
        classUnderTest.createClient(client);
    }

    @Test
    public void testUpdateClient() throws Exception {
        Client client = getClient();

        Mockito.when(clientRepository.clientExists(client.getId())).thenReturn(true);
        Mockito.doNothing().when(clientRepository).updateClient(client);

        classUnderTest.updateClient(client);

        Mockito.verify(clientRepository, times(1)).updateClient(client);
        Mockito.verify(clientRepository, Mockito.never()).getClient(client.getId());
        Mockito.verifyNoInteractions(clientSystemHttpClient);
    }

    @Test
    public void testDeleteClient() throws Exception {
        int clientId = 1;

        Mockito.when(clientRepository.clientExists(clientId)).thenReturn(true);
        Mockito.doNothing().when(clientRepository).deleteClient(clientId);

        classUnderTest.deleteClient(clientId);

        Mockito.verify(clientRepository, times(1)).deleteClient(clientId);
        Mockito.verify(clientRepository, Mockito.never()).getClient(clientId);
        Mockito.verifyNoInteractions(clientSystemHttpClient);
    }

    @Test(expected = SnowmanException.class)
    public void testDeleteClientThrowException_whenNothingToDelete() throws SnowmanException {
        int clientId = 1;

        Mockito.when(clientRepository.clientExists(clientId)).thenReturn(false);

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
