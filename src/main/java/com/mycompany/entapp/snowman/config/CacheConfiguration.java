package com.mycompany.entapp.snowman.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfiguration {

    @Bean
    CaffeineCacheManager cacheManager() {
        var manager = new CaffeineCacheManager("clientFindCache");
        manager.setCacheSpecification("maximumSize=10000,expireAfterAccess=300s,expireAfterWrite=600s");
        return manager;
    }
}
