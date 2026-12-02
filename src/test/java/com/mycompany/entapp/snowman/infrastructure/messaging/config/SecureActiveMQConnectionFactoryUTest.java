/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.config;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SecureActiveMQConnectionFactoryUTest {

    @Test
    public void acceptsAuthenticatedTlsBroker() {
        newFactory("ssl://broker.internal:61617", "snowman", "s3cret").afterPropertiesSet();
        newFactory("nio+ssl://broker.internal:61617", "snowman", "s3cret").afterPropertiesSet();
        newFactory("auto+ssl://broker.internal:61617", "snowman", "s3cret").afterPropertiesSet();
        newFactory("failover:(ssl://a:61617,ssl://b:61617)?randomize=false&updateURIsSupported=false", "snowman", "s3cret").afterPropertiesSet();
        newFactory("failover:ssl://a:61617?updateURIsSupported=false", "snowman", "s3cret").afterPropertiesSet();
    }

    @Test
    public void rejectsPlaintextTransports() {
        for (String url : new String[]{
                "tcp://localhost:61616",
                "TCP://localhost:61616",
                "nio://localhost:61616",
                "auto://localhost:61616",
                "ws://localhost:61614",
                "amqp://localhost:5672",
                "vm://localhost",
                "failover:(ssl://a:61617,tcp://b:61616)",
                "failover:tcp://b:61616",
                "failover:()",
                "failover:(ssl://a:61617",
                "localhost:61616",
                ""}) {
            assertRejected(newFactory(url, "snowman", "s3cret"), "TLS transport");
        }
    }

    @Test
    public void rejectsFailoverThatAcceptsBrokerAdvertisedUris() {
        for (String url : new String[]{
                "failover:(ssl://a:61617,ssl://b:61617)",
                "failover:(ssl://a:61617)?randomize=false",
                "failover:(ssl://a:61617)?updateURIsSupported=true",
                "failover:ssl://a:61617"}) {
            assertRejected(newFactory(url, "snowman", "s3cret"), "updateURIsSupported=false");
        }
    }

    @Test
    public void rejectsAnonymousConnections() {
        assertRejected(newFactory("ssl://broker:61617", null, null), "credentials");
        assertRejected(newFactory("ssl://broker:61617", "", ""), "credentials");
        assertRejected(newFactory("ssl://broker:61617", "snowman", " "), "credentials");
        assertRejected(newFactory("ssl://broker:61617", " ", "s3cret"), "credentials");
    }

    @Test
    public void errorMessageMasksUserInfoInBrokerUrl() {
        try {
            newFactory("tcp://user:pw@broker:61616", "snowman", "s3cret").afterPropertiesSet();
            fail("expected rejection");
        } catch (IllegalStateException e) {
            assertFalse(e.getMessage().contains("pw"));
        }
    }

    @Test
    public void blankStoreSettingsFallBackToJvmDefaults() throws Exception {
        SecureActiveMQConnectionFactory factory = newFactory("ssl://broker:61617", "snowman", "s3cret");
        factory.setTrustStore("");
        factory.setTrustStorePassword(" ");
        factory.setKeyStore("");
        factory.setKeyStorePassword("");

        assertNull(factory.getTrustStore());
        assertNull(factory.getTrustStorePassword());
        assertNull(factory.getKeyStore());
        assertNull(factory.getKeyStorePassword());

        factory.setTrustStore("file:/etc/snowman/truststore.jks");
        assertEquals("file:/etc/snowman/truststore.jks", factory.getTrustStore());
    }

    private static SecureActiveMQConnectionFactory newFactory(String url, String user, String password) {
        SecureActiveMQConnectionFactory factory = new SecureActiveMQConnectionFactory(url);
        factory.setUserName(user);
        factory.setPassword(password);
        return factory;
    }

    private static void assertRejected(SecureActiveMQConnectionFactory factory, String expected) {
        try {
            factory.afterPropertiesSet();
            fail("expected rejection of " + factory.getBrokerURL());
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(expected));
        }
    }
}
