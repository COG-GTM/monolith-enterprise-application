package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.assertEquals;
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
            // a timeout, not a terminal failure, leaves the client retrying in the background for its 10s budget
            assertTrue("expected a timeout, got " + expected.getCause(), expected.getCause() instanceof TimeoutException);
        }
        long start = System.nanoTime();
        publisher.destroy();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue("destroy took " + elapsedMs + " ms", elapsedMs < 2_000);
    }

    @Test
    public void javaTimePayloadsSerializeAsIsoStrings() {
        String json = new String(PubSubTopicPublisher.toJson(Instant.parse("2026-12-01T05:00:00Z")), StandardCharsets.UTF_8);
        assertEquals("\"2026-12-01T05:00:00Z\"", json);
    }

    @Test
    public void grpcFrameHeadersStayUnloggedWhenLogLevelIsDebug() throws Exception {
        ch.qos.logback.classic.LoggerContext context = new ch.qos.logback.classic.LoggerContext();
        context.putProperty("LOG_LEVEL", "TRACE");
        ch.qos.logback.classic.joran.JoranConfigurator configurator = new ch.qos.logback.classic.joran.JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(getClass().getResource("/logback.xml"));
        org.junit.Assert.assertTrue(context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).isTraceEnabled());
        org.junit.Assert.assertFalse(context.getLogger(io.grpc.netty.shaded.io.grpc.netty.NettyClientHandler.class.getName()).isDebugEnabled());
        context.stop();
    }
}
