package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.DateSerializer;
import org.junit.Test;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assume.assumeTrue;

/**
 * Send-only harness for the migration consumer checks: sends one payroll and one invoice test
 * message to the configured broker (and Pub/Sub with MESSAGING_PROVIDER=both) and prints their
 * correlation IDs and expected fixtures. It never consumes, so the real payroll and invoice consumers
 * receive them; the check passes only when each consumer confirms it consumed its message with that
 * correlation ID and its deserialized body matches every field of the fixture.
 * Runs only when HARNESS_JMS_BROKER_URL is set and -Dharness.send=true is passed, so an ordinary build
 * never resends to live queues.
 */
public class MessagingHarnessITest {

    private static final List<String> PASS_THROUGH = List.of(
        "MESSAGING_PROVIDER", "JMS_PAYROLL_QUEUE", "JMS_INVOICE_QUEUE",
        "PUBSUB_PROJECT_ID", "PUBSUB_EMULATOR_HOST", "PUBSUB_PAYROLL_TOPIC", "PUBSUB_INVOICE_TOPIC",
        "PUBSUB_NOTIFICATION_TOPIC", "PUBSUB_PUBLISH_TIMEOUT_MS");

    private static final ObjectMapper FIXTURE_JSON = new ObjectMapper()
        .registerModule(new SimpleModule().addSerializer(java.sql.Date.class, new DateSerializer()))
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    public void sendsOneTestMessagePerAdapterForConsumersToConfirm() throws Exception {
        assumeTrue("pass -Dharness.send=true to send the harness messages", Boolean.getBoolean("harness.send"));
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
            if (value != null) {
                properties.put(name, value);
            }
        }
        for (Map.Entry<String, String> credential : Map.of(
                "HARNESS_JMS_USERNAME", "JMS_USERNAME", "HARNESS_JMS_PASSWORD", "JMS_PASSWORD").entrySet()) {
            String value = System.getenv(credential.getKey());
            if (value != null) {
                properties.put(credential.getValue(), value);
            }
        }
        String gcpProject = System.getenv("GOOGLE_CLOUD_PROJECT");
        if (!properties.containsKey("PUBSUB_PROJECT_ID") && gcpProject != null) {
            properties.put("PUBSUB_PROJECT_ID", gcpProject);
        }
        try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
            System.out.println("Pub/Sub target: " + pubSubTarget(context));
            System.out.println("Each message below is sent once; not yet a pass. Each consumer must consume its"
                + " message, match the JMSCorrelationID, deserialize the ObjectMessage body and match every field"
                + " of its fixture, nested projects included. A line is printed only after its send succeeds;"
                + " if this run fails, rerun with a new employee ID and a new client ID, since every run sends both"
                + " fixtures and a run stopped mid-send may already have delivered an unprinted one.");
            String payroll = MessagingHarness.sendPayroll(context, employeeId);
            System.out.println("Payroll sent: JMSCorrelationID=" + payroll + ", pristine=true, EmployeeDTO="
                + FIXTURE_JSON.writeValueAsString(MessagingHarness.employee(employeeId)));
            String invoice = MessagingHarness.sendInvoice(context, clientId);
            System.out.println("Invoice sent: JMSCorrelationID=" + invoice + ", ClientDTO="
                + FIXTURE_JSON.writeValueAsString(MessagingHarness.client(clientId)));
        }
    }

    private static String pubSubTarget(GenericXmlApplicationContext context) {
        if (MessagingProvider.resolve(System.getenv("MESSAGING_PROVIDER")) != MessagingProvider.BOTH) {
            return "none (JMS only)";
        }
        String emulatorHost = context.getBeanFactory().resolveEmbeddedValue("${pubsub.emulatorHost}");
        String target = emulatorHost != null && !emulatorHost.isBlank()
            ? "emulator " + emulatorHost
            : "Google Cloud project " + context.getBeanFactory().resolveEmbeddedValue("${pubsub.projectId}");
        return target + ", payroll topic " + context.getBeanFactory().resolveEmbeddedValue("${pubsub.payrollTopic}")
            + ", invoice topic " + context.getBeanFactory().resolveEmbeddedValue("${pubsub.invoiceTopic}");
    }

    private static int requiredId(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required: use a disposable ID agreed with the consumer owners");
        }
        return Integer.parseInt(value.trim());
    }
}
