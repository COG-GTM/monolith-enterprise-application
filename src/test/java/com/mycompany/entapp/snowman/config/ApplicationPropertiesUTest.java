/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.config;

import org.junit.Before;
import org.junit.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.support.ResourcePropertySource;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ApplicationPropertiesUTest {

    private final Map<String, Object> environment = new HashMap<>();

    private PropertySourcesPropertyResolver resolver;

    @Before
    public void setUp() throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new MapPropertySource("environment", environment));
        sources.addLast(new ResourcePropertySource("classpath:application.properties"));
        resolver = new PropertySourcesPropertyResolver(sources);
    }

    @Test
    public void testDefaults_shouldUseTlsForDatabaseAndBroker() {
        assertTrue(resolver.getProperty("jdbc.url").contains("sslMode=REQUIRED"));
        assertEquals("REQUIRED", resolver.getProperty("jdbc.sslMode"));
        assertTrue(resolver.getProperty("jms.brokerUrl").startsWith("ssl://"));
        assertEquals("false", resolver.getProperty("hibernate.show_sql"));
    }

    @Test
    public void testCredentials_shouldComeFromEnvironment() {
        environment.put("SNOWMAN_DB_USERNAME", "db-user");
        environment.put("SNOWMAN_DB_PASSWORD", "db-secret");
        environment.put("SNOWMAN_JMS_USERNAME", "jms-user");
        environment.put("SNOWMAN_JMS_PASSWORD", "jms-secret");

        assertEquals("db-user", resolver.getProperty("jdbc.username"));
        assertEquals("db-secret", resolver.getProperty("jdbc.password"));
        assertEquals("jms-user", resolver.getProperty("jms.username"));
        assertEquals("jms-secret", resolver.getProperty("jms.password"));
    }

    @Test
    public void testConnectionSettings_shouldBeOverridableFromEnvironment() {
        environment.put("SNOWMAN_DB_URL", "jdbc:mysql://dbhost:3306/snowman?sslMode=VERIFY_IDENTITY");
        environment.put("SNOWMAN_DB_SSL_MODE", "VERIFY_IDENTITY");
        environment.put("SNOWMAN_JMS_BROKER_URL", "ssl://brokerhost:61617");

        assertEquals("jdbc:mysql://dbhost:3306/snowman?sslMode=VERIFY_IDENTITY", resolver.getProperty("jdbc.url"));
        assertEquals("VERIFY_IDENTITY", resolver.getProperty("jdbc.sslMode"));
        assertEquals("ssl://brokerhost:61617", resolver.getProperty("jms.brokerUrl"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testDbPassword_shouldFailWhenNotProvided() {
        resolver.getProperty("jdbc.password");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testJmsPassword_shouldFailWhenNotProvided() {
        resolver.getProperty("jms.password");
    }
}
