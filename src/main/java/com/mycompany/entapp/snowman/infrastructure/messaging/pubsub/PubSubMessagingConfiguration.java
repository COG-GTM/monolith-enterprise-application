package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.io.IOException;

@Configuration
@Profile(MessagingProvider.PUBSUB_PROFILE)
public class PubSubMessagingConfiguration {

    @Value("${pubsub.projectId}")
    private String projectId;

    @Value("${pubsub.emulatorHost}")
    private String emulatorHost;

    @Value("${pubsub.publishTimeoutMs}")
    private long publishTimeoutMs;

    @Bean
    public PubSubTopicPublisher payrollPublisher(@Value("${pubsub.payrollTopic}") String topic) throws IOException {
        return new PubSubTopicPublisher(projectId, topic, emulatorHost, publishTimeoutMs);
    }

    @Bean
    public PubSubTopicPublisher invoicePublisher(@Value("${pubsub.invoiceTopic}") String topic) throws IOException {
        return new PubSubTopicPublisher(projectId, topic, emulatorHost, publishTimeoutMs);
    }

    @Bean
    public PubSubTopicPublisher notificationPublisher(@Value("${pubsub.notificationTopic}") String topic) throws IOException {
        return new PubSubTopicPublisher(projectId, topic, emulatorHost, publishTimeoutMs);
    }
}
