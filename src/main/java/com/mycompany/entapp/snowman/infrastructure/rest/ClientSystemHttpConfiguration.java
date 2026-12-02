package com.mycompany.entapp.snowman.infrastructure.rest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ClientSystemHttpConfiguration {

    public static void disableAutomaticRetries() {
        System.setProperty("jdk.httpclient.disableRetryConnect", "true");
        // JDK 17 also replays expired exchanges independently of connect retries.
        System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
    }

    @Bean
    HttpClient clientSystemHttpClient(@Value("${client.system.connectTimeoutMs}") long connectTimeoutMs) {
        disableAutomaticRetries();
        HttpClient.Builder builder = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER);
        if (connectTimeoutMs != 0) {
            builder.connectTimeout(Duration.ofMillis(connectTimeoutMs));
        }
        return builder.build();
    }
}
