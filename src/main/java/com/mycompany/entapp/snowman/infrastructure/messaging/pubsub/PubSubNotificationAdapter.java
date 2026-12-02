package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.NotificationPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@Profile(MessagingProvider.PUBSUB_PROFILE)
public class PubSubNotificationAdapter implements NotificationPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(PubSubNotificationAdapter.class);

    private final PubSubTopicPublisher publisher;

    public PubSubNotificationAdapter(@Qualifier("notificationPublisher") PubSubTopicPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public void broadcastUpdates(Object object) {
        String messageId = publisher.publish(object, Map.of("payloadType", object.getClass().getSimpleName()));
        LOGGER.info("Published {} update notification to {} as message {}",
            object.getClass().getSimpleName(), publisher.getTopicName(), messageId);
    }
}
