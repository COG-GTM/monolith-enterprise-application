/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.adapter;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.DomainEventDTO;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.command.ActiveMQTopic;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jms.core.JmsTemplate;
import org.mockito.Mockito;
import org.mockito.internal.util.reflection.Whitebox;
import org.springframework.jms.core.MessagePostProcessor;

import javax.jms.Connection;
import javax.jms.MessageConsumer;
import javax.jms.ObjectMessage;
import javax.jms.Session;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Publishes through a real ActiveMQ broker (embedded in-memory by default, or -Dsnowman.test.brokerUrl) and consumes from the topic.
 */
public class DomainEventAdapterUTest {

    private static final String BROKER_URL = System.getProperty("snowman.test.brokerUrl",
            "vm://domain-events-test?broker.persistent=false&broker.useJmx=false");
    private static final String TOPIC = "snowman-domain-events-topic";

    private ActiveMQConnectionFactory connectionFactory;
    private Connection connection;
    private Session session;
    private DomainEventAdapter adapter;

    @Before
    public void setUp() throws Exception {
        connectionFactory = new ActiveMQConnectionFactory(BROKER_URL);
        connection = connectionFactory.createConnection();
        connection.start();
        session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);

        JmsTemplate jmsTemplate = new JmsTemplate(connectionFactory);
        jmsTemplate.setDefaultDestination(new ActiveMQTopic(TOPIC));

        adapter = new DomainEventAdapter();
        Whitebox.setInternalState(adapter, "jmsTemplate", jmsTemplate);
        Whitebox.setInternalState(adapter, "taskExecutor", new SyncTaskExecutor());
    }

    @After
    public void tearDown() throws Exception {
        connection.close();
    }

    @Test
    public void publishSendsEventToDomainEventsTopic() throws Exception {
        MessageConsumer consumer = session.createConsumer(new ActiveMQTopic(TOPIC));
        Date occurredAt = new Date(1500000000000L);

        adapter.publish(new DomainEvent("employee", DomainEvent.Type.CREATED, 42, occurredAt));

        ObjectMessage message = (ObjectMessage) consumer.receive(5000);
        assertNotNull("no message received on " + TOPIC, message);
        assertEquals("employee-42", message.getJMSCorrelationID());
        assertEquals("employee", message.getStringProperty(DomainEventAdapter.CONTEXT_PROPERTY));
        assertEquals("CREATED", message.getStringProperty(DomainEventAdapter.EVENT_TYPE_PROPERTY));
        DomainEventDTO dto = (DomainEventDTO) message.getObject();
        assertEquals("employee", dto.getContext());
        assertEquals("CREATED", dto.getEventType());
        assertEquals(42, dto.getAggregateId());
        assertEquals(occurredAt, dto.getOccurredAt());
    }

    @Test
    public void consumersCanFilterEventsByContext() throws Exception {
        MessageConsumer projectConsumer = session.createConsumer(new ActiveMQTopic(TOPIC), "context = 'project'");

        adapter.publish(new DomainEvent("employee", DomainEvent.Type.UPDATED, 1));
        adapter.publish(new DomainEvent("project", DomainEvent.Type.DELETED, 7));

        ObjectMessage message = (ObjectMessage) projectConsumer.receive(5000);
        assertNotNull(message);
        assertEquals(7, ((DomainEventDTO) message.getObject()).getAggregateId());
        assertNull(projectConsumer.receive(500));
    }

    @Test
    public void publishDoesNotFailCallerWhenBrokerIsUnavailable() {
        JmsTemplate brokenTemplate = new JmsTemplate(new ActiveMQConnectionFactory("tcp://localhost:1"));
        brokenTemplate.setDefaultDestination(new ActiveMQTopic(TOPIC));
        Whitebox.setInternalState(adapter, "jmsTemplate", brokenTemplate);

        adapter.publish(new DomainEvent("client", DomainEvent.Type.CREATED, 1));
    }

    @Test
    public void publishDoesNothingWhenDisabled() throws Exception {
        MessageConsumer consumer = session.createConsumer(new ActiveMQTopic(TOPIC));
        Whitebox.setInternalState(adapter, "enabled", false);

        adapter.publish(new DomainEvent("user", DomainEvent.Type.DELETED, 3));

        assertNull(consumer.receive(500));
    }

    @Test
    public void publishDoesNotFailCallerWhenEventQueueIsFull() {
        Whitebox.setInternalState(adapter, "taskExecutor", new TaskExecutor() {
            @Override
            public void execute(Runnable task) {
                throw new TaskRejectedException("queue full");
            }
        });

        adapter.publish(new DomainEvent("user", DomainEvent.Type.DELETED, 3));
    }

    @Test
    public void publishDoesNotSendOnCallerThread() {
        final List<Runnable> deferred = new ArrayList<Runnable>();
        JmsTemplate template = Mockito.mock(JmsTemplate.class);
        Whitebox.setInternalState(adapter, "jmsTemplate", template);
        Whitebox.setInternalState(adapter, "taskExecutor", new TaskExecutor() {
            @Override
            public void execute(Runnable task) {
                deferred.add(task);
            }
        });

        adapter.publish(new DomainEvent("client", DomainEvent.Type.CREATED, 1));

        Mockito.verifyZeroInteractions(template);
        assertEquals(1, deferred.size());
        deferred.get(0).run();
        Mockito.verify(template).convertAndSend(Mockito.any(), Mockito.any(MessagePostProcessor.class));
    }
}
