package com.mycompany.entapp.snowman.infrastructure.management;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

public class HealthCheckRestEndpointUTest {

    @Test
    public void ignoresJvmPropertiesForCloudRunMetadata() throws Exception {
        MockHttpServletResponse response = requestHealth(HealthStatus.UP, Map.of(),
            Map.of("K_SERVICE", "snowman", "K_REVISION", "property-only"));

        assertEquals(200, response.getStatus());
        assertEquals(json("{\"status\":\"UP\"}"), json(response.getContentAsString()));
    }

    @Test
    public void reportsCloudRunRevisionForHealthyService() throws Exception {
        MockHttpServletResponse response = requestHealth(HealthStatus.UP,
            Map.of("K_SERVICE", "snowman", "K_REVISION", "snowman-00001"));

        assertEquals(200, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals(json("{\"status\":\"UP\",\"revision\":\"snowman-00001\"}"), json(response.getContentAsString()));
    }

    @Test
    public void preservesHealthResponseOutsideCloudRun() throws Exception {
        MockHttpServletResponse response = requestHealth(HealthStatus.UP, Map.of());

        assertEquals(200, response.getStatus());
        assertEquals(json("{\"status\":\"UP\"}"), json(response.getContentAsString()));
    }

    @Test
    public void omitsRevisionWhenOnlyKRevisionIsSet() throws Exception {
        MockHttpServletResponse response = requestHealth(HealthStatus.UP, Map.of("K_REVISION", "snowman-00001"));

        assertEquals(200, response.getStatus());
        assertEquals(json("{\"status\":\"UP\"}"), json(response.getContentAsString()));
    }

    @Test
    public void stillReturnsServiceUnavailableWhenHealthIsDown() throws Exception {
        MockHttpServletResponse response = requestHealth(HealthStatus.DOWN,
            Map.of("K_SERVICE", "snowman", "K_REVISION", "snowman-00001"));

        assertEquals(503, response.getStatus());
        assertEquals(json("{\"status\":\"DOWN\",\"revision\":\"snowman-00001\"}"), json(response.getContentAsString()));
    }

    private MockHttpServletResponse requestHealth(HealthStatus status, Map<String, Object> environment) throws Exception {
        return requestHealth(status, environment, Map.of());
    }

    private MockHttpServletResponse requestHealth(HealthStatus status, Map<String, Object> environment,
                                                   Map<String, Object> properties) throws Exception {
        HealthCheck healthCheck = mock(HealthCheck.class);
        when(healthCheck.getHealthStatus()).thenReturn(status);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(new StandardEnvironment() {
                @Override
                public Map<String, Object> getSystemEnvironment() {
                    return environment;
                }
            });
            context.getEnvironment().getPropertySources().replace("systemProperties",
                new MapPropertySource("systemProperties", properties));
            context.getBeanFactory().registerSingleton("healthCheck", healthCheck);
            context.register(HealthCheckRestEndpoint.class);
            context.refresh();
            return MockMvcBuilders.standaloneSetup(context.getBean(HealthCheckRestEndpoint.class)).build()
                .perform(get("/health")).andReturn().getResponse();
        }
    }

    private JsonNode json(String body) throws Exception {
        return new ObjectMapper().readTree(body);
    }
}
