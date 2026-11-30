package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.repository.impl.ClientRepositoryImpl;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.support.PersistenceAnnotationBeanPostProcessor;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestTemplate;

import java.util.Date;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

public class ClientDaoImplTransactionUTest {

    private AnnotationConfigApplicationContext context;
    private ClientDao clientDao;
    private ProjectDao projectDao;
    private ClientService clientService;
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

        @Bean
        ProjectDao projectDao() {
            return new ProjectDaoImpl();
        }

        @Bean
        ClientRepository clientRepository() {
            return new ClientRepositoryImpl();
        }

        @Bean
        RestTemplate restTemplate() {
            return new RestTemplate();
        }

        @Bean
        ClientService clientService() {
            return new ClientServiceImpl();
        }
    }

    @Before
    public void setUp() {
        context = new AnnotationConfigApplicationContext(TestDbConfig.class);
        clientDao = context.getBean(ClientDao.class);
        projectDao = context.getBean(ProjectDao.class);
        clientService = context.getBean(ClientService.class);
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

    @Test
    public void testClientServiceGetClientLoadsLazyProjectsInTransaction() {
        Client client = new Client();
        client.setClientName("Lazy Load Client");
        clientDao.saveClient(client);

        Project project = new Project();
        project.setProjectTitle("Snowman Migration");
        project.setDateStarted(new Date());
        project.setClient(client);
        projectDao.saveProject(project);

        Client loaded = clientService.getClient(client.getId());
        assertNotNull(loaded);
        assertNotNull(loaded.getProjects());
        assertFalse(loaded.getProjects().isEmpty());
        assertEquals("Snowman Migration", loaded.getProjects().iterator().next().getProjectTitle());
    }

    @Test
    public void clientSystemCallRunsAfterReturningThePooledConnection() {
        Client client = new Client();
        client.setClientName("No local projects");
        clientDao.saveClient(client);
        HikariDataSource dataSource = context.getBean(HikariDataSource.class);
        MockRestServiceServer server = MockRestServiceServer.bindTo(context.getBean(RestTemplate.class)).build();
        server.expect(requestTo("http://localhost:8080/client-system/client/" + client.getId() + "/projects"))
            .andRespond(request -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections());
                return withSuccess("{\"project\":[{\"projectId\":42,\"title\":\"Remote project\"}]}",
                    MediaType.APPLICATION_JSON).createResponse(request);
            });

        assertEquals("Remote project", clientService.getClient(client.getId()).getProjects().iterator().next().getProjectTitle());
        server.verify();
    }
}
