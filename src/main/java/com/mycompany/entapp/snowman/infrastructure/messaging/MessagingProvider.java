package com.mycompany.entapp.snowman.infrastructure.messaging;

import java.util.Locale;

public enum MessagingProvider {
    ACTIVEMQ("activemq"),
    PUBSUB("pubsub");

    public static final String PROPERTY = "MESSAGING_PROVIDER";
    public static final String ACTIVEMQ_PROFILE = "messaging-activemq";
    public static final String PUBSUB_PROFILE = "messaging-pubsub";

    private final String value;

    MessagingProvider(String value) {
        this.value = value;
    }

    public String profile() {
        return "messaging-" + value;
    }

    public static MessagingProvider resolve(String configured) {
        if (configured == null || configured.isBlank()) {
            return ACTIVEMQ;
        }
        String normalized = configured.trim().toLowerCase(Locale.ROOT);
        for (MessagingProvider provider : values()) {
            if (provider.value.equals(normalized)) {
                return provider;
            }
        }
        throw new IllegalArgumentException(PROPERTY + " must be 'activemq' or 'pubsub', got '" + configured + "'");
    }
}
