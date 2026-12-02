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
        for (String profile : context.getEnvironment().getActiveProfiles()) {
            if (profile.startsWith("messaging-") && !provider.profiles().contains(profile)) {
                throw new IllegalStateException("Active profile " + profile + " conflicts with "
                    + MessagingProvider.PROPERTY + "=" + provider.name().toLowerCase() + "; select the transport with "
                    + MessagingProvider.PROPERTY + " only");
            }
        }
        provider.profiles().forEach(context.getEnvironment()::addActiveProfile);
        LOGGER.info("Messaging provider: {}", provider.name().toLowerCase());
    }
}
