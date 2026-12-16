package com.mycompany.entapp.snowman.infrastructure.rest;

import com.mycompany.entapp.snowman.EnterpriseApplication;
import com.mycompany.entapp.snowman.RuntimeSettings;
import jakarta.servlet.DispatcherType;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;

@SpringBootTest(classes = {EnterpriseApplication.class, MockMvcIntegrationTest.Fixtures.class})
@AutoConfigureMockMvc
@ActiveProfiles("integration-test")
abstract class MockMvcIntegrationTest {

    static final String ADMIN = "test.admin.token";
    static final String OPERATOR = "test.operator.token";
    static final String UNLISTED = "test.unlisted.token";

    @Autowired
    MockMvc mvc;

    static MockHttpServletRequestBuilder authorize(MockHttpServletRequestBuilder request, String token) {
        return request.header(AUTHORIZATION, "Bearer " + token);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {

        @Bean
        RuntimeSettings snowmanSettings(@Value("${spring.datasource.url}") String url,
                                        @Value("${spring.datasource.username}") String username) {
            if (!url.startsWith("jdbc:h2:mem:")) {
                throw new IllegalStateException("Snowman integration tests require an in-memory H2 datasource");
            }
            var settings = mock(RuntimeSettings.class);
            when(settings.dataSource()).thenReturn(new DriverManagerDataSource(url, username, ""));
            when(settings.brokerConnectionFactory()).thenReturn(new ActiveMQConnectionFactory("tcp://localhost:1"));
            return settings;
        }

        @Bean
        static BeanFactoryPostProcessor migrateBeforeHibernateValidation() {
            return factory -> factory.getBeanDefinition("sessionFactory").setDependsOn("liquibase");
        }

        @Bean
        FilterRegistrationBean<SnowmanAccessFilter> snowmanAccessFilterRegistration() {
            var filter = new SnowmanAccessFilter(token -> switch (token) {
                case ADMIN -> "1001";
                case OPERATOR -> "1002";
                case UNLISTED -> "1003";
                default -> null;
            }, Set.of("1002"), Set.of("1001"));
            var registration = new FilterRegistrationBean<>(filter);
            registration.addUrlPatterns("/*");
            registration.setDispatcherTypes(DispatcherType.REQUEST);
            return registration;
        }
    }
}
