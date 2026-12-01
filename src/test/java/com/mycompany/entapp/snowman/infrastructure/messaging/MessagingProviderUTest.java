package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubInvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubNotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher;
import org.junit.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MessagingProviderUTest {

    @Test
    public void defaultsToActiveMqAndAcceptsEitherProviderCaseInsensitively() {
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve(null));
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve(" "));
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve("ActiveMQ"));
        assertEquals(MessagingProvider.PUBSUB, MessagingProvider.resolve(" PUBSUB "));
        assertEquals(MessagingProvider.PUBSUB_PROFILE, MessagingProvider.PUBSUB.profile());
        assertEquals(MessagingProvider.ACTIVEMQ_PROFILE, MessagingProvider.ACTIVEMQ.profile());
    }

    @Test
    public void rejectsUnknownProvider() {
        assertThrows(IllegalArgumentException.class, () -> MessagingProvider.resolve("kafka"));
    }

    @Test
    public void wiresJmsAdaptersWhenProviderIsUnset() {
        try (GenericXmlApplicationContext context = MessagingContexts.start(Collections.emptyMap())) {
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof InvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof NotificationAdapter);
            assertTrue(context.getBeansOfType(PubSubTopicPublisher.class).isEmpty());
        }
    }

    @Test
    public void wiresPubSubAdaptersWithoutJmsBeansWhenProviderIsPubSub() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "pubsub",
            "PUBSUB_PROJECT_ID", "snowman-test", "PUBSUB_EMULATOR_HOST", "localhost:1");
        try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PubSubPayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof PubSubInvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof PubSubNotificationAdapter);
            assertFalse(context.containsBean("connectionFactory"));
            assertEquals("projects/snowman-test/topics/payroll-system",
                context.getBean("payrollPublisher", PubSubTopicPublisher.class).getTopicName().toString());
        }
    }

    @Test
    public void acceptsPublishTimeoutsShorterThanTheInitialRetryDelay() throws Exception {
        new com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher(
            "snowman-local", "payroll-system", "localhost:8085", 50).destroy();
    }

    @Test
    public void rejectsNonPositivePublishTimeout() {
        assertThrows(IllegalArgumentException.class, () ->
            new com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher(
                "snowman-local", "payroll-system", "localhost:8085", 0));
    }

    @Test
    public void rejectsSpringProfileNamingTheOtherTransport() {
        GenericXmlApplicationContext context = new GenericXmlApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
            "test", java.util.Map.of(MessagingProvider.PROPERTY, "activemq")));
        context.getEnvironment().setActiveProfiles(MessagingProvider.PUBSUB_PROFILE);
        assertThrows(IllegalStateException.class, () -> new MessagingProviderInitializer().initialize(context));
    }

    @Test
    public void pubSubFailsFastWithoutProjectId() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "pubsub", "PUBSUB_EMULATOR_HOST", "localhost:1");
        BeanCreationException e = assertThrows(BeanCreationException.class, () -> MessagingContexts.start(properties));
        assertTrue(e.getMostSpecificCause().getMessage().contains("PUBSUB_PROJECT_ID"));
    }
}
