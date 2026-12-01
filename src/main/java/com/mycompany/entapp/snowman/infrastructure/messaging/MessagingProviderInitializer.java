package com.mycompany.entapp.snowman.infrastructure.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

public class MessagingProviderInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final Logger LOGGER = LoggerFactory.getLogger(MessagingProviderInitializer.class);

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        MessagingProvider provider = MessagingProvider.resolve(
            context.getEnvironment().getProperty(MessagingProvider.PROPERTY));
        context.getEnvironment().addActiveProfile(provider.profile());
        LOGGER.info("Messaging provider: {}", provider.name().toLowerCase());
    }
}
