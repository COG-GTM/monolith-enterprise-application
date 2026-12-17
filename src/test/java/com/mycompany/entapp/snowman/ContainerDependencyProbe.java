package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.config.MessagingConfiguration;
import com.mycompany.entapp.snowman.config.PersistenceConfiguration;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import com.mycompany.entapp.snowman.infrastructure.rest.SmokeAccessFixture;
import com.sun.net.httpserver.HttpServer;
import jakarta.jms.DeliveryMode;
import jakarta.jms.ObjectMessage;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ObjectInputFilter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
        if (args.length == 1 && "client-stub".equals(args[0])) {
            serveClientStub();
            return;
        }
        try (var context = new AnnotationConfigApplicationContext()) {
            RuntimeSettings.load(System.getenv(), null).configure(context);
            context.register(PersistenceConfiguration.class, MessagingConfiguration.class);
            context.scan("com.mycompany.entapp.snowman.infrastructure.db.dao.impl",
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
                if (payrollMessage.getJMSDeliveryMode() != DeliveryMode.PERSISTENT
                        || payrollMessage.getJMSPriority() != 4
                        || payrollMessage.getJMSExpiration() != 0) {
                    throw new IllegalStateException("ActiveMQ payroll delivery mode, priority or expiration did not match baseline");
                }
                System.out.println("ActiveMQ: payroll payload, correlation ID and baseline QoS (persistent, priority 4, no expiration) verified");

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

    private static void serveClientStub() throws Exception {
        var stub = HttpServer.create(new InetSocketAddress(8080), 0);
        stub.createContext("/client-system/client/2/projects", exchange -> {
            try (exchange) {
                if (!"GET".equals(exchange.getRequestMethod())
                        || !"/client-system/client/2/projects".equals(exchange.getRequestURI().toString())) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] body = "{\"project\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                System.out.println("Client System received GET /client-system/client/2/projects");
            }
        });
        stub.start();
        System.out.println("Client System stub ready");
    }
}
