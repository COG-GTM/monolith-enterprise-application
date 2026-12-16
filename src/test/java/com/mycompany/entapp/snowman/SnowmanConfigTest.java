package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import com.mycompany.entapp.snowman.config.CacheConfig;
import com.mycompany.entapp.snowman.config.MessagingConfig;
import com.mycompany.entapp.snowman.config.SchedulingConfig;
import com.mycompany.entapp.snowman.config.SnowmanApplicationConfig;
import com.mycompany.entapp.snowman.config.WebMvcConfig;
import com.mycompany.entapp.snowman.domain.service.ApplicationInfoService;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.AppInfoRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import com.mycompany.entapp.snowman.infrastructure.scheduling.ReportingSnapshotJob;
import jakarta.servlet.ServletContext;
import jakarta.validation.constraints.NotBlank;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.command.ActiveMQDestination;
import org.junit.jupiter.api.Test;
import org.quartz.JobDetail;
import org.quartz.Scheduler;
import org.quartz.SimpleTrigger;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.converter.xml.SourceHttpMessageConverter;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.util.AntPathMatcher;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SnowmanConfigTest {
    private static final Map<String, String> ENV = Map.of(
            "JDBC_URL", "jdbc:mysql://mysql/snowman",
            "JDBC_USERNAME", "fixture-user",
            "JDBC_PASSWORD", "fixture-password",
            "JMS_BROKER_URL", "tcp://test-broker:61618",
            "JMS_USERNAME", "test-broker-user",
            "CLIENT_SYSTEM_URL", "http://client-system:8080/client-system",
            "SNOWMAN_SCHEDULER_ENABLED", "false");

    @Test
    void cacheKeepsItsFixedNameAndEvictionPolicy() {
        try (var context = new AnnotationConfigApplicationContext(CacheConfig.class)) {
            var cacheManager = context.getBean("cacheManager", CaffeineCacheManager.class);
            assertEquals(Set.of("clientFindCache"), Set.copyOf(cacheManager.getCacheNames()));
            assertNull(cacheManager.getCache("unknown"));
            var cache = (CaffeineCache) cacheManager.getCache("clientFindCache");
            var policy = cache.getNativeCache().policy();
            assertEquals(10000, policy.eviction().orElseThrow().getMaximum());
            assertEquals(Duration.ofSeconds(300), policy.expireAfterAccess().orElseThrow().getExpiresAfter());
            assertEquals(Duration.ofSeconds(600), policy.expireAfterWrite().orElseThrow().getExpiresAfter());
        }
    }

    @Test
    void readinessGroupIncludesApplicationAvailabilityAndDatabaseHealth() throws Exception {
        var properties = applicationProperties()
                .bind("management.endpoint.health", HealthEndpointProperties.class).get();
        assertEquals(Set.of("readinessState", "snowmanDatabase"),
                properties.getGroup().get("readiness").getInclude());
    }

    @Test
    void openApiCachesDocumentsForOnlyOneLocale() throws Exception {
        var properties = applicationProperties().bind("springdoc", SpringDocConfigProperties.class).get();
        assertEquals(List.of("en"), properties.getAllowedLocales());
        assertFalse(properties.getCache().isDisabled());
    }

    private static Binder applicationProperties() throws Exception {
        var sources = new YamlPropertySourceLoader().load("snowman", new ClassPathResource("application.yml"));
        return new Binder(ConfigurationPropertySources.from(sources));
    }

    @Test
    void messagingUsesRuntimeBrokerAndTheNamedQueuesAndTopic() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            RuntimeSettings.load(ENV, null).configure(context);
            context.register(MessagingConfig.class);
            context.refresh();

            var broker = context.getBean("amqConnectionFactory", ActiveMQConnectionFactory.class);
            var connectionFactory = context.getBean("connectionFactory", CachingConnectionFactory.class);
            assertSame(broker, connectionFactory.getTargetConnectionFactory());
            assertEquals(ENV.get("JMS_BROKER_URL"), broker.getBrokerURL());
            assertEquals(ENV.get("JMS_USERNAME"), broker.getUserName());
            assertDestination(context, connectionFactory, "invoiceJmsTemplate", "invoiceSystemQueue",
                    "invoice-system-queue", true);
            assertDestination(context, connectionFactory, "payrollJmsTemplate", "payrollSystemQueue",
                    "payroll-system-queue", true);
            assertDestination(context, connectionFactory, "notificationJmsTemplate", "notificationTopic",
                    "notification-topic", false);
        }
    }

    @Test
    void disabledSchedulerStillRegistersTheDurableJobAndTrigger() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            RuntimeSettings.load(ENV, null).configure(context);
            var task = mock(ReportingSnapshotTask.class);
            context.registerBean("reportingSnapshotTask", ReportingSnapshotTask.class, () -> task);
            context.register(SchedulingConfig.class, PropertySourcesPlaceholderConfigurer.class);
            context.refresh();

            var scheduler = context.getBean("schedulerFactoryBean", Scheduler.class);
            var job = context.getBean("reportingSnapshotJob", JobDetail.class);
            var trigger = context.getBean("simpleTrigger", SimpleTrigger.class);
            assertFalse(scheduler.isStarted());
            assertEquals(ReportingSnapshotJob.class, job.getJobClass());
            assertTrue(job.isDurable());
            assertSame(task, job.getJobDataMap().get("reportingSnapshotTask"));
            assertEquals(job.getKey(), scheduler.getJobDetail(job.getKey()).getKey());
            assertEquals(job.getKey(), scheduler.getTrigger(trigger.getKey()).getJobKey());
            assertEquals(5000, trigger.getRepeatInterval());
        }
    }

    @Test
    void mvcPreservesLegacyPathMatchingValidationAndRestClientConverters() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            RuntimeSettings.load(ENV, null).configure(context);
            var servletContext = mock(ServletContext.class);
            when(servletContext.getInitParameterNames()).thenAnswer(invocation -> Collections.emptyEnumeration());
            when(servletContext.getAttributeNames()).thenAnswer(invocation -> Collections.emptyEnumeration());
            context.setServletContext(servletContext);
            context.register(WebMvcConfig.class, AppInfoRestEndpoint.class, WebFixtures.class);
            context.refresh();

            var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            assertNull(mapping.getPatternParser());
            assertSame(context.getBean("legacyPathMatcher", AntPathMatcher.class), mapping.getPathMatcher());
            var condition = mapping.getHandlerMethods().keySet().stream()
                    .filter(info -> info.getPatternValues().contains("/app/info")).findFirst().orElseThrow()
                    .getPatternsCondition();
            assertEquals(List.of("/app/info"), condition.getMatchingPatterns("/app/info"));
            assertEquals(List.of("/app/info/"), condition.getMatchingPatterns("/app/info/"));
            assertTrue(condition.getMatchingPatterns("/app/missing").isEmpty());

            var messageSource = context.getBean("messageSource", ResourceBundleMessageSource.class);
            assertEquals(Set.of("error"), messageSource.getBasenameSet());
            var validator = context.getBean("mvcValidator", LocalValidatorFactoryBean.class);
            assertEquals(Map.of("mvcValidator", validator), context.getBeansOfType(LocalValidatorFactoryBean.class));
            assertTrue(validator.validate(new ValidationFixture("valid")).isEmpty());
            assertEquals(1, validator.validate(new ValidationFixture("")).size());
            assertEquals(List.of(StringHttpMessageConverter.class, MappingJackson2HttpMessageConverter.class,
                            SourceHttpMessageConverter.class),
                    context.getBean(RestTemplate.class).getMessageConverters().stream().map(Object::getClass).toList());

            var mapper = context.getBean(RequestMappingHandlerAdapter.class).getMessageConverters().stream()
                    .filter(MappingJackson2HttpMessageConverter.class::isInstance)
                    .map(MappingJackson2HttpMessageConverter.class::cast)
                    .findFirst().orElseThrow().getObjectMapper();
            var project = new ProjectResource();
            project.setDateStarted(new Date(1489536000000L));
            project.setDateEnded(new Date(1489622400000L));
            var json = mapper.readTree(mapper.writeValueAsBytes(project));
            assertTrue(json.get("dateStarted").isIntegralNumber());
            assertTrue(json.get("dateEnded").isIntegralNumber());
            assertEquals(1489536000000L, json.get("dateStarted").longValue());
            assertEquals(1489622400000L, json.get("dateEnded").longValue());
        }
    }

    private static void assertDestination(AnnotationConfigApplicationContext context,
                                          CachingConnectionFactory connectionFactory, String templateName,
                                          String destinationBean, String destinationName, boolean queue) {
        var template = context.getBean(templateName, JmsTemplate.class);
        var destination = context.getBean(destinationBean, ActiveMQDestination.class);
        assertSame(connectionFactory, template.getConnectionFactory());
        assertSame(destination, template.getDefaultDestination());
        assertEquals(destinationName, destination.getPhysicalName());
        assertEquals(queue, destination.isQueue());
    }

    static class WebFixtures {
        @Bean
        static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
            return SnowmanApplicationConfig.propertySourcesPlaceholderConfigurer();
        }

        @Bean
        MessageSource messageSource() {
            return new SnowmanApplicationConfig().messageSource();
        }

        @Bean
        ApplicationInfoService applicationInfoService() {
            return mock(ApplicationInfoService.class);
        }
    }

    private record ValidationFixture(@NotBlank String text) {}
}
