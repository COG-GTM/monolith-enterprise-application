package com.mycompany.entapp.snowman.config;

import com.mycompany.entapp.snowman.RuntimeSettings;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.command.ActiveMQQueue;
import org.apache.activemq.command.ActiveMQTopic;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;

@Configuration
public class MessagingConfig {

    @Bean
    public ActiveMQConnectionFactory amqConnectionFactory(RuntimeSettings snowmanSettings) {
        return snowmanSettings.brokerConnectionFactory();
    }

    @Bean
    public CachingConnectionFactory connectionFactory(ActiveMQConnectionFactory amqConnectionFactory) {
        return new CachingConnectionFactory(amqConnectionFactory);
    }

    @Bean
    public ActiveMQQueue invoiceSystemQueue() {
        return new ActiveMQQueue("invoice-system-queue");
    }

    @Bean
    public JmsTemplate invoiceJmsTemplate(CachingConnectionFactory connectionFactory,
                                          @Qualifier("invoiceSystemQueue") ActiveMQQueue invoiceSystemQueue) {
        var jmsTemplate = new JmsTemplate(connectionFactory);
        jmsTemplate.setDefaultDestination(invoiceSystemQueue);
        return jmsTemplate;
    }

    @Bean
    public ActiveMQQueue payrollSystemQueue() {
        return new ActiveMQQueue("payroll-system-queue");
    }

    @Bean
    public JmsTemplate payrollJmsTemplate(CachingConnectionFactory connectionFactory,
                                          @Qualifier("payrollSystemQueue") ActiveMQQueue payrollSystemQueue) {
        var jmsTemplate = new JmsTemplate(connectionFactory);
        jmsTemplate.setDefaultDestination(payrollSystemQueue);
        return jmsTemplate;
    }

    @Bean
    public ActiveMQTopic notificationTopic() {
        return new ActiveMQTopic("notification-topic");
    }

    @Bean
    public JmsTemplate notificationJmsTemplate(CachingConnectionFactory connectionFactory,
                                               ActiveMQTopic notificationTopic) {
        var jmsTemplate = new JmsTemplate(connectionFactory);
        jmsTemplate.setDefaultDestination(notificationTopic);
        return jmsTemplate;
    }
}
