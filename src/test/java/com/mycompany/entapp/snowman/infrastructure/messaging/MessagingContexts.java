package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.Map;

final class MessagingContexts {

    private MessagingContexts() {
    }

    static GenericXmlApplicationContext start(Map<String, Object> properties) {
        GenericXmlApplicationContext context = new GenericXmlApplicationContext();
        context.getEnvironment().getPropertySources()
            .addFirst(new org.springframework.core.env.MapPropertySource("test", properties));
        new MessagingProviderInitializer().initialize(context);
        context.load("classpath:messaging-wiring-context.xml");
        context.refresh();
        return context;
    }
}
