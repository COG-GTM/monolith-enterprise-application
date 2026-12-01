package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records each dual publish after ActiveMQ accepted the message: unconfirmed Pub/Sub copies on one
 * dedicated logger at ERROR, confirmed ones on another at INFO, so log-based metrics can show a
 * rehearsal attempted Pub/Sub and count every failure. After a failure the caller still succeeds, so a
 * retry cannot resend the JMS message; only a VirtualMachineError is rethrown, after it is recorded.
 */
public final class DualPublishOutcomes {

    public static final String LOGGER_NAME = "com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed";
    public static final String MESSAGE = "delivered to ActiveMQ but not confirmed by Pub/Sub";

    public static final String CONFIRMED_LOGGER_NAME = "com.mycompany.entapp.snowman.messaging.DualPublishConfirmed";
    public static final String CONFIRMED_MESSAGE = "delivered to ActiveMQ and confirmed by Pub/Sub";

    private static final Logger LOGGER = LoggerFactory.getLogger(LOGGER_NAME);
    private static final Logger CONFIRMED_LOGGER = LoggerFactory.getLogger(CONFIRMED_LOGGER_NAME);

    private DualPublishOutcomes() {
    }

    static void record(String port, String correlationId, Throwable failure) {
        LOGGER.atError()
            .addKeyValue("port", port)
            .addKeyValue("correlationId", correlationId)
            .setCause(failure)
            .log("{} message {} was " + MESSAGE + " (a timed-out publish may still arrive)", port, correlationId);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof VirtualMachineError error) {
                throw error;
            }
        }
    }

    static void confirmed(String port, String correlationId) {
        CONFIRMED_LOGGER.atInfo()
            .addKeyValue("port", port)
            .addKeyValue("correlationId", correlationId)
            .log("{} message {} was " + CONFIRMED_MESSAGE, port, correlationId);
    }
}
