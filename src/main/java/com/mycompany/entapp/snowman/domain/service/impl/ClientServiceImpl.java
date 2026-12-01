/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.exception.SnowmanException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ProjectResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class ClientServiceImpl implements ClientService {

    private static final Logger LOG = LoggerFactory.getLogger(ClientServiceImpl.class);

    private static final int MAX_RETRIES = 3;
    private static final int MAX_PROJECT_BODY_BYTES = 1024 * 1024;
    private static final long LOOKUP_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(6);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Value("${client.system.projectsUrl:http://localhost:8080/client-system/client/{clientId}/projects}")
    private String projectsUrl = "http://localhost:8080/client-system/client/{clientId}/projects";

    @Value("${client.system.readTimeoutMs}")
    private long readTimeoutMs = 3000;

    @Autowired
    private HttpClient clientSystemHttpClient;

    @Autowired
    private ClientRepository clientRepository;

    @Override
    public Client getClient(int clientId) {
        long deadline = System.nanoTime() + LOOKUP_BUDGET_NANOS;
        Client client = clientRepository.getClient(clientId);

        LOG.info("Retrieved client: {}", client);

        if (client != null && (client.getProjects() == null || client.getProjects().isEmpty())) {
            String body = fetchProjects(clientId, deadline);
            if (body != null) {
                return processResponse(body, client);
            }
            LOG.warn("Unable to retrieve projects from client-system for client {}", clientId);
        }

        return client;
    }

    private String fetchProjects(int clientId, long deadline) {
        URI uri = UriComponentsBuilder.fromUriString(projectsUrl).buildAndExpand(clientId).encode().toUri();
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            long attemptStarted = System.nanoTime();
            CompletableFuture<ResponseHeaders> headers = new CompletableFuture<>();
            CompletableFuture<HttpResponse<String>> responseFuture = clientSystemHttpClient.sendAsync(request, response -> {
                headers.complete(new ResponseHeaders(response.statusCode(), System.nanoTime()));
                return response.statusCode() == HttpStatus.OK.value()
                    ? new ProjectBodySubscriber()
                    : HttpResponse.BodySubscribers.replacing("");
            });
            try {
                CompletableFuture.anyOf(headers, responseFuture)
                    .get(remainingReadNanos(attemptStarted, deadline), TimeUnit.NANOSECONDS);
                ResponseHeaders received = headers.getNow(null);
                int status;
                if (received != null && received.status() != HttpStatus.OK.value()) {
                    status = received.status();
                    responseFuture.cancel(true);
                } else {
                    HttpResponse<String> response = responseFuture.get(
                        remainingReadNanos(received == null ? attemptStarted : received.receivedAt(), deadline),
                        TimeUnit.NANOSECONDS);
                    status = response.statusCode();
                    if (status == HttpStatus.OK.value()) {
                        return response.body();
                    }
                }
                if (status < 500 || status >= 600) {
                    break;
                }
            } catch (TimeoutException e) {
                responseFuture.cancel(true);
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof IOException) || isBodyLimitExceeded(e.getCause())) {
                    break;
                }
            } catch (InterruptedException e) {
                responseFuture.cancel(true);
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

    private long remainingReadNanos(long phaseStarted, long deadline) {
        long now = System.nanoTime();
        long remaining = deadline - now;
        if (readTimeoutMs > 0) {
            remaining = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(readTimeoutMs) - (now - phaseStarted));
        }
        return Math.max(0, remaining);
    }

    private record ResponseHeaders(int status, long receivedAt) {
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
                JsonNode projectData = OBJECT_MAPPER.readTree(body).path("project");
                Iterable<JsonNode> entries = projectData.isObject()
                    ? Collections.singleton(projectData) : projectData;
                for (JsonNode entry : entries) {
                    if (entry.isNull()) {
                        continue;
                    }
                    ProjectResource resource = OBJECT_MAPPER.treeToValue(entry, ProjectResource.class);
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

        LOG.info("Creating client {}", client);

        if (clientRepository.getClient(client.getId()) != null) {
            throw new SnowmanException("Client already exists");
        }

        clientRepository.createClient(client);
    }

    @Override
    @Transactional
    public void updateClient(Client client) throws SnowmanException {

        LOG.info("Updating client {}", client);

        if (clientRepository.getClient(client.getId()) == null) {
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.updateClient(client);
    }

    @Override
    @Transactional
    public void deleteClient(int clientId) throws SnowmanException {

        LOG.info("Deleting client with id {}", clientId);

        if (clientRepository.getClient(clientId) == null) {
            LOG.error("Trying to delete a client with id {} that doesn't exist", clientId);
            throw new SnowmanException("Client doesn't exists");
        }

        clientRepository.deleteClient(clientId);
    }
}
