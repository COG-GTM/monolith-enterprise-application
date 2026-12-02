package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.NotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubInvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubNotificationAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPublishException;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.management.CloudLoggingJsonEncoder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.jms.UncategorizedJmsException;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class DualAdaptersUTest {

    private final EmployeeDTO employee = new EmployeeDTO();
    private final ClientDTO client = new ClientDTO();
    private final Logger failureLogger = (Logger) LoggerFactory.getLogger(DualPublishOutcomes.LOGGER_NAME);
    private final ListAppender<ILoggingEvent> recorded = new ListAppender<>();
    private final Logger confirmedLogger = (Logger) LoggerFactory.getLogger(DualPublishOutcomes.CONFIRMED_LOGGER_NAME);
    private final ListAppender<ILoggingEvent> confirmed = new ListAppender<>();

    @Before
    public void captureFailures() {
        employee.setId(42);
        client.setClientId(9);
        recorded.start();
        failureLogger.addAppender(recorded);
        failureLogger.setAdditive(false);
        confirmed.start();
        confirmedLogger.addAppender(confirmed);
        confirmedLogger.setAdditive(false);
    }

    @After
    public void releaseFailures() {
        failureLogger.detachAppender(recorded);
        failureLogger.setAdditive(true);
        confirmedLogger.detachAppender(confirmed);
        confirmedLogger.setAdditive(true);
    }

    @Test
    public void publishesToActiveMqBeforePubSub() {
        PayrollSystemAdapter jms = mock(PayrollSystemAdapter.class);
        PubSubPayrollSystemAdapter pubSub = mock(PubSubPayrollSystemAdapter.class);
        new DualPayrollSystemAdapter(jms, pubSub).sendEmployeeInfo(employee);
        InOrder order = inOrder(jms, pubSub);
        order.verify(jms).sendEmployeeInfo(employee);
        order.verify(pubSub).sendEmployeeInfo(employee);
    }

    @Test
    public void activeMqFailurePropagatesAndSkipsPubSub() {
        InvoiceSystemAdapter jms = mock(InvoiceSystemAdapter.class);
        PubSubInvoiceSystemAdapter pubSub = mock(PubSubInvoiceSystemAdapter.class);
        doThrow(new UncategorizedJmsException("broker down")).when(jms).sendProjectInfo(client);
        assertThrows(UncategorizedJmsException.class,
            () -> new DualInvoiceSystemAdapter(jms, pubSub).sendProjectInfo(client));
        verifyNoInteractions(pubSub);
    }

    @Test
    public void pubSubFailureDoesNotFailTheCallerOnceActiveMqHasTheMessage() {
        PayrollSystemAdapter payrollJms = mock(PayrollSystemAdapter.class);
        PubSubPayrollSystemAdapter payrollPubSub = mock(PubSubPayrollSystemAdapter.class);
        doThrow(new PubSubPublishException("timeout", null)).when(payrollPubSub).sendEmployeeInfo(employee);
        new DualPayrollSystemAdapter(payrollJms, payrollPubSub).sendEmployeeInfo(employee);
        verify(payrollJms).sendEmployeeInfo(employee);

        InvoiceSystemAdapter invoiceJms = mock(InvoiceSystemAdapter.class);
        PubSubInvoiceSystemAdapter invoicePubSub = mock(PubSubInvoiceSystemAdapter.class);
        doThrow(new PubSubPublishException("timeout", null)).when(invoicePubSub).sendProjectInfo(client);
        new DualInvoiceSystemAdapter(invoiceJms, invoicePubSub).sendProjectInfo(client);
        verify(invoiceJms).sendProjectInfo(client);

        NotificationAdapter notificationJms = mock(NotificationAdapter.class);
        PubSubNotificationAdapter notificationPubSub = mock(PubSubNotificationAdapter.class);
        doThrow(new PubSubPublishException("timeout", null)).when(notificationPubSub).broadcastUpdates(client);
        new DualNotificationAdapter(notificationJms, notificationPubSub).broadcastUpdates(client);
        verify(notificationJms).broadcastUpdates(client);
    }

    @Test
    public void everyUnconfirmedPubSubCopyIsRecordedOnTheGateLogger() throws Exception {
        PubSubPublishException timeout = new PubSubPublishException("timeout", null);
        PayrollSystemAdapter payrollJms = mock(PayrollSystemAdapter.class);
        PubSubPayrollSystemAdapter payrollPubSub = mock(PubSubPayrollSystemAdapter.class);
        doThrow(timeout).when(payrollPubSub).sendEmployeeInfo(employee);
        InvoiceSystemAdapter invoiceJms = mock(InvoiceSystemAdapter.class);
        PubSubInvoiceSystemAdapter invoicePubSub = mock(PubSubInvoiceSystemAdapter.class);
        doThrow(timeout).when(invoicePubSub).sendProjectInfo(client);
        NotificationAdapter notificationJms = mock(NotificationAdapter.class);
        PubSubNotificationAdapter notificationPubSub = mock(PubSubNotificationAdapter.class);
        doThrow(timeout).when(notificationPubSub).broadcastUpdates(client);

        new DualPayrollSystemAdapter(payrollJms, payrollPubSub).sendEmployeeInfo(employee);
        new DualPayrollSystemAdapter(payrollJms, payrollPubSub).sendEmployeeInfo(employee);
        new DualInvoiceSystemAdapter(invoiceJms, invoicePubSub).sendProjectInfo(client);
        new DualNotificationAdapter(notificationJms, notificationPubSub).broadcastUpdates(client);

        assertEquals(List.of(
            Map.of("port", "payroll", "correlationId", "EmployeeId-42"),
            Map.of("port", "payroll", "correlationId", "EmployeeId-42"),
            Map.of("port", "invoice", "correlationId", "ClientID-9"),
            Map.of("port", "notification", "correlationId", "ClientDTO")),
            recorded.list.stream().map(DualAdaptersUTest::keyValues).collect(Collectors.toList()));
        assertTrue(confirmed.list.isEmpty());
        for (ILoggingEvent event : recorded.list) {
            assertEquals(Level.ERROR, event.getLevel());
            assertTrue(event.getFormattedMessage().contains(DualPublishOutcomes.MESSAGE));
            assertEquals("timeout", event.getThrowableProxy().getMessage());
            CloudLoggingJsonEncoder encoder = new CloudLoggingJsonEncoder();
            encoder.setWithFormattedMessage(true);
            encoder.setWithMessage(false);
            encoder.setWithArguments(false);
            JsonNode json = new ObjectMapper().readTree(encoder.encode(event));
            assertEquals("ERROR", json.path("severity").asText());
            assertEquals(DualPublishOutcomes.LOGGER_NAME, json.path("loggerName").asText());
            assertTrue(json.path("formattedMessage").asText().contains(DualPublishOutcomes.MESSAGE));
        }
    }

    @Test
    public void pubSubErrorsAfterActiveMqAreRecordedAndDoNotFailTheCaller() {
        PayrollSystemAdapter jms = mock(PayrollSystemAdapter.class);
        PubSubPayrollSystemAdapter pubSub = mock(PubSubPayrollSystemAdapter.class);
        doThrow(new NoClassDefFoundError("io/grpc/Channel")).when(pubSub).sendEmployeeInfo(employee);
        new DualPayrollSystemAdapter(jms, pubSub).sendEmployeeInfo(employee);
        verify(jms).sendEmployeeInfo(employee);
        assertEquals(1, recorded.list.size());
    }

    @Test
    public void wrappedVirtualMachineErrorsStillPropagate() {
        InvoiceSystemAdapter jms = mock(InvoiceSystemAdapter.class);
        PubSubInvoiceSystemAdapter pubSub = mock(PubSubInvoiceSystemAdapter.class);
        OutOfMemoryError oom = new OutOfMemoryError("heap");
        doThrow(new PubSubPublishException("Failed to publish", oom)).when(pubSub).sendProjectInfo(client);
        assertSame(oom, assertThrows(OutOfMemoryError.class,
            () -> new DualInvoiceSystemAdapter(jms, pubSub).sendProjectInfo(client)));
        assertEquals(1, recorded.list.size());
    }

    @Test
    public void virtualMachineErrorsAreRecordedBeforeTheyPropagate() {
        InvoiceSystemAdapter jms = mock(InvoiceSystemAdapter.class);
        PubSubInvoiceSystemAdapter pubSub = mock(PubSubInvoiceSystemAdapter.class);
        OutOfMemoryError oom = new OutOfMemoryError("heap");
        doThrow(oom).when(pubSub).sendProjectInfo(client);
        assertSame(oom, assertThrows(OutOfMemoryError.class,
            () -> new DualInvoiceSystemAdapter(jms, pubSub).sendProjectInfo(client)));
        assertEquals(1, recorded.list.size());
    }

    @Test
    public void confirmedPubSubCopiesAreRecordedAsConfirmedOnly() {
        new DualPayrollSystemAdapter(mock(PayrollSystemAdapter.class), mock(PubSubPayrollSystemAdapter.class))
            .sendEmployeeInfo(employee);
        new DualInvoiceSystemAdapter(mock(InvoiceSystemAdapter.class), mock(PubSubInvoiceSystemAdapter.class))
            .sendProjectInfo(client);
        new DualNotificationAdapter(mock(NotificationAdapter.class), mock(PubSubNotificationAdapter.class))
            .broadcastUpdates(client);
        assertTrue(recorded.list.isEmpty());
        assertEquals(List.of(
            Map.of("port", "payroll", "correlationId", "EmployeeId-42"),
            Map.of("port", "invoice", "correlationId", "ClientID-9"),
            Map.of("port", "notification", "correlationId", "ClientDTO")),
            confirmed.list.stream().map(DualAdaptersUTest::keyValues).collect(Collectors.toList()));
        for (ILoggingEvent event : confirmed.list) {
            assertEquals(Level.INFO, event.getLevel());
            assertTrue(event.getFormattedMessage().contains(DualPublishOutcomes.CONFIRMED_MESSAGE));
        }
    }

    private static Map<String, Object> keyValues(ILoggingEvent event) {
        return event.getKeyValuePairs().stream().collect(Collectors.toMap(kv -> kv.key, kv -> kv.value));
    }

    @Test
    public void failuresStayLoggedWhenLogLevelTurnsTheRootOff() throws Exception {
        ch.qos.logback.classic.LoggerContext context = new ch.qos.logback.classic.LoggerContext();
        context.putProperty("LOG_LEVEL", "OFF");
        ch.qos.logback.classic.joran.JoranConfigurator configurator = new ch.qos.logback.classic.joran.JoranConfigurator();
        configurator.setContext(context);
        configurator.doConfigure(getClass().getResource("/logback.xml"));
        assertEquals(Level.OFF, context.getLogger(Logger.ROOT_LOGGER_NAME).getLevel());
        assertTrue(context.getLogger(DualPublishOutcomes.LOGGER_NAME).isErrorEnabled());
        assertTrue(context.getLogger(DualPublishOutcomes.LOGGER_NAME).isAdditive());
        assertTrue(context.getLogger(DualPublishOutcomes.CONFIRMED_LOGGER_NAME).isInfoEnabled());
        assertTrue(context.getLogger(DualPublishOutcomes.CONFIRMED_LOGGER_NAME).isAdditive());
        context.stop();
    }
}
