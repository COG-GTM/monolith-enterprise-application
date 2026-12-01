import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import jakarta.jms.ObjectMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jms.core.JmsTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

class ActiveMqCompatibilitySmoke {
    private static final String CLIENT_VERSION = "6.3.3";

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Pass the path to an extracted ActiveMQ Classic distribution");
        }
        Path brokerHome = Path.of(args[0]).toAbsolutePath();
        String brokerVersion;
        try (var jars = Files.newDirectoryStream(brokerHome.resolve("lib"), "activemq-broker-*.jar")) {
            var matches = jars.iterator();
            if (!matches.hasNext()) {
                throw new IllegalArgumentException("Expected an ActiveMQ Classic broker JAR");
            }
            String filename = matches.next().getFileName().toString();
            if (matches.hasNext()) {
                throw new IllegalArgumentException("Expected exactly one ActiveMQ Classic broker JAR");
            }
            brokerVersion = filename.substring("activemq-broker-".length(), filename.length() - ".jar".length());
        }
        var metadata = new Properties();
        try (var stream = ActiveMQConnectionFactory.class.getResourceAsStream(
                "/META-INF/maven/org.apache.activemq/activemq-client/pom.properties")) {
            if (stream == null) {
                throw new IllegalStateException("Missing packaged ActiveMQ client metadata");
            }
            metadata.load(stream);
        }
        if (!CLIENT_VERSION.equals(metadata.getProperty("version"))) {
            throw new IllegalStateException("Expected packaged ActiveMQ client " + CLIENT_VERSION);
        }
        Path work = Files.createTempDirectory("snowman-activemq-smoke-");
        int port;
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        String endpoint = "tcp://127.0.0.1:" + port;
        Path config = Files.writeString(work.resolve("activemq.xml"), """
            <beans xmlns="http://www.springframework.org/schema/beans"
                   xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                   xsi:schemaLocation="http://www.springframework.org/schema/beans http://www.springframework.org/schema/beans/spring-beans.xsd
                                       http://activemq.apache.org/schema/core http://activemq.apache.org/schema/core/activemq-core.xsd">
              <broker xmlns="http://activemq.apache.org/schema/core" persistent="false" useJmx="false">
                <transportConnectors><transportConnector uri="%s"/></transportConnectors>
              </broker>
            </beans>
            """.formatted(endpoint));
        System.out.println("Broker logs: " + work);
        Process broker = null;
        try (var app = new GenericXmlApplicationContext()) {
            broker = startBroker(brokerHome, work, config, port, "first");
            String brokerUrl = "failover:(" + endpoint + ")?initialReconnectDelay=100&timeout=5000&maxReconnectAttempts=50";
            app.getEnvironment().getPropertySources().replace("systemEnvironment",
                new MapPropertySource("systemEnvironment", Map.of()));
            app.getEnvironment().getPropertySources().addFirst(new MapPropertySource("smoke", Map.of(
                "jms.brokerUrl", brokerUrl, "jms.username", "",
                "jms.invoiceQueue", "smoke.invoice", "jms.payrollQueue", "smoke.payroll",
                "jms.notificationTopic", "smoke.notification")));
            var properties = new PropertySourcesPlaceholderConfigurer();
            properties.setEnvironment(app.getEnvironment());
            app.addBeanFactoryPostProcessor(properties);
            app.load("classpath:META-INF/application-context-messaging.xml");
            AnnotationConfigUtils.registerAnnotationConfigProcessors(app);
            app.refresh();
            var factory = app.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class);
            if (factory.getUserName() != null || factory.getPassword() != null) {
                throw new IllegalStateException("Loopback smoke broker must not receive credentials");
            }
            System.out.println("Loopback smoke broker connection factory has no credentials");
            var beans = app.getAutowireCapableBeanFactory();
            var invoice = beans.createBean(InvoiceSystemAdapter.class);
            var payroll = beans.createBean(PayrollSystemAdapter.class);
            var invoiceQueue = app.getBean("invoiceJmsTemplate", JmsTemplate.class);
            var payrollQueue = app.getBean("payrollJmsTemplate", JmsTemplate.class);
            invoiceQueue.setReceiveTimeout(5000);
            payrollQueue.setReceiveTimeout(5000);
            try (var connection = app.getBean("connectionFactory", jakarta.jms.ConnectionFactory.class).createConnection()) {
                connection.start();
                roundTrip(invoice, payroll, invoiceQueue, payrollQueue, brokerVersion, 1);
                stopBroker(broker);
                broker = startBroker(brokerHome, work, config, port, "second");
                roundTrip(invoice, payroll, invoiceQueue, payrollQueue, brokerVersion, 2);
            }
        } finally {
            if (broker != null) {
                stopBroker(broker);
            }
        }
    }

    private static void roundTrip(InvoiceSystemAdapter invoice, PayrollSystemAdapter payroll,
            JmsTemplate invoiceQueue, JmsTemplate payrollQueue, String brokerVersion, int id) throws Exception {
        var client = new ClientDTO();
        client.setClientId(id);
        client.setClientName("Invoice client " + id);
        client.setProjectDTOS(new HashSet<>(List.of(project(100 + id, "Invoice project " + id))));
        invoice.sendProjectInfo(client);
        var employee = new EmployeeDTO();
        employee.setId(id);
        employee.setFirstName("Payroll");
        employee.setSurname("Employee " + id);
        employee.setRole("Analyst");
        employee.setProjectDTOList(new ArrayList<>(List.of(project(200 + id, "Payroll project " + id))));
        payroll.sendEmployeeInfo(employee);
        // Snowman's client and DTOs verify broker compatibility, not the deployed consumers.
        if (!(invoiceQueue.receive() instanceof ObjectMessage bill)
                || !("ClientID-" + id).equals(bill.getJMSCorrelationID())
                || !(bill.getObject() instanceof ClientDTO receivedClient)
                || !client.equals(receivedClient) || !hasSqlProjectDates(receivedClient.getProjectDTOS())) {
            throw new IllegalStateException("Invoice message did not round-trip");
        }
        if (!(payrollQueue.receive() instanceof ObjectMessage pay)
                || !("EmployeeId-" + id).equals(pay.getJMSCorrelationID()) || !pay.getBooleanProperty("pristine")
                || !(pay.getObject() instanceof EmployeeDTO receivedEmployee)
                || !employee.equals(receivedEmployee) || !hasSqlProjectDates(receivedEmployee.getProjectDTOList())) {
            throw new IllegalStateException("Payroll message did not round-trip");
        }
        System.out.println("Client " + CLIENT_VERSION + " / external broker " + brokerVersion
            + ": invoice and payroll full bodies (including projects with SQL dates) matched "
            + (id == 1 ? "before restart" : "after failover reconnect"));
    }

    private static ProjectDTO project(int id, String title) {
        var project = new ProjectDTO();
        project.setProjectId(id);
        project.setProjectTitle(title);
        project.setDateStarted(Date.valueOf("2025-01-15"));
        project.setDateEnded(Date.valueOf("2025-03-20"));
        return project;
    }

    private static boolean hasSqlProjectDates(Collection<ProjectDTO> projects) {
        return projects.stream().allMatch(project ->
            project.getDateStarted() instanceof Date && project.getDateEnded() instanceof Date);
    }

    private static Process startBroker(Path home, Path work, Path config, int port, String attempt) throws Exception {
        // ActiveMQ treats file:// as remote; use the local file:/ form.
        String configUri = config.toUri().toASCIIString().replaceFirst("^file:///", "file:/");
        String brokerUri = new URI("xbean", configUri, null).toASCIIString();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Dactivemq.home=" + home, "-Dactivemq.base=" + home, "-Dactivemq.conf=" + home.resolve("conf"),
            "-Dactivemq.data=" + work, "-jar", home.resolve("bin/activemq.jar").toString(), "start", brokerUri);
        builder.environment().keySet().removeAll(Set.of("JDBC_URL", "JDBC_USERNAME", "JDBC_PASSWORD",
            "JMS_BROKER_URL", "JMS_USERNAME", "JMS_PASSWORD"));
        Process process = builder.redirectErrorStream(true).redirectOutput(work.resolve(attempt + ".log").toFile()).start();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        try {
            while (process.isAlive() && System.nanoTime() < deadline) {
                try (var socket = new Socket("127.0.0.1", port)) {
                    return process;
                } catch (IOException e) {
                    Thread.sleep(100);
                }
            }
            throw new IllegalStateException("External broker did not start: " + work.resolve(attempt + ".log"));
        } catch (Exception e) {
            stopBroker(process);
            throw e;
        }
    }

    private static void stopBroker(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
        }
    }
}
