package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PubSubTopicPublisherUTest {

    @Test
    public void shutdownStaysBoundedWhileATimedOutPublishIsStillRetrying() throws Exception {
        PubSubTopicPublisher publisher = new PubSubTopicPublisher("p", "t", "127.0.0.1:1", 200);
        try {
            publisher.publish(Map.of("id", 1), Map.of());
            fail("publish to a closed port should time out");
        } catch (PubSubPublishException expected) {
            // the client keeps retrying in the background for its 10s budget
        }
        long start = System.nanoTime();
        publisher.destroy();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue("destroy took " + elapsedMs + " ms", elapsedMs < 2_000);
    }
}
