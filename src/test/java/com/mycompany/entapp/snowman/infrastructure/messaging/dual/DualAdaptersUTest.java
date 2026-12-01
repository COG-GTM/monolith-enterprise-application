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
import org.junit.Test;
import org.mockito.InOrder;
import org.springframework.jms.UncategorizedJmsException;

import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class DualAdaptersUTest {

    private final EmployeeDTO employee = new EmployeeDTO();
    private final ClientDTO client = new ClientDTO();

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
}
