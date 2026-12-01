package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.gax.core.NoCredentialsProvider;
import com.google.api.gax.grpc.GrpcTransportChannel;
import com.google.api.gax.rpc.FixedTransportChannelProvider;
import com.google.api.gax.rpc.TransportChannelProvider;
import com.google.cloud.pubsub.v1.SubscriptionAdminClient;
import com.google.cloud.pubsub.v1.SubscriptionAdminSettings;
import com.google.cloud.pubsub.v1.TopicAdminClient;
import com.google.cloud.pubsub.v1.TopicAdminSettings;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.PullResponse;
import com.google.pubsub.v1.PushConfig;
import com.google.pubsub.v1.ReceivedMessage;
import com.google.pubsub.v1.SubscriptionName;
import com.google.pubsub.v1.TopicName;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dual.DualPublishOutcomes;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPayrollSystemAdapter;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import jakarta.jms.Connection;
import jakarta.jms.MessageConsumer;
import jakarta.jms.ObjectMessage;
import jakarta.jms.Session;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Publishes through the application's messaging ports and consumes what arrives on the broker.
 * Runs only when PUBSUB_EMULATOR_HOST (Pub/Sub emulator) or IT_ACTIVEMQ_BROKER_URL (ActiveMQ) is set;
 * MESSAGING_PROVIDER=both needs both.
 */
public class MessagingProvidersITest {

    private static final String PROJECT = "snowman-it";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void pubSubAdaptersPublishJsonThatSubscribersConsume() throws Exception {
        String emulatorHost = System.getenv("PUBSUB_EMULATOR_HOST");
        assumeTrue("PUBSUB_EMULATOR_HOST not set", emulatorHost != null && !emulatorHost.isBlank());

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> topics = Map.of(
            "PUBSUB_PAYROLL_TOPIC", "payroll-" + suffix,
            "PUBSUB_INVOICE_TOPIC", "invoice-" + suffix,
            "PUBSUB_NOTIFICATION_TOPIC", "notification-" + suffix);

        ManagedChannel channel = ManagedChannelBuilder.forTarget(emulatorHost).usePlaintext().build();
        TransportChannelProvider channelProvider =
            FixedTransportChannelProvider.create(GrpcTransportChannel.create(channel));
        try (TopicAdminClient topicAdmin = TopicAdminClient.create(TopicAdminSettings.newBuilder()
                .setTransportChannelProvider(channelProvider)
                .setCredentialsProvider(NoCredentialsProvider.create()).build());
             SubscriptionAdminClient subscriptionAdmin = SubscriptionAdminClient.create(SubscriptionAdminSettings.newBuilder()
                .setTransportChannelProvider(channelProvider)
                .setCredentialsProvider(NoCredentialsProvider.create()).build())) {

            for (String topic : topics.values()) {
                topicAdmin.createTopic(TopicName.of(PROJECT, topic));
                subscriptionAdmin.createSubscription(SubscriptionName.of(PROJECT, topic + "-sub"),
                    TopicName.of(PROJECT, topic), PushConfig.getDefaultInstance(), 10);
            }

            Map<String, Object> properties = new java.util.HashMap<>(topics);
            properties.put("MESSAGING_PROVIDER", "pubsub");
            properties.put("PUBSUB_PROJECT_ID", PROJECT);
            properties.put("PUBSUB_EMULATOR_HOST", emulatorHost);

            try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
                assertTrue(context.getBean(PayrollSystemPort.class) instanceof PubSubPayrollSystemAdapter);
                MessagingHarness.sendOnce(context, 42, 9);
                context.getBean(NotificationPort.class).broadcastUpdates(client());
            }

            PubsubMessage payroll = pullOne(subscriptionAdmin, topics.get("PUBSUB_PAYROLL_TOPIC"));
            assertEquals("EmployeeId-42", payroll.getAttributesOrThrow("correlationId"));
            assertEquals("true", payroll.getAttributesOrThrow("pristine"));
            assertEquals("application/json", payroll.getAttributesOrThrow("contentType"));
            JsonNode employeeJson = JSON.readTree(payroll.getData().toByteArray());
            assertEquals(42, employeeJson.get("id").asInt());
            assertEquals("Grace", employeeJson.get("firstName").asText());
            assertEquals(employee(), JSON.readValue(payroll.getData().toByteArray(), EmployeeDTO.class));

            PubsubMessage invoice = pullOne(subscriptionAdmin, topics.get("PUBSUB_INVOICE_TOPIC"));
            assertEquals("ClientID-9", invoice.getAttributesOrThrow("correlationId"));
            assertEquals("Acme", JSON.readTree(invoice.getData().toByteArray()).get("clientName").asText());
            assertEquals(client(), JSON.readValue(invoice.getData().toByteArray(), ClientDTO.class));

            PubsubMessage notification = pullOne(subscriptionAdmin, topics.get("PUBSUB_NOTIFICATION_TOPIC"));
            assertEquals("ClientDTO", notification.getAttributesOrThrow("payloadType"));
            assertEquals(9, JSON.readTree(notification.getData().toByteArray()).get("clientId").asInt());
            assertEquals(client(), JSON.readValue(notification.getData().toByteArray(), ClientDTO.class));
            System.out.println("Pub/Sub emulator consumed: payroll=" + payroll.getData().toStringUtf8()
                + " " + payroll.getAttributesMap() + "; invoice=" + invoice.getAttributesMap()
                + "; notification=" + notification.getAttributesMap());
        } finally {
            channel.shutdownNow();
        }
    }

    private static void refuseInheritedBrokerPassword() {
        String password = System.getenv("JMS_PASSWORD");
        assertTrue("Unset JMS_PASSWORD before running the broker tests; the ActiveMQ adapters read it from the"
            + " environment and would send it to the test broker", password == null || password.isEmpty());
    }

    @Test
    public void activeMqAdaptersStillDeliverByDefault() throws Exception {
        String brokerUrl = System.getenv("IT_ACTIVEMQ_BROKER_URL");
        assumeTrue("IT_ACTIVEMQ_BROKER_URL not set", brokerUrl != null && !brokerUrl.isBlank());
        refuseInheritedBrokerPassword();

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> properties = Map.of(
            "JMS_BROKER_URL", brokerUrl,
            "JMS_PAYROLL_QUEUE", "payroll-" + suffix,
            "JMS_INVOICE_QUEUE", "invoice-" + suffix,
            "JMS_NOTIFICATION_TOPIC", "notification-" + suffix);

        ActiveMQConnectionFactory factory = BrokerConnectionFactory.create(brokerUrl, "", "");
        factory.setTrustedPackages(List.of("com.mycompany.entapp.snowman.infrastructure.messaging.dto", "java.util", "java.sql"));
        Connection connection = factory.createConnection();
        try {
            connection.start();
            Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            MessageConsumer notifications = session.createConsumer(session.createTopic("notification-" + suffix));

            try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
                List<String> sent = MessagingHarness.sendOnce(context, 42, 9);
                context.getBean(NotificationPort.class).broadcastUpdates(client());

                ObjectMessage payroll = (ObjectMessage) session.createConsumer(session.createQueue("payroll-" + suffix),
                    "JMSCorrelationID = '" + sent.get(0) + "'").receive(5000);
                assertNotNull("payroll message", payroll);
                assertEquals("EmployeeId-42", payroll.getJMSCorrelationID());
                assertTrue(payroll.getBooleanProperty("pristine"));
                assertEquals(employee(), payroll.getObject());

                ObjectMessage invoice = (ObjectMessage) session.createConsumer(session.createQueue("invoice-" + suffix),
                    "JMSCorrelationID = '" + sent.get(1) + "'").receive(5000);
                assertNotNull("invoice message", invoice);
                assertEquals("ClientID-9", invoice.getJMSCorrelationID());
                assertEquals(client(), invoice.getObject());

                ObjectMessage notification = (ObjectMessage) notifications.receive(5000);
                assertNotNull("notification message", notification);
                assertEquals(client(), notification.getObject());
                System.out.println("ActiveMQ consumed: payroll=" + payroll.getJMSCorrelationID()
                    + " invoice=" + invoice.getJMSCorrelationID() + " notification=" + notification.getObject());
            }
        } finally {
            connection.close();
        }
    }

    @Test
    public void bothKeepsActiveMqConsumersFedWhilePubSubSubscribersGetACopy() throws Exception {
        String emulatorHost = System.getenv("PUBSUB_EMULATOR_HOST");
        String brokerUrl = System.getenv("IT_ACTIVEMQ_BROKER_URL");
        assumeTrue("PUBSUB_EMULATOR_HOST and IT_ACTIVEMQ_BROKER_URL must both be set",
            emulatorHost != null && !emulatorHost.isBlank() && brokerUrl != null && !brokerUrl.isBlank());
        refuseInheritedBrokerPassword();

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> properties = new java.util.HashMap<>(Map.of(
            "MESSAGING_PROVIDER", "both",
            "PUBSUB_PROJECT_ID", PROJECT,
            "PUBSUB_EMULATOR_HOST", emulatorHost,
            "PUBSUB_PAYROLL_TOPIC", "payroll-" + suffix,
            "PUBSUB_INVOICE_TOPIC", "invoice-" + suffix,
            "PUBSUB_NOTIFICATION_TOPIC", "notification-" + suffix,
            "JMS_BROKER_URL", brokerUrl,
            "JMS_PAYROLL_QUEUE", "payroll-" + suffix,
            "JMS_INVOICE_QUEUE", "invoice-" + suffix,
            "JMS_NOTIFICATION_TOPIC", "notification-" + suffix));

        ManagedChannel channel = ManagedChannelBuilder.forTarget(emulatorHost).usePlaintext().build();
        TransportChannelProvider channelProvider =
            FixedTransportChannelProvider.create(GrpcTransportChannel.create(channel));
        ActiveMQConnectionFactory factory = BrokerConnectionFactory.create(brokerUrl, "", "");
        factory.setTrustedPackages(List.of("com.mycompany.entapp.snowman.infrastructure.messaging.dto", "java.util", "java.sql"));
        Connection connection = factory.createConnection();
        try (TopicAdminClient topicAdmin = TopicAdminClient.create(TopicAdminSettings.newBuilder()
                .setTransportChannelProvider(channelProvider)
                .setCredentialsProvider(NoCredentialsProvider.create()).build());
             SubscriptionAdminClient subscriptionAdmin = SubscriptionAdminClient.create(SubscriptionAdminSettings.newBuilder()
                .setTransportChannelProvider(channelProvider)
                .setCredentialsProvider(NoCredentialsProvider.create()).build())) {
            for (String topic : List.of("payroll-" + suffix, "invoice-" + suffix, "notification-" + suffix)) {
                topicAdmin.createTopic(TopicName.of(PROJECT, topic));
                subscriptionAdmin.createSubscription(SubscriptionName.of(PROJECT, topic + "-sub"),
                    TopicName.of(PROJECT, topic), PushConfig.getDefaultInstance(), 10);
            }

            connection.start();
            Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            MessageConsumer notifications = session.createConsumer(session.createTopic("notification-" + suffix));

            try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
                MessagingHarness.sendOnce(context, 42, 9);
                context.getBean(NotificationPort.class).broadcastUpdates(client());
            }

            MessageConsumer payrollQueue = session.createConsumer(session.createQueue("payroll-" + suffix));
            MessageConsumer invoiceQueue = session.createConsumer(session.createQueue("invoice-" + suffix));
            ObjectMessage jmsPayroll = (ObjectMessage) payrollQueue.receive(5000);
            assertNotNull("JMS payroll message", jmsPayroll);
            assertEquals("EmployeeId-42", jmsPayroll.getJMSCorrelationID());
            assertEquals(42, ((EmployeeDTO) jmsPayroll.getObject()).getId());
            ObjectMessage jmsInvoice = (ObjectMessage) invoiceQueue.receive(5000);
            assertNotNull("JMS invoice message", jmsInvoice);
            assertEquals("ClientID-9", jmsInvoice.getJMSCorrelationID());
            ObjectMessage jmsNotification = (ObjectMessage) notifications.receive(5000);
            assertNotNull("JMS notification message", jmsNotification);
            assertEquals(9, ((ClientDTO) jmsNotification.getObject()).getClientId());
            assertNull("one JMS payroll message per correlation ID", payrollQueue.receive(1000));
            assertNull("one JMS invoice message per correlation ID", invoiceQueue.receive(1000));
            assertNull("one JMS notification per broadcast", notifications.receive(1000));

            PubsubMessage payroll = pullOne(subscriptionAdmin, "payroll-" + suffix);
            assertEquals("EmployeeId-42", payroll.getAttributesOrThrow("correlationId"));
            assertEquals(jmsPayroll.getJMSCorrelationID(), payroll.getAttributesOrThrow("correlationId"));
            assertEquals(jmsPayroll.getObject(), JSON.readValue(payroll.getData().toByteArray(), EmployeeDTO.class));
            assertEquals(employee(), jmsPayroll.getObject());
            PubsubMessage invoice = pullOne(subscriptionAdmin, "invoice-" + suffix);
            assertEquals("ClientID-9", invoice.getAttributesOrThrow("correlationId"));
            assertEquals(jmsInvoice.getJMSCorrelationID(), invoice.getAttributesOrThrow("correlationId"));
            assertEquals(jmsInvoice.getObject(), JSON.readValue(invoice.getData().toByteArray(), ClientDTO.class));
            assertEquals(client(), jmsInvoice.getObject());
            PubsubMessage notification = pullOne(subscriptionAdmin, "notification-" + suffix);
            assertEquals("ClientDTO", notification.getAttributesOrThrow("payloadType"));
            assertEquals(jmsNotification.getObject(), JSON.readValue(notification.getData().toByteArray(), ClientDTO.class));
            for (String topic : List.of("payroll-" + suffix, "invoice-" + suffix, "notification-" + suffix)) {
                assertNoMoreMessages(subscriptionAdmin, topic);
            }
            System.out.println("Both consumed: ActiveMQ payroll=" + jmsPayroll.getJMSCorrelationID()
                + " invoice=" + jmsInvoice.getJMSCorrelationID() + " notification=" + jmsNotification.getObject()
                + "; Pub/Sub payroll=" + payroll.getAttributesMap() + " invoice=" + invoice.getAttributesMap()
                + " notification=" + notification.getAttributesMap());
        } finally {
            connection.close();
            channel.shutdownNow();
        }
    }

    @Test
    public void bothRecordsEveryPubSubFailureOnceActiveMqHasTheMessage() throws Exception {
        String emulatorHost = System.getenv("PUBSUB_EMULATOR_HOST");
        String brokerUrl = System.getenv("IT_ACTIVEMQ_BROKER_URL");
        assumeTrue("PUBSUB_EMULATOR_HOST and IT_ACTIVEMQ_BROKER_URL must both be set",
            emulatorHost != null && !emulatorHost.isBlank() && brokerUrl != null && !brokerUrl.isBlank());
        refuseInheritedBrokerPassword();

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> properties = new java.util.HashMap<>(Map.of(
            "MESSAGING_PROVIDER", "both",
            "PUBSUB_PROJECT_ID", PROJECT,
            "PUBSUB_EMULATOR_HOST", emulatorHost,
            "PUBSUB_PAYROLL_TOPIC", "missing-payroll-" + suffix,
            "PUBSUB_INVOICE_TOPIC", "missing-invoice-" + suffix,
            "PUBSUB_NOTIFICATION_TOPIC", "missing-notification-" + suffix,
            "JMS_BROKER_URL", brokerUrl,
            "JMS_PAYROLL_QUEUE", "payroll-" + suffix,
            "JMS_INVOICE_QUEUE", "invoice-" + suffix,
            "JMS_NOTIFICATION_TOPIC", "notification-" + suffix));

        Logger failureLogger = (Logger) LoggerFactory.getLogger(DualPublishOutcomes.LOGGER_NAME);
        ListAppender<ILoggingEvent> recorded = new ListAppender<>();
        recorded.start();
        failureLogger.addAppender(recorded);
        ActiveMQConnectionFactory factory = BrokerConnectionFactory.create(brokerUrl, "", "");
        factory.setTrustedPackages(List.of("com.mycompany.entapp.snowman.infrastructure.messaging.dto", "java.util", "java.sql"));
        Connection connection = factory.createConnection();
        try {
            connection.start();
            Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            MessageConsumer notifications = session.createConsumer(session.createTopic("notification-" + suffix));
            try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
                MessagingHarness.sendOnce(context, 42, 9);
                context.getBean(NotificationPort.class).broadcastUpdates(client());
            }

            MessageConsumer payrollQueue = session.createConsumer(session.createQueue("payroll-" + suffix));
            MessageConsumer invoiceQueue = session.createConsumer(session.createQueue("invoice-" + suffix));
            assertEquals("EmployeeId-42", payrollQueue.receive(5000).getJMSCorrelationID());
            assertEquals("ClientID-9", invoiceQueue.receive(5000).getJMSCorrelationID());
            assertNotNull("JMS notification message", notifications.receive(5000));
            assertNull("one JMS payroll message", payrollQueue.receive(1000));
            assertNull("one JMS invoice message", invoiceQueue.receive(1000));
            assertNull("one JMS notification", notifications.receive(1000));

            assertEquals(List.of("payroll EmployeeId-42", "invoice ClientID-9", "notification ClientDTO"),
                recorded.list.stream().map(event -> {
                    assertEquals(Level.ERROR, event.getLevel());
                    assertTrue(event.getFormattedMessage().contains(DualPublishOutcomes.MESSAGE));
                    return event.getKeyValuePairs().get(0).value + " " + event.getKeyValuePairs().get(1).value;
                }).collect(java.util.stream.Collectors.toList()));
            System.out.println("Both with missing Pub/Sub topics: ActiveMQ delivered each message once; recorded "
                + recorded.list.size() + " unconfirmed Pub/Sub copies on " + DualPublishOutcomes.LOGGER_NAME);
        } finally {
            failureLogger.detachAppender(recorded);
            connection.close();
        }
    }

    private static PubsubMessage pullOne(SubscriptionAdminClient subscriptionAdmin, String topic) {
        String subscription = SubscriptionName.of(PROJECT, topic + "-sub").toString();
        for (int attempt = 0; attempt < 10; attempt++) {
            PullResponse response = subscriptionAdmin.pull(subscription, true, 10);
            if (response.getReceivedMessagesCount() > 0) {
                ReceivedMessage received = response.getReceivedMessages(0);
                subscriptionAdmin.acknowledge(subscription, List.of(received.getAckId()));
                assertEquals(1, response.getReceivedMessagesCount());
                return received.getMessage();
            }
        }
        throw new AssertionError("No message on " + subscription);
    }

    private static void assertNoMoreMessages(SubscriptionAdminClient subscriptionAdmin, String topic)
            throws InterruptedException {
        String subscription = SubscriptionName.of(PROJECT, topic + "-sub").toString();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        do {
            assertEquals("one Pub/Sub message per correlation ID on " + topic,
                0, subscriptionAdmin.pull(subscription, true, 10).getReceivedMessagesCount());
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);
    }

    private static EmployeeDTO employee() {
        return MessagingHarness.employee(42);
    }

    private static ClientDTO client() {
        return MessagingHarness.client(9);
    }
}
