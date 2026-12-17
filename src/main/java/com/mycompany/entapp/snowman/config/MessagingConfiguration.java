package com.mycompany.entapp.snowman.config;

import com.mycompany.entapp.snowman.RuntimeSettings;
import jakarta.jms.Destination;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.command.ActiveMQQueue;
import org.apache.activemq.command.ActiveMQTopic;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;

@Configuration(proxyBeanMethods = false)
public class MessagingConfiguration {

    @Bean
    ActiveMQConnectionFactory amqConnectionFactory(RuntimeSettings snowmanSettings) {
        return snowmanSettings.brokerConnectionFactory();
    }

    @Bean
    CachingConnectionFactory connectionFactory(ActiveMQConnectionFactory amqConnectionFactory) {
        return new CachingConnectionFactory(amqConnectionFactory);
    }

    @Bean
    ActiveMQQueue invoiceSystemQueue() {
        return new ActiveMQQueue("invoice-system-queue");
    }

    @Bean
    JmsTemplate invoiceJmsTemplate(CachingConnectionFactory connectionFactory,
                                   @Qualifier("invoiceSystemQueue") ActiveMQQueue destination) {
        return jmsTemplate(connectionFactory, destination);
    }

    @Bean
    ActiveMQQueue payrollSystemQueue() {
        return new ActiveMQQueue("payroll-system-queue");
    }

    @Bean
    JmsTemplate payrollJmsTemplate(CachingConnectionFactory connectionFactory,
                                   @Qualifier("payrollSystemQueue") ActiveMQQueue destination) {
        return jmsTemplate(connectionFactory, destination);
    }

    @Bean
    ActiveMQTopic notificationTopic() {
        return new ActiveMQTopic("notification-topic");
    }

    @Bean
    JmsTemplate notificationJmsTemplate(CachingConnectionFactory connectionFactory, ActiveMQTopic notificationTopic) {
        return jmsTemplate(connectionFactory, notificationTopic);
    }

    private static JmsTemplate jmsTemplate(CachingConnectionFactory connectionFactory, Destination destination) {
        var template = new JmsTemplate(connectionFactory);
        template.setDefaultDestination(destination);
        return template;
    }
}
