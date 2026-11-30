import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Employee;
import com.mycompany.entapp.snowman.domain.model.EmployeeProject;
import com.mycompany.entapp.snowman.domain.model.EmployeeRole;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.converter.ClientDTOConverter;
import com.mycompany.entapp.snowman.infrastructure.messaging.converter.EmployeeDTOConverter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import sun.misc.ObjectInputFilter;

import javax.jms.Connection;
import javax.jms.ConnectionFactory;
import javax.jms.Message;
import javax.jms.MessageConsumer;
import javax.jms.ObjectMessage;
import javax.jms.Session;
import javax.jms.TextMessage;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Map;

public class JmsProbe {
    public static void main(String[] args) throws Exception {
        ObjectInputFilter dtoFilter = ObjectInputFilter.Config.createFilter(
                EmployeeDTO.class.getPackage().getName() + ".*;java.util.ArrayList;java.util.HashSet;java.util.Date;!*");
        ObjectInputFilter.Config.setSerialFilter(info -> {
            // ArrayList and HashSet also check their backing arrays during readObject.
            if (info.serialClass() == Object[].class || info.serialClass() == Map.Entry[].class) {
                return ObjectInputFilter.Status.ALLOWED;
            }
            return dtoFilter.checkInput(info);
        });
        System.setProperty("jms.brokerUrl", "tcp://broker:61616");
        try (GenericXmlApplicationContext context = new GenericXmlApplicationContext()) {
            context.load("classpath:META-INF/application-context-messaging.xml");
            new ClassPathBeanDefinitionScanner(context).scan("com.mycompany.entapp.snowman.infrastructure.messaging.adapter");
            PropertySourcesPlaceholderConfigurer placeholders = new PropertySourcesPlaceholderConfigurer();
            placeholders.setEnvironment(context.getEnvironment());
            context.addBeanFactoryPostProcessor(placeholders);
            context.refresh();
            Connection connection = context.getBean("amqConnectionFactory", ConnectionFactory.class).createConnection();
            try {
                Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                MessageConsumer payroll = session.createConsumer(session.createQueue("payroll-system-queue"));
                MessageConsumer invoice = session.createConsumer(session.createQueue("invoice-system-queue"));
                MessageConsumer notifications = session.createConsumer(session.createTopic("notification-topic"));
                connection.start();

                Project project = new Project();
                project.setId(9003);
                project.setProjectTitle("Synthetic Project");
                project.setDateStarted(new Date(1609459200000L));
                project.setDateEnded(new Date(1640995200000L));
                EmployeeRole role = new EmployeeRole();
                role.setRole("Pilot");
                EmployeeProject assignment = new EmployeeProject();
                assignment.setProject(project);
                Employee employeeFixture = new Employee();
                employeeFixture.setId(9001);
                employeeFixture.setFirstname("Synthetic");
                employeeFixture.setSurname("Employee");
                employeeFixture.setRole(role);
                employeeFixture.setProjects(Collections.singleton(assignment));
                EmployeeDTO employee = EmployeeDTOConverter.convertToEmployeeDTO(employeeFixture);
                context.getBean(PayrollSystemAdapter.class).sendEmployeeInfo(employee);
                Message payrollMessage = payroll.receive(5000);
                require(payrollMessage instanceof ObjectMessage
                        && "EmployeeId-9001".equals(payrollMessage.getJMSCorrelationID())
                        && payrollMessage.getBooleanProperty("pristine"), "payroll message");
                Object payrollBody = ((ObjectMessage) payrollMessage).getObject();
                require(employee.equals(payrollBody), "payroll EmployeeDTO body");
                requireProject(((EmployeeDTO) payrollBody).getProjectDTOList(), project, "payroll");
                System.out.printf("JMS payroll-system-queue: EmployeeDTO body, project dates, correlation and pristine verified; delivery=%d priority=%d expiry=%d%n",
                        payrollMessage.getJMSDeliveryMode(), payrollMessage.getJMSPriority(), payrollMessage.getJMSExpiration());

                Client clientFixture = new Client();
                clientFixture.setId(9002);
                clientFixture.setClientName("Synthetic Client");
                clientFixture.setProjects(Collections.singleton(project));
                ClientDTO client = ClientDTOConverter.convertToClientDTO(clientFixture);
                context.getBean(InvoiceSystemAdapter.class).sendProjectInfo(client);
                Message invoiceMessage = invoice.receive(5000);
                require(invoiceMessage instanceof ObjectMessage
                        && "ClientID-9002".equals(invoiceMessage.getJMSCorrelationID()), "invoice message");
                Object invoiceBody = ((ObjectMessage) invoiceMessage).getObject();
                require(client.equals(invoiceBody), "invoice ClientDTO body");
                requireProject(((ClientDTO) invoiceBody).getProjectDTOS(), project, "invoice");
                System.out.println("JMS invoice-system-queue: ClientDTO body, project dates and correlation verified");

                context.getBean(NotificationAdapter.class).broadcastUpdates("synthetic");
                Message notification = notifications.receive(5000);
                require(notification instanceof TextMessage
                        && "synthetic".equals(((TextMessage) notification).getText()), "notification message");
                System.out.println("JMS notification-topic: TextMessage received by live isolated subscriber");
            } finally {
                connection.close();
            }
        }
    }

    private static void requireProject(Collection<ProjectDTO> projects, Project expected, String contract) {
        require(projects != null && projects.size() == 1, contract + " project collection with one project");
        ProjectDTO project = projects.iterator().next();
        require(project != null && project.getProjectId() == expected.getId()
                && expected.getProjectTitle().equals(project.getProjectTitle()), contract + " project ID and title");
        require(expected.getDateStarted().equals(project.getDateStarted())
                && expected.getDateEnded().equals(project.getDateEnded()), contract + " project start/end dates");
    }

    private static void require(boolean test, String contract) {
        if (!test) {
            throw new IllegalStateException("Expected " + contract);
        }
    }
}
