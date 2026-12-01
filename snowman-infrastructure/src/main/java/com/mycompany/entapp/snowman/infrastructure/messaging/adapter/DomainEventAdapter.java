/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.adapter;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;
import com.mycompany.entapp.snowman.domain.event.DomainEventPublisher;
import com.mycompany.entapp.snowman.infrastructure.messaging.DomainEventPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.converter.DomainEventDTOConverter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.DomainEventDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.core.MessagePostProcessor;
import org.springframework.stereotype.Component;

import javax.jms.JMSException;
import javax.jms.Message;

/**
 * Sends domain events to the "snowman-domain-events-topic" ActiveMQ topic.
 * Sending happens on a separate executor so a slow or unavailable broker never blocks or fails the REST request.
 */
@Component
public class DomainEventAdapter implements DomainEventPublisher, DomainEventPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(DomainEventAdapter.class);

    public static final String CONTEXT_PROPERTY = "context";
    public static final String EVENT_TYPE_PROPERTY = "eventType";

    @Autowired
    @Qualifier("domainEventJmsTemplate")
    private JmsTemplate jmsTemplate;

    @Autowired
    @Qualifier("domainEventTaskExecutor")
    private TaskExecutor taskExecutor;

    @Value("${messaging.domainEvents.enabled:true}")
    private boolean enabled = true;

    @Override
    public void publish(DomainEvent event) {
        if (!enabled) {
            LOGGER.debug("Domain events disabled, not publishing {}", event);
            return;
        }
        final DomainEventDTO domainEventDTO = DomainEventDTOConverter.convertToDomainEventDTO(event);
        try {
            taskExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        sendDomainEvent(domainEventDTO);
                    } catch (RuntimeException e) {
                        LOGGER.warn("Could not publish domain event {}: {}", domainEventDTO, e.getMessage());
                    }
                }
            });
        } catch (TaskRejectedException e) {
            LOGGER.warn("Domain event queue full, dropping {}", domainEventDTO);
        }
    }

    @Override
    public void sendDomainEvent(final DomainEventDTO domainEventDTO) {
        LOGGER.info("Publishing domain event {}", domainEventDTO);
        jmsTemplate.convertAndSend(domainEventDTO, new MessagePostProcessor() {
            @Override
            public Message postProcessMessage(Message message) throws JMSException {
                message.setJMSCorrelationID(domainEventDTO.getContext() + "-" + domainEventDTO.getAggregateId());
                message.setStringProperty(CONTEXT_PROPERTY, domainEventDTO.getContext());
                message.setStringProperty(EVENT_TYPE_PROPERTY, domainEventDTO.getEventType());
                return message;
            }
        });
    }
}
