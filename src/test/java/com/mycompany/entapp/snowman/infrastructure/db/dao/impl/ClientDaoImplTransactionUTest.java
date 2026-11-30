package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.support.PersistenceAnnotationBeanPostProcessor;

import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ClientDaoImplTransactionUTest {

    private AnnotationConfigApplicationContext context;
    private ClientDao clientDao;
    private JdbcTemplate jdbcTemplate;

    @Configuration
    @ImportResource("classpath:META-INF/application-context-db.xml")
    static class TestDbConfig {

        @Bean
        static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
            PropertySourcesPlaceholderConfigurer configurer = new PropertySourcesPlaceholderConfigurer();
            Properties props = new Properties();
            props.setProperty("jdbc.driverClassName", "org.h2.Driver");
            props.setProperty("jdbc.url", "jdbc:h2:mem:snowman_tx_test;MODE=MySQL;DB_CLOSE_DELAY=-1");
            props.setProperty("jdbc.username", "sa");
            props.setProperty("jdbc.password", "");
            props.setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
            props.setProperty("hibernate.hbm2ddl.auto", "create-drop");
            configurer.setProperties(props);
            return configurer;
        }

        @Bean
        static PersistenceAnnotationBeanPostProcessor persistenceAnnotationBeanPostProcessor() {
            return new PersistenceAnnotationBeanPostProcessor();
        }

        @Bean
        ClientDao clientDao() {
            return new ClientDaoImpl();
        }
    }

    @Before
    public void setUp() {
        context = new AnnotationConfigApplicationContext(TestDbConfig.class);
        clientDao = context.getBean(ClientDao.class);
        jdbcTemplate = context.getBean(JdbcTemplate.class);
    }

    @After
    public void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    public void testSaveAndRemoveClientCommitsTransaction() {
        Client client = new Client();
        client.setClientName("Acme Corp");

        clientDao.saveClient(client);
        assertTrue("Expected IDENTITY-generated client ID > 0", client.getId() > 0);

        // Verify via independent JdbcTemplate query that the JPA write committed to the DB
        String committedName = jdbcTemplate.queryForObject(
            "SELECT client_name FROM client WHERE id = ?",
            String.class,
            client.getId()
        );
        assertEquals("Acme Corp", committedName);

        Client loaded = clientDao.getClient(client.getId());
        assertNotNull(loaded);
        assertEquals("Acme Corp", loaded.getClientName());

        clientDao.removeClient(client.getId());
        Integer remaining = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM client WHERE id = ?",
            Integer.class,
            client.getId()
        );
        assertEquals(Integer.valueOf(0), remaining);
    }
}
