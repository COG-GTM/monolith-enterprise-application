package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.NotificationPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubNotificationAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Rollback-window adapter: ActiveMQ consumers stay authoritative, Pub/Sub receives a copy.
 * A JMS failure propagates and skips Pub/Sub; a Pub/Sub failure is logged and never fails the caller,
 * so a retry cannot duplicate the JMS message.
 */
@Component
@Primary
@Profile(MessagingProvider.BOTH_PROFILE)
public class DualNotificationAdapter implements NotificationPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(DualNotificationAdapter.class);

    private final NotificationAdapter jms;
    private final PubSubNotificationAdapter pubSub;

    public DualNotificationAdapter(NotificationAdapter jms, PubSubNotificationAdapter pubSub) {
        this.jms = jms;
        this.pubSub = pubSub;
    }

    @Override
    public void broadcastUpdates(Object object) {
        jms.broadcastUpdates(object);
        try {
            pubSub.broadcastUpdates(object);
        } catch (RuntimeException e) {
            LOGGER.error("{} update notification was delivered to ActiveMQ but not confirmed by Pub/Sub (a timed-out publish may still arrive)", object.getClass().getSimpleName(), e);
        }
    }
}
