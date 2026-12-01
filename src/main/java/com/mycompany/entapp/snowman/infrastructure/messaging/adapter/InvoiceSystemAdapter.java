/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.adapter;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.InvoiceSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.core.MessageCreator;
import org.springframework.stereotype.Component;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.ObjectMessage;
import jakarta.jms.Session;

@Component
@Profile({MessagingProvider.ACTIVEMQ_PROFILE, "!" + MessagingProvider.PUBSUB_PROFILE})
public class InvoiceSystemAdapter implements InvoiceSystemPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(InvoiceSystemAdapter.class);

    @Autowired
    @Qualifier("invoiceJmsTemplate")
    private JmsTemplate jmsTemplate;

    @Override
    public void sendProjectInfo(final ClientDTO clientDTO) {
        LOGGER.info("Sending client ID {} to Invoice System", clientDTO.getClientId());
        jmsTemplate.send(new MessageCreator() {
            @Override
            public Message createMessage(Session session) throws JMSException {
                ObjectMessage objectMessage = session.createObjectMessage(clientDTO);
                // EIP - correlate at the other end
                objectMessage.setJMSCorrelationID("ClientID-" + clientDTO.getClientId());
                return objectMessage;
            }
        });
    }

}
