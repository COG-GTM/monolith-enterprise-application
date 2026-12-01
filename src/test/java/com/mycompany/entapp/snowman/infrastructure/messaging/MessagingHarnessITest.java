package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.junit.Test;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assume.assumeTrue;

/**
 * Send-only harness for the migration consumer checks: sends one payroll and one invoice test
 * message to the configured broker (and Pub/Sub with MESSAGING_PROVIDER=both) and prints their
 * correlation IDs. It never consumes, so the real payroll and invoice consumers receive them; the
 * check passes only when each consumer confirms it consumed its correlation ID.
 * Runs only when HARNESS_JMS_BROKER_URL is set.
 */
public class MessagingHarnessITest {

    private static final List<String> PASS_THROUGH = List.of(
        "MESSAGING_PROVIDER", "JMS_USERNAME", "JMS_PASSWORD",
        "JMS_PAYROLL_QUEUE", "JMS_INVOICE_QUEUE",
        "PUBSUB_PROJECT_ID", "PUBSUB_EMULATOR_HOST", "PUBSUB_PAYROLL_TOPIC", "PUBSUB_INVOICE_TOPIC", "PUBSUB_PUBLISH_TIMEOUT_MS");

    @Test
    public void sendsOneTestMessagePerAdapterForConsumersToConfirm() {
        String brokerUrl = System.getenv("HARNESS_JMS_BROKER_URL");
        assumeTrue("HARNESS_JMS_BROKER_URL not set", brokerUrl != null && !brokerUrl.isBlank());
        int employeeId = requiredId("HARNESS_EMPLOYEE_ID");
        int clientId = requiredId("HARNESS_CLIENT_ID");
        if (MessagingProvider.resolve(System.getenv("MESSAGING_PROVIDER")) == MessagingProvider.PUBSUB) {
            throw new IllegalStateException("The DC consumer check needs JMS delivery: use MESSAGING_PROVIDER=activemq or both");
        }

        Map<String, Object> properties = new HashMap<>();
        properties.put("JMS_BROKER_URL", brokerUrl);
        for (String name : PASS_THROUGH) {
            String value = System.getenv(name);
            if (value != null && !value.isBlank()) {
                properties.put(name, value);
            }
        }
        String gcpProject = System.getenv("GOOGLE_CLOUD_PROJECT");
        if (!properties.containsKey("PUBSUB_PROJECT_ID") && gcpProject != null && !gcpProject.isBlank()) {
            properties.put("PUBSUB_PROJECT_ID", gcpProject);
        }
        try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
            List<String> sent = MessagingHarness.sendOnce(context, employeeId, clientId);
            System.out.println("Sent once; not yet a pass. Payroll must confirm it consumed JMSCorrelationID="
                + sent.get(0) + " and invoice JMSCorrelationID=" + sent.get(1));
        }
    }

    private static int requiredId(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required: use a disposable ID agreed with the consumer owners");
        }
        return Integer.parseInt(value.trim());
    }
}
