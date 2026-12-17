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

@Configuration(proxyBeanMethods = false)
public class ClientSystemConfiguration {

    @Bean
    RestTemplate restTemplate(@Value("${client.system.connectTimeout}") int connectTimeout,
                              @Value("${client.system.readTimeout}") int readTimeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        var template = new RestTemplate(factory);
        template.setMessageConverters(List.of(new StringHttpMessageConverter(),
                new MappingJackson2HttpMessageConverter(), new SourceHttpMessageConverter<>()));
        return template;
    }
}
