package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.config.DatabaseConfig;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.impl.ProjectRepositoryImpl;
import com.mycompany.entapp.snowman.domain.service.impl.ProjectServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.db.dao.impl.ProjectDaoImpl;
import org.hibernate.Transaction;
import org.hibernate.engine.jdbc.spi.JdbcCoordinator;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.engine.transaction.jta.platform.internal.NoJtaPlatform;
import org.hibernate.engine.transaction.jta.platform.spi.JtaPlatform;
import org.hibernate.resource.jdbc.spi.LogicalConnectionImplementor;
import org.hibernate.resource.jdbc.spi.PhysicalConnectionHandlingMode;
import org.hibernate.service.spi.ServiceRegistryImplementor;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.orm.hibernate5.SpringSessionContext;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectLookupTest {

    @Test
    void projectLookupBindsAReadOnlyHibernateSession() {
        var project = new Project();
        project.setId(41);
        project.setProjectTitle("Project lookup");
        var connection = mock(LogicalConnectionImplementor.class);
        when(connection.getConnectionHandlingMode())
            .thenReturn(PhysicalConnectionHandlingMode.DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION);
        var coordinator = mock(JdbcCoordinator.class);
        when(coordinator.getLogicalConnection()).thenReturn(connection);
        var session = mock(SessionImplementor.class);
        when(session.getJdbcCoordinator()).thenReturn(coordinator);
        when(session.unwrap(SessionImplementor.class)).thenReturn(session);
        when(session.beginTransaction()).thenReturn(mock(Transaction.class));
        when(session.get(Project.class, 41)).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return project;
        });
        var factory = mock(SessionFactoryImplementor.class);
        var services = mock(ServiceRegistryImplementor.class);
        when(services.getService(JtaPlatform.class)).thenReturn(NoJtaPlatform.INSTANCE);
        when(factory.getServiceRegistry()).thenReturn(services);
        var currentSession = new SpringSessionContext(factory);
        when(factory.getCurrentSession()).thenAnswer(invocation -> currentSession.currentSession());
        when(factory.openSession()).thenReturn(session);

        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(DatabaseConfig.class, ProjectDaoImpl.class, ProjectRepositoryImpl.class,
                    ProjectServiceImpl.class, ProjectRestEndpoint.class);
            context.addBeanFactoryPostProcessor(beanFactory -> {
                context.removeBeanDefinition("dataSource");
                context.removeBeanDefinition("sessionFactory");
                context.registerBean("dataSource", DataSource.class, () -> mock(DataSource.class));
                context.registerBean("sessionFactory", SessionFactoryImplementor.class, () -> factory);
            });
            context.refresh();

            var response = context.getBean(ProjectRestEndpoint.class).getProject(41);
            assertEquals(200, response.getStatusCode().value());
            assertEquals(41, response.getBody().getProjectId());
            assertEquals("Project lookup", response.getBody().getTitle());
            assertFalse(TransactionSynchronizationManager.hasResource(factory));
        }
    }
}
