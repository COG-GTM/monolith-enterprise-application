package com.mycompany.entapp.snowman.services.gateway;

import org.slf4j.MDC;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.cloud.gateway.server.mvc.config.GatewayMvcProperties;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter;
import org.springframework.cloud.gateway.server.mvc.handler.ProxyExchange;
import org.springframework.cloud.gateway.server.mvc.handler.RestClientProxyExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * Proxies through a RestClient without interceptors: any interceptor makes Spring buffer the whole
 * request body in memory before it is sent, so bodies are streamed to the upstream instead. The
 * correlation ID the shared interceptor would add is set by a header filter.
 */
@Configuration(proxyBeanMethods = false)
class GatewayProxy {
    // Same header and MDC key as service-commons CorrelationIdFilter.
    private static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final String CORRELATION_MDC_KEY = "correlationId";

    @Bean
    ProxyExchange streamingProxyExchange(ClientHttpRequestFactoryBuilder<?> factories,
                                         ClientHttpRequestFactorySettings settings,
                                         GatewayMvcProperties properties) {
        var client = RestClient.builder().requestFactory(factories.build(settings)).build();
        return new RestClientProxyExchange(client, properties);
    }

    @Bean
    FilterRegistrationBean<RawFormBodyFilter> rawFormBodyFilter() {
        var registration = new FilterRegistrationBean<>(new RawFormBodyFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    // CorrelationIdFilter already set the gateway's own X-Correlation-Id on the response.
    @Bean
    HttpHeadersFilter.ResponseHttpHeadersFilter dropUpstreamCorrelationId() {
        return (headers, response) -> {
            var copy = new HttpHeaders();
            copy.putAll(headers);
            copy.remove(CORRELATION_HEADER);
            return copy;
        };
    }

    @Bean
    HttpHeadersFilter.RequestHttpHeadersFilter correlationIdRequestHeader() {
        return (headers, request) -> {
            String id = MDC.get(CORRELATION_MDC_KEY);
            if (id != null) {
                headers.set(CORRELATION_HEADER, id);
            }
            return headers;
        };
    }
}
