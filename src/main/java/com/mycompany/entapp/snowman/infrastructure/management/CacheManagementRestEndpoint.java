/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.cache.ClientCacheService;
import com.mycompany.entapp.snowman.infrastructure.rest.security.CloudRunIapFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/cache")
public class CacheManagementRestEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(CacheManagementRestEndpoint.class);

    private final ClientCacheService clientCacheService;
    private final IapIdentity iapIdentity;

    public CacheManagementRestEndpoint(ClientCacheService clientCacheService, IapIdentity iapIdentity) {
        this.clientCacheService = clientCacheService;
        this.iapIdentity = iapIdentity;
    }

    @PostMapping("/{cacheName}/clear")
    public ResponseEntity<CacheManagementResource> clearClientCache(@PathVariable String cacheName, HttpServletRequest request) {
        var caller = CloudRunIapFilter.verifiedCaller(request);
        if (caller == null) {
            caller = iapIdentity.authenticate(request.getHeader("X-Goog-IAP-JWT-Assertion"));
        }
        if (!caller.admin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String description = clientCacheService.clearCache()
            ? "Client lookup cache cleared"
            : "Client lookup cache is disabled; nothing to clear";
        LOGGER.info("{}", description);
        return ResponseEntity.ok(
            new CacheManagementResource(HttpStatus.OK.value(), description));
    }

    /**
     * Private inner class?
     */
    private class CacheManagementResource {
        private int statusCode;
        private String description;

        public CacheManagementResource(int statusCode, String description) {
            this.statusCode = statusCode;
            this.description = description;
        }

        public int getStatusCode() {
            return statusCode;
        }

        public void setStatusCode(int statusCode) {
            this.statusCode = statusCode;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
        }
    }
}
