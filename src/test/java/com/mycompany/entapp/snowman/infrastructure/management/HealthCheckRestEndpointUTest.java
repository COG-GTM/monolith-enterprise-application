/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.infrastructure.db.health.DBHealthCheck;
import com.mycompany.entapp.snowman.infrastructure.management.resource.StatusResource;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.sql.SQLTransientConnectionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class HealthCheckRestEndpointUTest {

    @Test
    public void testCheckStatus_databaseConnectionLost_returnsDown() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLTransientConnectionException("Connection is not available"));

        HealthCheck healthCheck = new HealthCheck();
        setField(healthCheck, "dbHealthCheck", new DBHealthCheck(dataSource));
        HealthCheckRestEndpoint classUnderTest = new HealthCheckRestEndpoint();
        setField(classUnderTest, "healthCheck", healthCheck);

        ResponseEntity<StatusResource> response = classUnderTest.checkStatus();

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("DOWN", response.getBody().getStatus());
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
