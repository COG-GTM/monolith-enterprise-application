/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.config;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.security.KeyStore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SecureActiveMQConnectionFactoryUTest {

    @Test
    public void acceptsAuthenticatedTlsBroker() {
        newFactory("ssl://broker.internal:61617", "snowman", "s3cret").afterPropertiesSet();
        newFactory("ssl://broker.internal:61617?socket.enabledProtocols=TLSv1.2", "snowman", "s3cret").afterPropertiesSet();
    }

    @Test
    public void rejectsNonTlsAndCompositeTransports() {
        for (String url : new String[]{
                "tcp://localhost:61616",
                "SSL://localhost:61617",
                "nio://localhost:61616",
                "nio+ssl://localhost:61617",
                "auto+ssl://localhost:61617",
                "ws://localhost:61614",
                "amqp://localhost:5672",
                "vm://localhost",
                "failover:(ssl://a:61617,ssl://b:61617)",
                "static:(ssl://a:61617)",
                "localhost:61616",
                "",
                null}) {
            try {
                new SecureActiveMQConnectionFactory(url);
                fail("expected rejection of " + url);
            } catch (IllegalStateException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("ssl:// transport"));
            }
        }
    }

    @Test(expected = IllegalStateException.class)
    public void rejectsSwitchingToPlaintextAfterConstruction() {
        newFactory("ssl://broker:61617", "snowman", "s3cret").setBrokerURL("tcp://broker:61616");
    }

    @Test
    public void errorMessageDoesNotEchoBrokerUrl() {
        for (String url : new String[]{"tcp://user:pw@broker:61616?jms.password=topsecret", "not a uri %% topsecret"}) {
            try {
                new SecureActiveMQConnectionFactory(url);
                fail("expected rejection");
            } catch (IllegalStateException e) {
                assertFalse(e.getMessage(), e.getMessage().contains("topsecret") || e.getMessage().contains("pw@"));
            }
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
        assertNull(factory.createTrustManager());
        assertNull(factory.createKeyManager());

        factory.setTrustStore("file:/etc/snowman/truststore.jks");
        assertEquals("file:/etc/snowman/truststore.jks", factory.getTrustStore());
    }

    @Test
    public void truststoreWithoutPasswordIsStillLoaded() throws Exception {
        File file = File.createTempFile("snowman-truststore", ".jks");
        file.deleteOnExit();
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        try (FileOutputStream out = new FileOutputStream(file)) {
            store.store(out, "store-integrity".toCharArray());
        }
        SecureActiveMQConnectionFactory factory = newFactory("ssl://broker:61617", "snowman", "s3cret");
        factory.setTrustStore(file.getAbsolutePath());
        factory.setTrustStorePassword("");
        factory.afterPropertiesSet();

        assertTrue(factory.createTrustManager().length > 0);
    }

    @Test(expected = IllegalStateException.class)
    public void keystoreRequiresPassword() throws Exception {
        SecureActiveMQConnectionFactory factory = newFactory("ssl://broker:61617", "snowman", "s3cret");
        factory.setKeyStore("/etc/snowman/client.jks");
        factory.setKeyStorePassword("");
        factory.afterPropertiesSet();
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
