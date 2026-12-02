package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.mycompany.entapp.snowman.infrastructure.messaging.InvoiceSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@Profile(MessagingProvider.PUBSUB_PROFILE)
public class PubSubInvoiceSystemAdapter implements InvoiceSystemPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(PubSubInvoiceSystemAdapter.class);

    private final PubSubTopicPublisher publisher;

    public PubSubInvoiceSystemAdapter(@Qualifier("invoicePublisher") PubSubTopicPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public void sendProjectInfo(ClientDTO clientDTO) {
        String messageId = publisher.publish(clientDTO, Map.of("correlationId", "ClientID-" + clientDTO.getClientId()));
        LOGGER.info("Published client {} to {} as message {}", clientDTO.getClientId(), publisher.getTopicName(), messageId);
    }
}
