package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.DateSerializer;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.api.gax.core.NoCredentialsProvider;
import com.google.api.gax.grpc.GrpcTransportChannel;
import com.google.api.gax.retrying.RetrySettings;
import com.google.api.gax.rpc.FixedTransportChannelProvider;
import com.google.cloud.pubsub.v1.Publisher;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.TopicName;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.DisposableBean;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class PubSubTopicPublisher implements DisposableBean {

    static final String CONTENT_TYPE_ATTRIBUTE = "contentType";
    static final String JSON_CONTENT_TYPE = "application/json";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
        .registerModule(new JavaTimeModule())
        // Hibernate loads DATE columns as java.sql.Date, which Jackson would otherwise write date-only
        .registerModule(new SimpleModule().addSerializer(java.sql.Date.class, new DateSerializer()))
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private static final Duration MIN_RETRY_BUDGET = Duration.ofSeconds(10);
    private static final Duration INITIAL_RETRY_DELAY = Duration.ofMillis(100);
    private static final long MIN_RPC_TIMEOUT_MS = 10;
    // Publishes are synchronous, so little is in flight once Jetty has drained; stay inside the 8.5s shutdown cap
    private static final long SHUTDOWN_WAIT_MS = 500;

    private final TopicName topicName;
    private final Publisher publisher;
    private final ManagedChannel emulatorChannel;
    private final long publishTimeoutMs;

    public PubSubTopicPublisher(String projectId, String topicId, String emulatorHost, long publishTimeoutMs)
        throws IOException {
        if (projectId == null || projectId.isBlank()) {
            throw new IllegalArgumentException("PUBSUB_PROJECT_ID (or GOOGLE_CLOUD_PROJECT) is required when MESSAGING_PROVIDER is pubsub or both");
        }
        if (topicId == null || topicId.isBlank()) {
            throw new IllegalArgumentException("Pub/Sub topic id must not be blank");
        }
        if (publishTimeoutMs <= 0) {
            throw new IllegalArgumentException("PUBSUB_PUBLISH_TIMEOUT_MS must be positive, got " + publishTimeoutMs);
        }
        this.topicName = TopicName.of(projectId.trim(), topicId.trim());
        this.publishTimeoutMs = publishTimeoutMs;
        Duration publishTimeout = Duration.ofMillis(Math.max(publishTimeoutMs, MIN_RPC_TIMEOUT_MS));
        Duration initialRetryDelay = publishTimeout.compareTo(INITIAL_RETRY_DELAY) < 0 ? publishTimeout : INITIAL_RETRY_DELAY;
        // The client library rejects retry budgets under 10s
        Duration retryBudget = publishTimeout.compareTo(MIN_RETRY_BUDGET) < 0 ? MIN_RETRY_BUDGET : publishTimeout;
        Publisher.Builder builder = Publisher.newBuilder(topicName)
            .setRetrySettings(RetrySettings.newBuilder()
                .setInitialRetryDelayDuration(initialRetryDelay)
                .setRetryDelayMultiplier(4.0)
                .setMaxRetryDelayDuration(publishTimeout)
                .setInitialRpcTimeoutDuration(publishTimeout)
                .setRpcTimeoutMultiplier(1.0)
                .setMaxRpcTimeoutDuration(publishTimeout)
                .setTotalTimeoutDuration(retryBudget)
                .build());
        if (emulatorHost != null && !emulatorHost.isBlank()) {
            emulatorChannel = ManagedChannelBuilder.forTarget(emulatorHost.trim()).usePlaintext().build();
            builder.setChannelProvider(FixedTransportChannelProvider.create(GrpcTransportChannel.create(emulatorChannel)))
                .setCredentialsProvider(NoCredentialsProvider.create());
        } else {
            emulatorChannel = null;
        }
        this.publisher = builder.build();
    }

    public String publish(Object payload, Map<String, String> attributes) {
        PubsubMessage message = PubsubMessage.newBuilder()
            .setData(ByteString.copyFrom(toJson(payload)))
            .putAllAttributes(attributes)
            .putAttributes(CONTENT_TYPE_ATTRIBUTE, JSON_CONTENT_TYPE)
            .build();
        try {
            return publisher.publish(message).get(publishTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PubSubPublishException("Interrupted publishing to " + topicName, e);
        } catch (ExecutionException e) {
            throw new PubSubPublishException("Failed to publish to " + topicName, e.getCause());
        } catch (TimeoutException e) {
            throw new PubSubPublishException("Timed out after " + publishTimeoutMs + " ms publishing to " + topicName, e);
        }
    }

    public TopicName getTopicName() {
        return topicName;
    }

    static byte[] toJson(Object payload) {
        try {
            return OBJECT_MAPPER.writeValueAsBytes(payload);
        } catch (JsonProcessingException e) {
            throw new PubSubPublishException("Could not serialize " + payload.getClass().getSimpleName() + " to JSON", e);
        }
    }

    @Override
    public void destroy() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(publishTimeoutMs, SHUTDOWN_WAIT_MS));
        try {
            // shutdown() blocks while a timed-out publish is still retrying, so it must not hold up the JVM
            Thread closer = new Thread(publisher::shutdown, "pubsub-shutdown-" + topicName.getTopic());
            closer.setDaemon(true);
            closer.start();
            closer.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            if (!closer.isAlive()) {
                publisher.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } finally {
            if (emulatorChannel != null) {
                emulatorChannel.shutdownNow();
            }
        }
    }
}
