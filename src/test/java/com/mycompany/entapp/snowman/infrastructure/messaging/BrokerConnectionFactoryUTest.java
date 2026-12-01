package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.transport.TransportFactory;
import org.apache.activemq.transport.tcp.SslTransportFactory;
import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BrokerConnectionFactoryUTest {

    @Test
    public void sslBrokerUrlSelectsTheActiveMqTlsTransport() throws Exception {
        String url = BrokerConnectionFactory.create("ssl://broker.example.test:61617", "user", "test").getBrokerURL();
        assertTrue(TransportFactory.findTransportFactory(URI.create(url)) instanceof SslTransportFactory);
    }

    @Test
    public void rejectsRemoteTcpWithCredentialsEvenInsideFailover() {
        for (String url : new String[]{"tcp://broker.example.test:61616",
            "failover:(ssl://primary.example.test:61617,tcp://backup.example.test:61616)",
            "failover:tcp://broker.example.test:61616"}) {
            assertThrows(IllegalArgumentException.class, () -> BrokerConnectionFactory.create(url, "user", ""));
            assertThrows(IllegalArgumentException.class, () -> BrokerConnectionFactory.create(url, "", "test"));
        }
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
