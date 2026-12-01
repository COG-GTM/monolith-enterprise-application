package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dual.DualInvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dual.DualNotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dual.DualPayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubInvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubNotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MessagingProviderUTest {

    @Test
    public void defaultsToActiveMqAndAcceptsEitherProviderCaseInsensitively() {
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve(null));
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve(" "));
        assertEquals(MessagingProvider.ACTIVEMQ, MessagingProvider.resolve("ActiveMQ"));
        assertEquals(MessagingProvider.PUBSUB, MessagingProvider.resolve(" PUBSUB "));
        assertEquals(MessagingProvider.BOTH, MessagingProvider.resolve("Both"));
        assertEquals(List.of(MessagingProvider.PUBSUB_PROFILE), MessagingProvider.PUBSUB.profiles());
        assertEquals(List.of(MessagingProvider.ACTIVEMQ_PROFILE), MessagingProvider.ACTIVEMQ.profiles());
        assertEquals(List.of(MessagingProvider.ACTIVEMQ_PROFILE, MessagingProvider.PUBSUB_PROFILE,
            MessagingProvider.BOTH_PROFILE), MessagingProvider.BOTH.profiles());
    }

    @Test
    public void rejectsUnknownProvider() {
        assertThrows(IllegalArgumentException.class, () -> MessagingProvider.resolve("kafka"));
    }

    @Test
    public void brokerPasswordComesOnlyFromTheTestPropertiesNotTheInheritedEnvironment() {
        try (GenericXmlApplicationContext context = MessagingContexts.start(Collections.emptyMap(),
                Map.of("JMS_PASSWORD", "live-broker-secret"))) {
            assertNull(context.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class).getPassword());
        }
        try (GenericXmlApplicationContext context = MessagingContexts.start(Map.of("JMS_PASSWORD", "harness-${x}"))) {
            assertEquals("harness-${x}", context.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class).getPassword());
        }
    }

    @Test
    public void wiresJmsAdaptersWhenProviderIsUnset() {
        try (GenericXmlApplicationContext context = MessagingContexts.start(Collections.emptyMap())) {
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof InvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof NotificationAdapter);
            assertTrue(context.getBeansOfType(PubSubTopicPublisher.class).isEmpty());
        }
    }

    @Test
    public void wiresJmsAdaptersWhenNoInitializerRuns() {
        try (GenericXmlApplicationContext context = new GenericXmlApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.MapPropertySource("test", Map.of("JMS_BROKER_URL", "tcp://localhost:61616", "JMS_USERNAME", "", "JMS_PASSWORD", "")));
            context.load("classpath:messaging-wiring-context.xml");
            context.refresh();
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof InvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof NotificationAdapter);
            assertTrue(context.getBeansOfType(PubSubTopicPublisher.class).isEmpty());
        }
    }

    @Test
    public void wiresPubSubAdaptersWithoutJmsBeansWhenProviderIsPubSub() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "pubsub",
            "PUBSUB_PROJECT_ID", "snowman-test", "PUBSUB_EMULATOR_HOST", "localhost:1");
        try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PubSubPayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof PubSubInvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof PubSubNotificationAdapter);
            assertFalse(context.containsBean("connectionFactory"));
            assertEquals("projects/snowman-test/topics/payroll-system",
                context.getBean("payrollPublisher", PubSubTopicPublisher.class).getTopicName().toString());
        }
    }

    @Test
    public void pubSubLoadsNoJmsBeansEvenWithTheDefaultProfileActive() {
        try (GenericXmlApplicationContext context = new GenericXmlApplicationContext()) {
            context.getEnvironment().setActiveProfiles("default");
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "test", Map.of("MESSAGING_PROVIDER", "pubsub", "PUBSUB_PROJECT_ID", "snowman-test",
                    "PUBSUB_EMULATOR_HOST", "localhost:1", "JMS_BROKER_URL", "not a url")));
            new MessagingProviderInitializer().initialize(context);
            context.load("classpath:messaging-wiring-context.xml");
            context.refresh();
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof PubSubPayrollSystemAdapter);
            assertTrue(context.getBeansOfType(PayrollSystemAdapter.class).isEmpty());
            assertFalse(context.containsBean("connectionFactory"));
        }
    }

    @Test
    public void wiresDualAdaptersOverBothTransportsWhenProviderIsBoth() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "both",
            "PUBSUB_PROJECT_ID", "snowman-test", "PUBSUB_EMULATOR_HOST", "localhost:1");
        try (GenericXmlApplicationContext context = MessagingContexts.start(properties)) {
            assertTrue(context.getBean(PayrollSystemPort.class) instanceof DualPayrollSystemAdapter);
            assertTrue(context.getBean(InvoiceSystemPort.class) instanceof DualInvoiceSystemAdapter);
            assertTrue(context.getBean(NotificationPort.class) instanceof DualNotificationAdapter);
            assertTrue(context.containsBean("connectionFactory"));
            assertEquals(3, context.getBeansOfType(PubSubTopicPublisher.class).size());
        }
    }

    @Test
    public void bothRequiresPubSubProjectId() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "both", "PUBSUB_EMULATOR_HOST", "localhost:1");
        assertThrows(BeanCreationException.class, () -> MessagingContexts.start(properties));
    }

    @Test
    public void acceptsPublishTimeoutsShorterThanTheInitialRetryDelay() throws Exception {
        new com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher(
            "snowman-local", "payroll-system", "localhost:8085", 50).destroy();
    }

    @Test
    public void rejectsNonPositivePublishTimeout() {
        assertThrows(IllegalArgumentException.class, () ->
            new com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubTopicPublisher(
                "snowman-local", "payroll-system", "localhost:8085", 0));
    }

    @Test
    public void dispatcherServletRegistersTheMessagingProviderInitializer() throws Exception {
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        org.w3c.dom.Document webXml;
        try (java.io.InputStream in = getClass().getResourceAsStream("/webapp/WEB-INF/web.xml")) {
            webXml = factory.newDocumentBuilder().parse(in);
        }
        org.w3c.dom.NodeList servlets = webXml.getElementsByTagName("servlet");
        String initializers = null;
        for (int i = 0; i < servlets.getLength(); i++) {
            org.w3c.dom.Element servlet = (org.w3c.dom.Element) servlets.item(i);
            if (!"org.springframework.web.servlet.DispatcherServlet".equals(
                    servlet.getElementsByTagName("servlet-class").item(0).getTextContent().trim())) {
                continue;
            }
            org.w3c.dom.NodeList params = servlet.getElementsByTagName("init-param");
            for (int j = 0; j < params.getLength(); j++) {
                org.w3c.dom.Element param = (org.w3c.dom.Element) params.item(j);
                if ("contextInitializerClasses".equals(
                        param.getElementsByTagName("param-name").item(0).getTextContent().trim())) {
                    initializers = param.getElementsByTagName("param-value").item(0).getTextContent();
                }
            }
        }
        assertTrue("DispatcherServlet must register MessagingProviderInitializer, got " + initializers,
            initializers != null && List.of(initializers.split("[,;\\s]+")).contains(MessagingProviderInitializer.class.getName()));
    }

    @Test
    public void rejectsSpringProfileNamingTheOtherTransport() {
        GenericXmlApplicationContext context = new GenericXmlApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
            "test", java.util.Map.of(MessagingProvider.PROPERTY, "activemq")));
        context.getEnvironment().setActiveProfiles(MessagingProvider.PUBSUB_PROFILE);
        assertThrows(IllegalStateException.class, () -> new MessagingProviderInitializer().initialize(context));
    }

    @Test
    public void pubSubFailsFastWithoutProjectId() {
        Map<String, Object> properties = Map.of("MESSAGING_PROVIDER", "pubsub", "PUBSUB_EMULATOR_HOST", "localhost:1");
        BeanCreationException e = assertThrows(BeanCreationException.class, () -> MessagingContexts.start(properties));
        assertTrue(e.getMostSpecificCause().getMessage().contains("PUBSUB_PROJECT_ID"));
    }
}
