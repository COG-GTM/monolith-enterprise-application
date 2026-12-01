package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records a message ActiveMQ accepted but Pub/Sub did not confirm, on one dedicated logger at ERROR,
 * so a log-based metric can count every such failure in a rehearsal. The caller still succeeds, so a
 * retry cannot resend the JMS message; only a VirtualMachineError is rethrown, after it is recorded.
 */
public final class DualPublishFailures {

    public static final String LOGGER_NAME = "com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed";
    public static final String MESSAGE = "delivered to ActiveMQ but not confirmed by Pub/Sub";

    private static final Logger LOGGER = LoggerFactory.getLogger(LOGGER_NAME);

    private DualPublishFailures() {
    }

    static void record(String port, String correlationId, Throwable failure) {
        LOGGER.atError()
            .addKeyValue("port", port)
            .addKeyValue("correlationId", correlationId)
            .setCause(failure)
            .log("{} message {} was " + MESSAGE + " (a timed-out publish may still arrive)", port, correlationId);
        if (failure instanceof VirtualMachineError error) {
            throw error;
        }
    }
}
