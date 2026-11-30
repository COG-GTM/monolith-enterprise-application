package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.apache.activemq.ActiveMQConnectionFactory;

public final class BrokerConnectionFactory {

    private BrokerConnectionFactory() {
    }

    public static ActiveMQConnectionFactory create(String brokerUrl, String username, String password) {
        return new ActiveMQConnectionFactory(username.isEmpty() ? null : username,
            password.isEmpty() ? null : password, brokerUrl);
    }
}
