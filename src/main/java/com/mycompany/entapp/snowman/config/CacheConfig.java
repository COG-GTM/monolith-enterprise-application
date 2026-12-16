package com.mycompany.entapp.snowman.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableCaching
public class CacheConfig {

    @Bean
    public CaffeineCacheManager cacheManager() {
        var cacheManager = new CaffeineCacheManager("clientFindCache");
        cacheManager.setCacheSpecification("maximumSize=10000,expireAfterAccess=300s,expireAfterWrite=600s");
        return cacheManager;
    }
}
