package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.transport.TransportFactory;
import org.apache.activemq.transport.tcp.SslTransportFactory;
import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertTrue;

public class BrokerConnectionFactoryUTest {

    @Test
    public void sslBrokerUrlSelectsTheActiveMqTlsTransport() throws Exception {
        String url = BrokerConnectionFactory.create("ssl://broker.example.test:61617", "", "").getBrokerURL();
        assertTrue(TransportFactory.findTransportFactory(URI.create(url)) instanceof SslTransportFactory);
    }
}
