package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.NotificationPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubNotificationAdapter;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Rollback-window adapter: ActiveMQ consumers stay authoritative, Pub/Sub receives a copy.
 * A JMS failure propagates and skips Pub/Sub; a Pub/Sub failure is recorded by {@link DualPublishOutcomes}
 * and never fails the caller, so a retry cannot duplicate the JMS message.
 */
@Component
@Primary
@Profile(MessagingProvider.BOTH_PROFILE)
public class DualNotificationAdapter implements NotificationPort {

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
        } catch (Throwable failure) {
            DualPublishOutcomes.record("notification", object.getClass().getSimpleName(), failure);
            return;
        }
        DualPublishOutcomes.confirmed("notification", object.getClass().getSimpleName());
    }
}
