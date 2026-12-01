package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.transport.TransportFactory;
import org.apache.activemq.transport.failover.FailoverTransport;
import org.apache.activemq.transport.tcp.SslTransportFactory;
import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BrokerConnectionFactoryUTest {

    @Test
    public void sslBrokerUrlSelectsTheActiveMqTlsTransport() throws Exception {
        String url = BrokerConnectionFactory.create("ssl://broker.example.test:61617", "user", "test").getBrokerURL();
        assertTrue(TransportFactory.findTransportFactory(URI.create(url)) instanceof SslTransportFactory);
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
        String httpsUrl = "https://broker.example.test:61617";
        assertEquals(httpsUrl, BrokerConnectionFactory.create(httpsUrl, "user", "test").getBrokerURL());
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
