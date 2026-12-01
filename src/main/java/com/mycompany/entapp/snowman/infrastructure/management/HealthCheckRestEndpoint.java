/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import com.mycompany.entapp.snowman.infrastructure.management.resource.StatusResource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthCheckRestEndpoint {

    private final HealthCheck healthCheck;
    private final String revision;

    public HealthCheckRestEndpoint(HealthCheck healthCheck, @Value("#{systemEnvironment['K_SERVICE'] ?: ''}") String service,
                                   @Value("#{systemEnvironment['K_REVISION'] ?: ''}") String revision) {
        this.healthCheck = healthCheck;
        this.revision = service.isBlank() ? "" : revision;
    }

    @RequestMapping(value = "/health", method = RequestMethod.GET)
    public ResponseEntity<StatusResource> checkStatus() {
        HealthStatus healthStatus = healthCheck.getHealthStatus();

        StatusResource statusResource = new StatusResource();
        statusResource.setStatus(healthStatus.getStatusString());
        if (!revision.isBlank()) {
            statusResource.setRevision(revision);
        }

        HttpStatus httpStatus = healthStatus == HealthStatus.UP ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(httpStatus).cacheControl(CacheControl.noStore()).body(statusResource);
    }
}
