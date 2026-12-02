/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.UnsignedApiReadBudget;
import com.mycompany.entapp.snowman.infrastructure.db.ClientLookupDeadline;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ProjectResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ClientServiceImpl implements ClientService {

    private static final Logger LOG = LoggerFactory.getLogger(ClientServiceImpl.class);

    private static final int MAX_RETRIES = 3;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_PROJECT_BODY_BYTES = 1024 * 1024;
    private static final int DEFAULT_DB_LOOKUP_WORKERS = 10;
    private static final int MAX_QUEUED_DB_LOOKUPS = 4;
    private static final int DEFAULT_PROJECT_ENRICHMENTS = 4;
    static final int MAX_WAITERS_PER_PROJECT_FLIGHT = 8;
    private static final long LOOKUP_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(6);
    private static final ObjectMapper UPSTREAM_PROJECT_MAPPER = new ObjectMapper()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private String projectsUrl = "http://localhost:8080/client-system/client/{clientId}/projects";

    @Value("${client.system.readTimeoutMs}")
    private long readTimeoutMs = 3000;

    @Autowired
    private HttpClient clientSystemHttpClient;

    @Autowired
    private ClientRepository clientRepository;

    private Semaphore projectEnrichments = new Semaphore(DEFAULT_PROJECT_ENRICHMENTS);
    private int maxProjectSlotsPerCaller;
    private int maxLookupSlotsPerCaller;
    private final ConcurrentHashMap<String, Integer> callerEnrichments = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> callerWaiters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> callerLookups = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, ProjectFlight> inFlightProjects = new ConcurrentHashMap<>();
    private final ExecutorService projectWorkers = Executors.newCachedThreadPool(task -> {
        Thread worker = new Thread(task, "snowman-project-enrichment");
        worker.setDaemon(true);
        return worker;
    });
    private final ThreadPoolExecutor clientLookups = new ThreadPoolExecutor(DEFAULT_DB_LOOKUP_WORKERS,
        DEFAULT_DB_LOOKUP_WORKERS, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_QUEUED_DB_LOOKUPS), task -> {
            Thread worker = new Thread(task, "snowman-client-lookup");
            worker.setDaemon(true);
            return worker;
        });

    public ClientServiceImpl() {
        clientLookups.allowCoreThreadTimeOut(true);
    }

    @Value("${jdbc.maximumPoolSize:10}")
    void setLookupWorkers(int maximumPoolSize) {
        int workers = Math.min(maximumPoolSize, UnsignedApiReadBudget.MAX_LOOKUP_WORKERS);
        if (workers < clientLookups.getCorePoolSize()) {
            clientLookups.setCorePoolSize(workers);
        }
        clientLookups.setMaximumPoolSize(workers);
        clientLookups.setCorePoolSize(workers);
    }

    @PreDestroy
    void stopClientLookups() {
        clientLookups.shutdownNow();
        projectWorkers.shutdownNow();
    }

    @Value("${client.system.maxConcurrentEnrichments:4}")
    void setMaxConcurrentEnrichments(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS must be positive");
        }
        projectEnrichments = new Semaphore(limit);
    }

    @Value("${CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER:0}")
    void setMaxProjectSlotsPerCaller(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER must be nonnegative");
        }
        maxProjectSlotsPerCaller = limit;
    }

    @Value("${CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER:0}")
    void setMaxLookupSlotsPerCaller(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER must be nonnegative");
        }
        maxLookupSlotsPerCaller = limit;
    }

    @PostConstruct
    void validateLookupSlotsPerCaller() {
        if (maxLookupSlotsPerCaller > 0 && maxLookupSlotsPerCaller >= clientLookups.getMaximumPoolSize()) {
            throw new IllegalArgumentException("CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER must be less than the lookup worker count");
        }
    }

    @Value("${client.system.projectsUrl:http://localhost:8080/client-system/client/{clientId}/projects}")
    void setProjectsUrl(String projectsUrl) {
        String error = "CLIENT_SYSTEM_PROJECTS_URL must be an absolute HTTPS URL or an HTTP URL on loopback";
        if (projectsUrl.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*\\{clientId\\}.*")) {
            throw new IllegalArgumentException("CLIENT_SYSTEM_PROJECTS_URL must not contain {clientId} in its authority");
        }
        URI uri;
        UriComponents template;
        try {
            template = UriComponentsBuilder.fromUriString(projectsUrl).build();
            uri = projectUri(projectsUrl, 1);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(error);
        }
        if (!containsClientId(template.getPath()) && !containsClientId(template.getQuery())) {
            throw new IllegalArgumentException(
                "CLIENT_SYSTEM_PROJECTS_URL must contain the {clientId} placeholder in its path or query");
        }
        if (uri.getHost() == null || uri.getPort() > 65535
                || !("https".equalsIgnoreCase(uri.getScheme())
                || ("http".equalsIgnoreCase(uri.getScheme()) && isLoopbackHost(uri.getHost())))) {
            throw new IllegalArgumentException(error);
        }
        this.projectsUrl = projectsUrl;
    }

    private static boolean containsClientId(String component) {
        return component != null && component.contains("{clientId}");
    }

    private static boolean isLoopbackHost(String host) {
        if ("localhost".equalsIgnoreCase(host) || "localhost.".equalsIgnoreCase(host)) {
            return true;
        }
        if (host.startsWith("[") || host.matches("127(?:\\.[0-9]{1,3}){3}")) {
            try {
                return InetAddress.getByName(host).isLoopbackAddress();
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return false;
    }

    @Override
    public Client getClient(int clientId) {
        return getClient(clientId, (String) null);
    }

    @Override
    public Client getClient(int clientId, String callerSubject) {
        return getClient(clientId, System.nanoTime() + LOOKUP_BUDGET_NANOS, callerSubject);
    }

    Client getClient(int clientId, long deadline) {
        return getClient(clientId, deadline, null);
    }

    private Client getClient(int clientId, long deadline, String callerSubject) {
        Client client = lookupClient(clientId, deadline, callerSubject);

        LOG.info("Looked up client ID {}", clientId);

        if (client != null && (client.getProjects() == null || client.getProjects().isEmpty())) {
            if (deadline - System.nanoTime() > 0) {
                String body = sharedProjects(clientId, deadline, callerSubject);
                if (body != null) {
                    return processResponse(body, client);
                }
            }
            LOG.warn("Unable to retrieve projects from client-system for client {}", clientId);
        }

        return client;
    }

    private String sharedProjects(int clientId, long deadline, String callerSubject) {
        String limitedSubject = maxProjectSlotsPerCaller == 0 ? null : callerSubject;
        var candidate = new ProjectFlight(new FutureTask<>(
            () -> fetchProjects(clientId, System.nanoTime() + LOOKUP_BUDGET_NANOS)));
        var flight = inFlightProjects.compute(clientId, (id, existing) -> {
            if (existing != null) {
                if (existing.waiters >= MAX_WAITERS_PER_PROJECT_FLIGHT) {
                    throw new TransientDataAccessResourceException("Client project enrichment waiter capacity exhausted");
                }
                acquireCallerSlot(callerWaiters, limitedSubject, maxProjectSlotsPerCaller);
                existing.waiters++;
                return existing;
            }
            acquireCallerSlot(callerEnrichments, limitedSubject, maxProjectSlotsPerCaller);
            if (!projectEnrichments.tryAcquire()) {
                releaseCallerSlot(callerEnrichments, limitedSubject);
                throw new TransientDataAccessResourceException("Client project enrichment capacity exhausted");
            }
            return candidate;
        });
        try {
            if (flight == candidate) {
                startProjectFlight(clientId, flight, limitedSubject);
            }
            return flight.result.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | CancellationException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (e.getCause() instanceof Error failure) {
                throw failure;
            }
            throw new IllegalStateException("Client project enrichment failed", e.getCause());
        } finally {
            if (flight != candidate) {
                releaseCallerSlot(callerWaiters, limitedSubject);
            }
            inFlightProjects.computeIfPresent(clientId, (id, current) -> {
                if (current == flight && --current.waiters == 0) {
                    current.work.cancel(true);
                    return null;
                }
                return current;
            });
        }
    }

    private static void acquireCallerSlot(ConcurrentHashMap<String, Integer> slots, String subject, int limit) {
        if (subject != null) {
            slots.compute(subject, (caller, count) -> {
                if (count != null && count >= limit) {
                    throw new TransientDataAccessResourceException("Per-caller client lookup capacity exhausted");
                }
                return count == null ? 1 : count + 1;
            });
        }
    }

    private static void releaseCallerSlot(ConcurrentHashMap<String, Integer> slots, String subject) {
        if (subject != null) {
            slots.computeIfPresent(subject, (caller, count) -> count == 1 ? null : count - 1);
        }
    }

    private void startProjectFlight(int clientId, ProjectFlight flight, String callerSubject) {
        try {
            projectWorkers.execute(() -> {
                try {
                    flight.work.run();
                } finally {
                    projectEnrichments.release();
                    releaseCallerSlot(callerEnrichments, callerSubject);
                    inFlightProjects.remove(clientId, flight);
                }
                try {
                    flight.result.complete(flight.work.get());
                } catch (ExecutionException e) {
                    flight.result.completeExceptionally(e.getCause());
                } catch (CancellationException e) {
                    flight.result.cancel(false);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    flight.result.cancel(false);
                }
            });
        } catch (RejectedExecutionException e) {
            inFlightProjects.remove(clientId, flight);
            projectEnrichments.release();
            releaseCallerSlot(callerEnrichments, callerSubject);
            flight.result.cancel(false);
            throw new TransientDataAccessResourceException("Client project enrichment is unavailable", e);
        }
    }

    int projectWaiterCount(int clientId) {
        var flight = inFlightProjects.get(clientId);
        return flight == null ? 0 : flight.waiters;
    }

    private static final class ProjectFlight {
        private final FutureTask<String> work;
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private volatile int waiters = 1;

        private ProjectFlight(FutureTask<String> work) {
            this.work = work;
        }
    }

    private Client lookupClient(int clientId, long deadline, String callerSubject) {
        String limitedSubject = maxLookupSlotsPerCaller == 0 ? null : callerSubject;
        var lookup = new FutureTask<>(() -> ClientLookupDeadline.call(deadline, () -> clientRepository.getClient(clientId))) {
            @Override
            public void run() {
                try {
                    super.run();
                } finally {
                    releaseCallerSlot(callerLookups, limitedSubject);
                }
            }
        };
        acquireCallerSlot(callerLookups, limitedSubject, maxLookupSlotsPerCaller);
        try {
            clientLookups.execute(lookup);
            return lookup.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            releaseCallerSlot(callerLookups, limitedSubject);
            throw new TransientDataAccessResourceException("Client database lookup capacity exhausted", e);
        } catch (TimeoutException e) {
            lookup.cancel(true);
            if (clientLookups.remove(lookup)) {
                releaseCallerSlot(callerLookups, limitedSubject);
            }
            throw new QueryTimeoutException("Client database lookup exceeded its deadline", e);
        } catch (InterruptedException e) {
            lookup.cancel(true);
            if (clientLookups.remove(lookup)) {
                releaseCallerSlot(callerLookups, limitedSubject);
            }
            Thread.currentThread().interrupt();
            throw new TransientDataAccessResourceException("Client database lookup interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (e.getCause() instanceof Error failure) {
                throw failure;
            }
            throw new TransientDataAccessResourceException("Client database lookup failed", e.getCause());
        }
    }

    private static URI projectUri(String projectsUrl, int clientId) {
        return URI.create(projectsUrl.replace("{clientId}", Integer.toString(clientId)));
    }

    private String fetchProjects(int clientId, long deadline) {
        URI uri = projectUri(projectsUrl, clientId);
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            if (deadline - System.nanoTime() <= 0) {
                break;
            }
            try {
                ProjectResponse response = fetchProjectAttempt(uri, deadline, attempt);
                if (response.status() == HttpStatus.OK.value()) {
                    return response.body();
                }
                if (response.status() < 500 || response.status() >= 600) {
                    break;
                }
            } catch (TimeoutException ignored) {
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof IOException) || isBodyLimitExceeded(e.getCause())) {
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            long backoff = TimeUnit.MILLISECONDS.toNanos(100L << attempt);
            if (attempt == MAX_RETRIES || deadline - System.nanoTime() <= backoff) {
                break;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return null;
    }

    private ProjectResponse fetchProjectAttempt(URI origin, long deadline, int retry)
            throws TimeoutException, ExecutionException, InterruptedException {
        URI current = origin;
        for (int redirects = 0; ; redirects++) {
            ProjectResponse response = requestProjects(current, deadline, redirects == 0 && retry > 0);
            if (!isRedirect(response.status()) || redirects == MAX_REDIRECTS) {
                return response;
            }
            URI next = sameOriginRedirect(origin, current, response.location());
            if (next == null) {
                return response;
            }
            current = next;
        }
    }

    private ProjectResponse requestProjects(URI uri, long deadline, boolean retry)
            throws TimeoutException, ExecutionException, InterruptedException {
        long attemptStarted = System.nanoTime();
        if (deadline - attemptStarted <= 0) {
            throw new TimeoutException();
        }
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        CompletableFuture<ResponseHeaders> headers = new CompletableFuture<>();
        if (retry) {
            LOG.warn("client_system_rest_retry");
        }
        CompletableFuture<HttpResponse<String>> responseFuture = clientSystemHttpClient.sendAsync(request, response -> {
            int status = response.statusCode();
            String location = isRedirect(status) ? response.headers().firstValue("Location").orElse(null) : null;
            headers.complete(new ResponseHeaders(status, location, System.nanoTime()));
            return status == HttpStatus.OK.value()
                ? new ProjectBodySubscriber()
                : HttpResponse.BodySubscribers.replacing("");
        });
        try {
            CompletableFuture.anyOf(headers, responseFuture)
                .get(remainingReadNanos(attemptStarted, deadline), TimeUnit.NANOSECONDS);
            ResponseHeaders received = headers.getNow(null);
            if (received != null && received.status() != HttpStatus.OK.value()) {
                responseFuture.cancel(true);
                return new ProjectResponse(received.status(), received.location(), null);
            }
            HttpResponse<String> response = responseFuture.get(
                remainingReadNanos(received == null ? attemptStarted : received.receivedAt(), deadline),
                TimeUnit.NANOSECONDS);
            return new ProjectResponse(response.statusCode(),
                isRedirect(response.statusCode()) ? response.headers().firstValue("Location").orElse(null) : null,
                response.body());
        } catch (TimeoutException | InterruptedException e) {
            responseFuture.cancel(true);
            throw e;
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static URI sameOriginRedirect(URI origin, URI current, String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        try {
            URI next = location.startsWith("?")
                ? URI.create(current.toString().split("[?#]", 2)[0] + location)
                : current.resolve(location);
            if (next.getHost() != null && next.getUserInfo() == null
                    && origin.getScheme().equalsIgnoreCase(next.getScheme())
                    && origin.getHost().equalsIgnoreCase(next.getHost())
                    && effectivePort(origin) == effectivePort(next)) {
                return next;
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    private long remainingReadNanos(long phaseStarted, long deadline) {
        long now = System.nanoTime();
        long remaining = deadline - now;
        if (readTimeoutMs > 0) {
            remaining = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(readTimeoutMs) - (now - phaseStarted));
        }
        return Math.max(0, remaining);
    }

    private record ResponseHeaders(int status, String location, long receivedAt) {
    }

    private record ProjectResponse(int status, String location, String body) {
    }

    private static boolean isBodyLimitExceeded(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ProjectBodyTooLargeException) {
                return true;
            }
        }
        return false;
    }

    private static final class ProjectBodyTooLargeException extends IOException {
    }

    private static final class ProjectBodySubscriber implements HttpResponse.BodySubscriber<String> {
        private final HttpResponse.BodySubscriber<String> delegate =
            HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        private Flow.Subscription subscription;
        private int remaining = MAX_PROJECT_BODY_BYTES;
        private boolean tooLarge;

        @Override
        public CompletionStage<String> getBody() {
            return delegate.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (tooLarge) {
                return;
            }
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > remaining) {
                    tooLarge = true;
                    delegate.onError(new ProjectBodyTooLargeException());
                    subscription.cancel();
                    return;
                }
                remaining -= buffer.remaining();
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable throwable) {
            if (!tooLarge) {
                delegate.onError(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (!tooLarge) {
                delegate.onComplete();
            }
        }
    }

    private Client processResponse(String body, Client client) {
        Set<Project> projects = new HashSet<>();
        try {
            if (body != null && !body.isBlank()) {
                JsonNode projectData = UPSTREAM_PROJECT_MAPPER.readTree(body).path("project");
                Iterable<JsonNode> entries = projectData.isObject()
                    ? Collections.singleton(projectData) : projectData;
                for (JsonNode entry : entries) {
                    if (entry.isNull()) {
                        continue;
                    }
                    ProjectResource resource = UPSTREAM_PROJECT_MAPPER.treeToValue(entry, ProjectResource.class);
                    projects.add(ProjectResourceMapper.mapToProject(resource));
                }
            }
        } catch (IOException e) {
            LOG.warn("Unable to read projects from client-system for client {}", client.getId());
            projects.clear();
        }

        Client enrichedClient = new Client();
        enrichedClient.setId(client.getId());
        enrichedClient.setClientName(client.getClientName());
        enrichedClient.setProjects(projects);
        return enrichedClient;
    }

    @Override
    @Transactional
    public void createClient(Client client) throws SnowmanException {

        LOG.info("Creating client ID {}", client.getId());

        if (clientRepository.clientExists(client.getId())) {
            throw new SnowmanException("Client already exists");
        }

        clientRepository.createClient(client);
    }

    @Override
    @Transactional
    public void updateClient(Client client) throws SnowmanException {

        LOG.info("Updating client ID {}", client.getId());

        if (!clientRepository.clientExists(client.getId())) {
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.updateClient(client);
    }

    @Override
    @Transactional
    public void deleteClient(int clientId) throws SnowmanException {

        LOG.info("Deleting client with id {}", clientId);

        if (!clientRepository.clientExists(clientId)) {
            LOG.error("Trying to delete a client with id {} that doesn't exist", clientId);
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.deleteClient(clientId);
    }
}
