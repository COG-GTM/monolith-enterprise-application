package com.mycompany.entapp.snowman.infrastructure.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.management.CloudLoggingJsonEncoder;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.broker.BrokerService;
import org.apache.activemq.transport.TransportFactory;
import org.apache.activemq.transport.failover.FailoverTransport;
import org.apache.activemq.transport.tcp.SslTransportFactory;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BrokerConnectionFactoryUTest {

    @Test
    public void readsTheBrokerPasswordWithoutExpandingPlaceholders() {
        String password = "fixture-${x}";
        try (var context = new GenericXmlApplicationContext()) {
            context.getEnvironment().getPropertySources().replace("systemEnvironment",
                new MapPropertySource("systemEnvironment", Map.of("JMS_PASSWORD", password)));
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("brokerFixture", Map.of(
                "jms.brokerUrl", "tcp://127.0.0.1:61616", "jms.username", "fixture",
                "jms.invoiceQueue", "fixture.invoice", "jms.payrollQueue", "fixture.payroll",
                "jms.notificationTopic", "fixture.notification", "x", "expanded")));
            var properties = new PropertySourcesPlaceholderConfigurer();
            properties.setEnvironment(context.getEnvironment());
            context.addBeanFactoryPostProcessor(properties);
            context.load("classpath:META-INF/application-context-messaging.xml");
            context.refresh();

            assertEquals(password, context.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class).getPassword());
        }
    }

    @Test
    public void trustsOnlyProjectGraphPackagesForObjectMessages() {
        var factory = BrokerConnectionFactory.create("tcp://127.0.0.1:61616", "", "");
        assertFalse(factory.isTrustAllPackages());
        assertEquals(List.of(ProjectDTO.class.getPackageName(), "java.util", "java.sql"), factory.getTrustedPackages());
    }

    @Test(timeout = 20000)
    public void deliversTransportEventsAndNativeRetryWarningWhenBrokerStopsAndRestarts() throws Exception {
        var encoder = new CloudLoggingJsonEncoder();
        encoder.setWithFormattedMessage(true);
        var interrupted = new CompletableFuture<byte[]>();
        var resumed = new CompletableFuture<byte[]>();
        var retry = new CompletableFuture<byte[]>();
        var factoryLogger = (Logger) LoggerFactory.getLogger(BrokerConnectionFactory.class);
        var failoverLogger = (Logger) LoggerFactory.getLogger(FailoverTransport.class);
        var originalFactoryLevel = factoryLogger.getLevel();
        var originalFailoverLevel = failoverLogger.getLevel();
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                String message = event.getFormattedMessage();
                if ("activemq_transport_interrupted".equals(message)) {
                    interrupted.complete(encoder.encode(event));
                } else if ("activemq_transport_resumed".equals(message) && interrupted.isDone()) {
                    resumed.complete(encoder.encode(event));
                } else if (message.contains("continuing to retry.")) {
                    retry.complete(encoder.encode(event));
                }
            }
        };

        var broker = testBroker("before-interruption");
        var replacement = testBroker("after-interruption");
        try {
            factoryLogger.setLevel(Level.INFO);
            failoverLogger.setLevel(Level.WARN);
            var connector = broker.addConnector("tcp://127.0.0.1:0");
            broker.start();
            String endpoint = connector.getPublishableConnectString();
            var factory = BrokerConnectionFactory.create("failover:(" + endpoint
                + ")?initialReconnectDelay=50&maxReconnectDelay=100&warnAfterReconnectAttempts=1",
                "example-user", "example-pass");
            factory.setConnectResponseTimeout(3000);
            factory.setCloseTimeout(1000);
            try (var connection = factory.createConnection()) {
                connection.start();
                appender.start();
                factoryLogger.addAppender(appender);
                failoverLogger.addAppender(appender);
                broker.stop();
                broker.waitUntilStopped();

                assertTransportEvent(interrupted, "activemq_transport_interrupted", "WARNING");
                var json = new ObjectMapper().readTree(retry.get(5, TimeUnit.SECONDS));
                assertEquals("org.apache.activemq.transport.failover.FailoverTransport", json.path("loggerName").asText());
                assertTrue(json.path("formattedMessage").asText().contains("continuing to retry."));
                assertEquals("WARNING", json.path("severity").asText());

                replacement.addConnector(endpoint);
                replacement.start();
                assertTransportEvent(resumed, "activemq_transport_resumed", "INFO");
            }
        } finally {
            factoryLogger.setLevel(originalFactoryLevel);
            failoverLogger.setLevel(originalFailoverLevel);
            factoryLogger.detachAppender(appender);
            failoverLogger.detachAppender(appender);
            appender.stop();
            try {
                replacement.stop();
            } finally {
                broker.stop();
            }
        }
    }

    private static BrokerService testBroker(String name) {
        var broker = new BrokerService();
        broker.setBrokerName(name);
        broker.setPersistent(false);
        broker.setUseJmx(false);
        broker.setUseShutdownHook(false);
        return broker;
    }

    private static void assertTransportEvent(CompletableFuture<byte[]> event, String message, String severity)
            throws Exception {
        JsonNode json = new ObjectMapper().readTree(event.get(5, TimeUnit.SECONDS));
        assertEquals(BrokerConnectionFactory.class.getName(), json.path("loggerName").asText());
        assertEquals(message, json.path("formattedMessage").asText());
        assertEquals(severity, json.path("severity").asText());
        assertFalse(json.toString().contains("example-pass"));
        assertFalse(json.toString().contains("example-user"));
        assertFalse(json.path("formattedMessage").asText().contains("tcp://"));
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
    public void rejectsCredentialsInBrokerUrlsEvenWithoutSeparateCredentials() {
        for (String url : new String[]{
            "tcp://broker.example.test:61616?jms.userName=example-user",
            "tcp://broker.example.test:61616?%6ams.password=example-pass",
            "ssl://example-user:example-pass@broker.example.test:61617",
            "tcp://example-user@localhost:61616",
            "failover:(ssl://broker.example.test:61617)?jms.password=example-pass",
            "failover:(ssl://broker.example.test:61617?jms.userName=example-user)",
            "failover:(ssl://primary.example.test:61617,tcp://example-user:example-pass@backup.example.test:61616)",
            "failover:tcp://example-user:example-pass@backup.example.test:61616"}) {
            var failure = assertThrows(IllegalArgumentException.class,
                () -> BrokerConnectionFactory.create(url, "", ""));
            assertEquals("Do not put credentials in JMS_BROKER_URL; use JMS_USERNAME and JMS_PASSWORD",
                failure.getMessage());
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
