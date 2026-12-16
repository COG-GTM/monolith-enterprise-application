package com.mycompany.entapp.snowman.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.xml.SourceHttpMessageConverter;
import org.springframework.web.client.RestTemplate;

import java.util.List;

@Configuration
public class RestClientConfig {

    @Bean
    public RestTemplate restTemplate(@Value("${client.system.connectTimeout}") int connectTimeout,
                                     @Value("${client.system.readTimeout}") int readTimeout) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        var restTemplate = new RestTemplate(List.of(new StringHttpMessageConverter(),
                new MappingJackson2HttpMessageConverter(), new SourceHttpMessageConverter<>()));
        restTemplate.setRequestFactory(requestFactory);
        return restTemplate;
    }
}
