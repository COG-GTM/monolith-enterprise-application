/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import com.mycompany.entapp.snowman.infrastructure.management.resource.StatusResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthCheckRestEndpoint {

    private final String revision = servingRevision();

    @Autowired
    private HealthCheck healthCheck;

    private static String servingRevision() {
        String service = System.getenv("K_SERVICE");
        String revision = System.getenv("K_REVISION");
        return service == null || service.isBlank() || revision == null || revision.isBlank() ? null : revision;
    }

    @RequestMapping(value = "/health", method = RequestMethod.GET)
    public ResponseEntity<StatusResource> checkStatus() {
        HealthStatus healthStatus = healthCheck.getHealthStatus();

        StatusResource statusResource = new StatusResource();
        statusResource.setStatus(healthStatus.getStatusString());
        if (revision != null) {
            statusResource.setRevision(revision);
        }

        HttpStatus httpStatus = healthStatus == HealthStatus.UP ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(httpStatus).body(statusResource);
    }
}
