package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.InvoiceSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubInvoiceSystemAdapter;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Rollback-window adapter: ActiveMQ consumers stay authoritative, Pub/Sub receives a copy.
 * A JMS failure propagates and skips Pub/Sub; a Pub/Sub failure is recorded by {@link DualPublishOutcomes}
 * and never fails the caller, so a retry cannot duplicate the JMS message.
 */
@Component
@Primary
@Profile(MessagingProvider.BOTH_PROFILE)
public class DualInvoiceSystemAdapter implements InvoiceSystemPort {

    private final InvoiceSystemAdapter jms;
    private final PubSubInvoiceSystemAdapter pubSub;

    public DualInvoiceSystemAdapter(InvoiceSystemAdapter jms, PubSubInvoiceSystemAdapter pubSub) {
        this.jms = jms;
        this.pubSub = pubSub;
    }

    @Override
    public void sendProjectInfo(ClientDTO clientDTO) {
        jms.sendProjectInfo(clientDTO);
        try {
            pubSub.sendProjectInfo(clientDTO);
        } catch (Throwable failure) {
            DualPublishOutcomes.record("invoice", "ClientID-" + clientDTO.getClientId(), failure);
            return;
        }
        DualPublishOutcomes.confirmed("invoice", "ClientID-" + clientDTO.getClientId());
    }
}
