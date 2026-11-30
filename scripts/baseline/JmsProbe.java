import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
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

public class JmsProbe {
    public static void main(String[] args) throws Exception {
        ObjectInputFilter.Config.setSerialFilter(ObjectInputFilter.Config.createFilter(
                EmployeeDTO.class.getPackage().getName() + ".*;!*"));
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

                EmployeeDTO employee = new EmployeeDTO();
                employee.setId(9001);
                employee.setFirstName("Synthetic");
                employee.setSurname("Employee");
                employee.setRole("Pilot");
                context.getBean(PayrollSystemAdapter.class).sendEmployeeInfo(employee);
                Message payrollMessage = payroll.receive(5000);
                require(payrollMessage instanceof ObjectMessage
                        && "EmployeeId-9001".equals(payrollMessage.getJMSCorrelationID())
                        && payrollMessage.getBooleanProperty("pristine"), "payroll message");
                Object payrollBody = ((ObjectMessage) payrollMessage).getObject();
                require(employee.equals(payrollBody), "payroll EmployeeDTO body");
                System.out.printf("JMS payroll-system-queue: EmployeeDTO body, correlation and pristine verified; delivery=%d priority=%d expiry=%d%n",
                        payrollMessage.getJMSDeliveryMode(), payrollMessage.getJMSPriority(), payrollMessage.getJMSExpiration());

                ClientDTO client = new ClientDTO();
                client.setClientId(9002);
                client.setClientName("Synthetic Client");
                context.getBean(InvoiceSystemAdapter.class).sendProjectInfo(client);
                Message invoiceMessage = invoice.receive(5000);
                require(invoiceMessage instanceof ObjectMessage
                        && "ClientID-9002".equals(invoiceMessage.getJMSCorrelationID()), "invoice message");
                Object invoiceBody = ((ObjectMessage) invoiceMessage).getObject();
                require(client.equals(invoiceBody), "invoice ClientDTO body");
                System.out.println("JMS invoice-system-queue: ClientDTO body and correlation verified");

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

    private static void require(boolean test, String contract) {
        if (!test) {
            throw new IllegalStateException("Expected " + contract);
        }
    }
}
