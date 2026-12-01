package com.mycompany.entapp.snowman.infrastructure.messaging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.management.CloudLoggingJsonEncoder;
import org.apache.activemq.transport.DefaultTransportListener;
import org.apache.activemq.transport.TransportFactory;
import org.apache.activemq.transport.failover.FailoverTransport;
import org.apache.activemq.transport.tcp.SslTransportFactory;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BrokerConnectionFactoryUTest {

    @Test
    public void nativeFailoverRetryWarningMatchesTheTerraformFilter() throws Exception {
        var encoder = new CloudLoggingJsonEncoder();
        encoder.setWithFormattedMessage(true);
        var encoded = new CompletableFuture<byte[]>();
        var logger = (Logger) LoggerFactory.getLogger(FailoverTransport.class);
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getFormattedMessage().contains("continuing to retry.")) {
                    encoded.complete(encoder.encode(event));
                }
            }
        };
        appender.start();
        logger.addAppender(appender);
        try (SocketChannel reserved = SocketChannel.open()) {
            reserved.bind(new InetSocketAddress("127.0.0.1", 0));
            int port = ((InetSocketAddress) reserved.getLocalAddress()).getPort();
            var transport = TransportFactory.connect(URI.create("failover:(tcp://127.0.0.1:" + port
                + ")?startupMaxReconnectAttempts=2&initialReconnectDelay=10&warnAfterReconnectAttempts=1"));
            try {
                transport.setTransportListener(new DefaultTransportListener());
                transport.start();
                var json = new ObjectMapper().readTree(encoded.get(5, TimeUnit.SECONDS));
                assertEquals("org.apache.activemq.transport.failover.FailoverTransport", json.path("loggerName").asText());
                assertTrue(json.path("formattedMessage").asText().contains("continuing to retry."));
                assertEquals("WARNING", json.path("severity").asText());
            } finally {
                transport.stop();
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    public void emitsOneCredentialFreeJsonEventPerTransportTransition() throws Exception {
        var factory = BrokerConnectionFactory.create("tcp://localhost:61616", "example-user", "example-pass");
        var logger = (Logger) LoggerFactory.getLogger(BrokerConnectionFactory.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            factory.getTransportListener().transportInterupted();
            factory.getTransportListener().transportResumed();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        var encoder = new CloudLoggingJsonEncoder();
        encoder.setWithFormattedMessage(true);
        var mapper = new ObjectMapper();
        assertEquals(List.of("activemq_transport_interrupted", "activemq_transport_resumed"),
            appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        for (int i = 0; i < appender.list.size(); i++) {
            var json = mapper.readTree(encoder.encode(appender.list.get(i)));
            assertEquals(BrokerConnectionFactory.class.getName(), json.path("loggerName").asText());
            assertEquals(appender.list.get(i).getFormattedMessage(), json.path("formattedMessage").asText());
            assertEquals(i == 0 ? "WARNING" : "INFO", json.path("severity").asText());
            assertFalse(json.toString().contains("example-pass"));
            assertFalse(json.toString().contains("example-user"));
            assertFalse(json.toString().contains("tcp://"));
        }
    }

    @Test
    public void sslBrokerUrlSelectsTheActiveMqTlsTransport() throws Exception {
        String url = BrokerConnectionFactory.create("ssl://broker.example.test:61617", "user", "test").getBrokerURL();
        assertTrue(TransportFactory.findTransportFactory(URI.create(url)) instanceof SslTransportFactory);
    }

    @Test
    public void acceptsCredentialedFailoverWithoutQueryOptions() throws Exception {
        String url = BrokerConnectionFactory.create("failover:(ssl://a:61617)", "user", "test").getBrokerURL();
        var failover = org.apache.activemq.util.URISupport.parseComposite(URI.create(url));
        assertEquals(List.of(URI.create("ssl://a:61617")), List.of(failover.getComponents()));
        assertEquals("false", failover.getParameters().get("updateURIsSupported"));
        assertEquals("false", failover.getParameters().get("reconnectSupported"));
    }

    @Test
    public void rejectsRemotePlaintextWithCredentialsEvenInsideFailover() {
        for (String url : new String[]{"tcp://broker.example.test:61616",
            "nio://broker.example.test:61616", "http://broker.example.test:61616",
            "discovery://localhost:61616",
            "failover:(ssl://primary.example.test:61617,tcp://backup.example.test:61616)",
            "failover:(ssl://primary.example.test:61617,nio://backup.example.test:61616)",
            "failover:tcp://broker.example.test:61616"}) {
            assertThrows(IllegalArgumentException.class, () -> BrokerConnectionFactory.create(url, "user", ""));
            assertThrows(IllegalArgumentException.class, () -> BrokerConnectionFactory.create(url, "", "test"));
        }
    }

    @Test
    public void disablesDynamicEndpointUpdatesAndReconnectCommandsForCredentialedFailover() throws Exception {
        String url = BrokerConnectionFactory.create(
            "failover:(ssl://primary.example.test:61617,ssl://backup.example.test:61617)"
                + "?updateURIsSupported=true&reconnectSupported=true", "user", "test").getBrokerURL();
        var transport = TransportFactory.connect(URI.create(url));
        try {
            var failover = transport.narrow(FailoverTransport.class);
            assertFalse(failover.isUpdateURIsSupported());
            assertFalse(failover.isReconnectSupported());
        } finally {
            transport.stop();
        }
        assertThrows(IllegalArgumentException.class, () -> BrokerConnectionFactory.create(
            "failover:(ssl://primary.example.test:61617)?updateURIsURL=file:/broker-list", "user", "test"));
    }

    @Test
    public void rejectsUnpackagedHttpsTransportForRemoteCredentialedBrokers() {
        assertThrows(IllegalArgumentException.class, () ->
            BrokerConnectionFactory.create("https://broker.example.test:61617", "user", "test"));
        assertThrows(IllegalArgumentException.class, () ->
            BrokerConnectionFactory.create("failover:(https://broker.example.test:61617)", "user", "test"));
    }

    @Test
    public void permitsLoopbackTcpWithCredentialsAndRemoteTcpWithoutCredentials() {
        for (String host : new String[]{"localhost", "127.1.2.3", "[::1]"}) {
            String url = "tcp://" + host + ":61616";
            assertEquals(url, BrokerConnectionFactory.create(url, "user", "test").getBrokerURL());
        }
        String url = "tcp://broker.example.test:61616";
        assertEquals(url, BrokerConnectionFactory.create(url, "", "").getBrokerURL());
    }
}
