package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import com.mycompany.entapp.snowman.infrastructure.rest.SmokeAccessFixture;
import jakarta.jms.DeliveryMode;
import jakarta.jms.ObjectMessage;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ObjectInputFilter;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ContainerDependencyProbe {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "serve".equals(args[0])) {
            EnterpriseApplication.serve(RuntimeSettings.load(System.getenv(), null), SmokeAccessFixture.filter());
            return;
        }
        try (var context = new GenericXmlApplicationContext()) {
            RuntimeSettings.load(System.getenv(), null).configure(context);
            context.load("classpath:META-INF/application-context-db.xml",
                    "classpath:META-INF/application-context-messaging.xml");
            var scanner = new ClassPathBeanDefinitionScanner(context);
            scanner.scan("com.mycompany.entapp.snowman.infrastructure.db.dao.impl",
                    "com.mycompany.entapp.snowman.infrastructure.messaging.adapter");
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

            var dtoPackage = EmployeeDTO.class.getPackageName();
            var limits = ObjectInputFilter.Config.createFilter("maxdepth=10;maxrefs=100;maxarray=100");
            var filter = ObjectInputFilter.Config.createFilter(
                    dtoPackage + ".*;java.util.ArrayList;java.util.HashSet;java.util.Date;!*");
            ObjectInputFilter.Config.setSerialFilter(info -> {
                if (limits.checkInput(info) == ObjectInputFilter.Status.REJECTED) {
                    return ObjectInputFilter.Status.REJECTED;
                }
                if (info.serialClass() == Object[].class || info.serialClass() == Map.Entry[].class) {
                    return ObjectInputFilter.Status.ALLOWED;
                }
                return filter.checkInput(info);
            });
            var factory = context.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class);
            factory.setTrustedPackages(List.of(dtoPackage, "java.util"));
            try (var connection = factory.createConnection();
                 var session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                 var payroll = session.createConsumer(session.createQueue("payroll-system-queue"));
                 var invoice = session.createConsumer(session.createQueue("invoice-system-queue"));
                 var consumer = session.createConsumer(session.createTopic("notification-topic"))) {
                connection.start();
                var project = new ProjectDTO();
                project.setProjectId(9003);
                project.setProjectTitle("Synthetic Project");
                project.setDateStarted(new Date(1609459200000L));
                project.setDateEnded(new Date(1640995200000L));

                var employee = new EmployeeDTO();
                employee.setId(9001);
                employee.setFirstName("Synthetic");
                employee.setSurname("Employee");
                employee.setRole("Pilot");
                employee.setProjectDTOList(new ArrayList<>(List.of(project)));
                context.getBean(PayrollSystemAdapter.class).sendEmployeeInfo(employee);
                if (!(payroll.receive(5_000) instanceof ObjectMessage payrollMessage)
                        || !"EmployeeId-9001".equals(payrollMessage.getJMSCorrelationID())
                        || !payrollMessage.getBooleanProperty("pristine") || !employee.equals(payrollMessage.getObject())) {
                    throw new IllegalStateException("ActiveMQ payroll payload, correlation ID or pristine flag did not match");
                }
                long ttlMillis = payrollMessage.getJMSExpiration() - payrollMessage.getJMSTimestamp();
                if (payrollMessage.getJMSDeliveryMode() != DeliveryMode.NON_PERSISTENT
                        || payrollMessage.getJMSPriority() != 1
                        || Math.abs(ttlMillis - 5_000) > 250) {
                    throw new IllegalStateException("ActiveMQ payroll delivery mode, priority or TTL did not match; TTL="
                            + ttlMillis + " ms");
                }
                System.out.printf("ActiveMQ: payroll payload, correlation ID and QoS (non-persistent, priority 1, TTL %d ms) verified%n",
                        ttlMillis);

                var client = new ClientDTO();
                client.setClientId(9002);
                client.setClientName("Synthetic Client");
                client.setProjectDTOS(new HashSet<>(Set.of(project)));
                context.getBean(InvoiceSystemAdapter.class).sendProjectInfo(client);
                if (!(invoice.receive(5_000) instanceof ObjectMessage message)
                        || !"ClientID-9002".equals(message.getJMSCorrelationID()) || !client.equals(message.getObject())) {
                    throw new IllegalStateException("ActiveMQ invoice payload or correlation ID did not match");
                }
                System.out.println("ActiveMQ: invoice ObjectMessage payload and correlation ID verified");

                String payload = "Snowman container smoke";
                context.getBean(NotificationAdapter.class).broadcastUpdates(payload);
                if (!(consumer.receive(5_000) instanceof TextMessage notification) || !payload.equals(notification.getText())) {
                    throw new IllegalStateException("ActiveMQ did not deliver the notification message");
                }
            }
            System.out.println("ActiveMQ: notification adapter round trip over OpenWire");
        }
    }

}
