package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.HashMap;
import java.util.Map;

final class MessagingContexts {

    private MessagingContexts() {
    }

    private static final Map<String, Object> DEFAULTS = Map.ofEntries(
        Map.entry("MESSAGING_PROVIDER", ""),
        Map.entry("JMS_BROKER_URL", "tcp://localhost:61616"),
        Map.entry("JMS_USERNAME", ""),
        Map.entry("JMS_PASSWORD", ""),
        Map.entry("JMS_PAYROLL_QUEUE", "payroll-system-queue"),
        Map.entry("JMS_INVOICE_QUEUE", "invoice-system-queue"),
        Map.entry("JMS_NOTIFICATION_TOPIC", "notification-topic"),
        Map.entry("PUBSUB_PROJECT_ID", ""),
        Map.entry("PUBSUB_EMULATOR_HOST", ""),
        Map.entry("PUBSUB_PAYROLL_TOPIC", "payroll-system"),
        Map.entry("PUBSUB_INVOICE_TOPIC", "invoice-system"),
        Map.entry("PUBSUB_NOTIFICATION_TOPIC", "notification"),
        Map.entry("PUBSUB_PUBLISH_TIMEOUT_MS", "5000"));

    static GenericXmlApplicationContext start(Map<String, Object> properties) {
        Map<String, Object> resolved = new HashMap<>(DEFAULTS);
        resolved.putAll(properties);
        GenericXmlApplicationContext context = new GenericXmlApplicationContext();
        context.getEnvironment().getPropertySources()
            .addFirst(new org.springframework.core.env.MapPropertySource("test", resolved));
        new MessagingProviderInitializer().initialize(context);
        context.load("classpath:messaging-wiring-context.xml");
        context.refresh();
        return context;
    }
}
