package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.exception.UnsignedClientReadLimitException;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.repository.impl.ClientRepositoryImpl;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.UnsignedApiReadBudget;
import com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.support.PersistenceAnnotationBeanPostProcessor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Date;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class ClientDaoImplTransactionUTest {

    private AnnotationConfigApplicationContext context;
    private ClientDao clientDao;
    private ProjectDao projectDao;
    private ClientService clientService;
    private JdbcTemplate jdbcTemplate;

    static class CommitStall {
        private volatile boolean enabled;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);

        void awaitRelease() {
            entered.countDown();
            try {
                released.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
        }
    }

    @Configuration
    @ImportResource("classpath:META-INF/application-context-db.xml")
    static class TestDbConfig {

        @Bean
        static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
            PropertySourcesPlaceholderConfigurer configurer = new PropertySourcesPlaceholderConfigurer();
            configurer.setLocalOverride(true);
            Properties props = new Properties();
            props.setProperty("jdbc.driverClassName", "org.h2.Driver");
            props.setProperty("jdbc.url", "jdbc:h2:mem:snowman_tx_test;MODE=MySQL;DB_CLOSE_DELAY=-1");
            props.setProperty("jdbc.username", "sa");
            props.setProperty("jdbc.password", "test-password");
            props.setProperty("jdbc.maximumPoolSize", "1");
            props.setProperty("jdbc.connectionTimeoutMs", "12000");
            props.setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
            props.setProperty("hibernate.hbm2ddl.auto", "create-drop");
            props.setProperty("client.system.readTimeoutMs", "3000");
            configurer.setProperties(props);
            return configurer;
        }

        @Bean
        static PersistenceAnnotationBeanPostProcessor persistenceAnnotationBeanPostProcessor() {
            return new PersistenceAnnotationBeanPostProcessor();
        }

        @Bean
        CommitStall commitStall() {
            return new CommitStall();
        }

        @Bean
        ClientDao clientDao(CommitStall commitStall) {
            return new ClientDaoImpl() {
                @Override
                public Client getClient(int clientId) {
                    Client client = super.getClient(clientId);
                    if (commitStall.enabled) {
                        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                            @Override
                            public void beforeCommit(boolean readOnly) {
                                commitStall.awaitRelease();
                            }
                        });
                    }
                    return client;
                }
            };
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
        HttpClient clientSystemHttpClient() {
            return mock(HttpClient.class);
        }

        @Bean
        UnsignedApiReadBudget unsignedApiReadBudget(@Value("${jdbc.maximumPoolSize}") int maximumPoolSize) {
            return new UnsignedApiReadBudget(UnsignedApiReadBudget.DEFAULT_LIMIT, maximumPoolSize);
        }

        @Bean
        ClientService clientService(UnsignedApiReadBudget budget) {
            return new ClientServiceImpl(budget);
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
    public void boundedClientLookupReturnsAllProjectsAndNullForAnUnknownClient() {
        Client client = new Client();
        client.setClientName("Two projects");
        clientDao.saveClient(client);
        for (String title : new String[]{"First project", "Second project"}) {
            Project project = new Project();
            project.setProjectTitle(title);
            project.setDateStarted(new Date());
            project.setClient(client);
            projectDao.saveProject(project);
        }

        assertEquals(2, clientDao.getClient(client.getId()).getProjects().size());
        assertNull(clientDao.getClient(Integer.MAX_VALUE));
    }

    @Test
    public void clientLookupFailsWithinBudgetWhenTheOnlyConnectionIsCheckedOut() throws Exception {
        HikariDataSource dataSource = context.getBean(HikariDataSource.class);
        try (var held = dataSource.getConnection()) {
            assertEquals(1, dataSource.getHikariPoolMXBean().getActiveConnections());
            long started = System.nanoTime();
            var failure = assertThrows(RuntimeException.class, () -> clientService.getClient(1));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
            assertTrue(NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLTransientConnectionException);
            assertTrue("Pool acquisition exceeded the six-second budget: " + elapsed,
                elapsed.compareTo(Duration.ofSeconds(6)) < 0);
            verifyNoInteractions(context.getBean(HttpClient.class));
        }
    }

    @Test
    public void clientLookupDeadlineIncludesTransactionCommit() throws Exception {
        var stall = context.getBean(CommitStall.class);
        stall.enabled = true;
        long started = System.nanoTime();
        try {
            assertThrows(QueryTimeoutException.class, () -> clientService.getClient(1));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
            assertEquals("Lookup must have reached the transaction commit phase", 0, stall.entered.getCount());
            assertTrue("Lookup did not stop at its six-second deadline: " + elapsed,
                elapsed.compareTo(Duration.ofSeconds(7)) < 0);
            assertTrue("Timed out lookup was not interrupted", stall.interrupted.await(1, TimeUnit.SECONDS));
            verifyNoInteractions(context.getBean(HttpClient.class));
        } finally {
            stall.released.countDown();
        }
    }

    @Test
    public void clientSystemCallRunsAfterReturningThePooledConnection() {
        Client client = new Client();
        client.setClientName("No local projects");
        clientDao.saveClient(client);
        HikariDataSource dataSource = context.getBean(HikariDataSource.class);
        HttpClient httpClient = context.getBean(HttpClient.class);
        when(httpClient.sendAsync(any(HttpRequest.class), any())).thenAnswer(invocation -> {
                HttpRequest request = invocation.getArgument(0);
                assertEquals(URI.create("http://localhost:8080/client-system/client/" + client.getId() + "/projects"), request.uri());
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections());
                HttpResponse<?> response = mock(HttpResponse.class);
                when(response.statusCode()).thenReturn(200);
                when(response.body()).thenAnswer(call -> "{\"project\":[{\"projectId\":42,\"title\":\"Remote project\"}]}");
                return CompletableFuture.completedFuture(response);
            });

        assertThrows(UnsignedClientReadLimitException.class, () -> clientService.getLocalClient(client.getId()));
        verifyNoInteractions(httpClient);
        assertEquals("Remote project", clientService.getClient(client.getId()).getProjects().iterator().next().getProjectTitle());
        verify(httpClient).sendAsync(any(HttpRequest.class), any());
    }
}
