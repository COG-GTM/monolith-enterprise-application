package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.InvoiceSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.InvoiceSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubInvoiceSystemAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Rollback-window adapter: ActiveMQ consumers stay authoritative, Pub/Sub receives a copy.
 * A JMS failure propagates and skips Pub/Sub; a Pub/Sub failure is logged and never fails the caller,
 * so a retry cannot duplicate the JMS message.
 */
@Component
@Primary
@Profile(MessagingProvider.BOTH_PROFILE)
public class DualInvoiceSystemAdapter implements InvoiceSystemPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(DualInvoiceSystemAdapter.class);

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
        } catch (RuntimeException e) {
            LOGGER.error("Client {} project info was delivered to ActiveMQ but not confirmed by Pub/Sub (a timed-out publish may still arrive)", clientDTO.getClientId(), e);
        }
    }
}
