package com.mycompany.entapp.snowman.infrastructure.rest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ClientSystemHttpConfiguration {

    @Bean
    HttpClient clientSystemHttpClient(@Value("${client.system.connectTimeoutMs}") long connectTimeoutMs) {
        HttpClient.Builder builder = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL);
        if (connectTimeoutMs != 0) {
            builder.connectTimeout(Duration.ofMillis(connectTimeoutMs));
        }
        return builder.build();
    }
}
