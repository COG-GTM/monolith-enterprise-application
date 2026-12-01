package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public class ContainerDependencyProbe {
    public static void main(String[] args) throws Exception {
        try (var context = new GenericXmlApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("probe",
                    RuntimeSettings.load(System.getenv(), null).properties()));
            context.load("classpath:META-INF/application-context-db.xml",
                    "classpath:META-INF/application-context-messaging.xml");
            var scanner = new ClassPathBeanDefinitionScanner(context);
            scanner.scan("com.mycompany.entapp.snowman.infrastructure.db.dao.impl",
                    "com.mycompany.entapp.snowman.infrastructure.messaging.adapter");
            var placeholders = new PropertySourcesPlaceholderConfigurer();
            placeholders.setEnvironment(context.getEnvironment());
            context.addBeanFactoryPostProcessor(placeholders);
            context.refresh();

            var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transactions.setReadOnly(true);
            transactions.executeWithoutResult(status -> {
                var client = context.getBean(ClientDao.class).getClient(1);
                var project = context.getBean(ProjectDao.class).retrieveProject(1);
                if (client == null || client.getId() != 1 || project == null || project.getId() != 1) {
                    throw new IllegalStateException("Hibernate did not return the expected client and project");
                }
            });
            System.out.println("Hibernate: seeded client and project read under a Spring transaction");

            var factory = context.getBean("amqConnectionFactory", ConnectionFactory.class);
            try (var connection = factory.createConnection();
                 var session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                 var consumer = session.createConsumer(session.createTopic("notification-topic"))) {
                connection.start();
                String payload = "Snowman container smoke";
                context.getBean(NotificationAdapter.class).broadcastUpdates(payload);
                if (!(consumer.receive(5_000) instanceof TextMessage message) || !payload.equals(message.getText())) {
                    throw new IllegalStateException("ActiveMQ did not deliver the notification message");
                }
            }
            System.out.println("ActiveMQ: notification adapter round trip over OpenWire");
        }
    }
}
