package com.mycompany.entapp.snowman.infrastructure.messaging;

import java.util.List;
import java.util.Locale;

public enum MessagingProvider {
    ACTIVEMQ("activemq"),
    PUBSUB("pubsub"),
    BOTH("both");

    public static final String PROPERTY = "MESSAGING_PROVIDER";
    public static final String ACTIVEMQ_PROFILE = "messaging-activemq";
    public static final String PUBSUB_PROFILE = "messaging-pubsub";
    public static final String BOTH_PROFILE = "messaging-both";

    private final String value;

    MessagingProvider(String value) {
        this.value = value;
    }

    /** BOTH activates both transports' adapters plus the dual-publish adapters that front them. */
    public List<String> profiles() {
        return this == BOTH
            ? List.of(ACTIVEMQ_PROFILE, PUBSUB_PROFILE, BOTH_PROFILE)
            : List.of("messaging-" + value);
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
        throw new IllegalArgumentException(PROPERTY + " must be 'activemq', 'pubsub' or 'both', got '" + configured + "'");
    }
}
