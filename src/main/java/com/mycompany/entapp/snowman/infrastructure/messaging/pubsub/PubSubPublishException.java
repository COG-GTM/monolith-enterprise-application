package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

public class PubSubPublishException extends RuntimeException {
    public PubSubPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
