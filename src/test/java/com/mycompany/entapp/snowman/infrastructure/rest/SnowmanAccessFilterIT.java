package com.mycompany.entapp.snowman.infrastructure.rest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.HttpHeaders.WWW_AUTHENTICATE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SnowmanAccessFilterIT extends MockMvcIntegrationTest {

    @Autowired
    CacheManager cacheManager;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"malformed", "test.invalid.token"})
    void missingOrInvalidBearerGetsChallenge(String token) throws Exception {
        var request = get("/app/info");
        if (token != null) {
            authorize(request, token);
        }
        mvc.perform(request)
            .andExpect(status().isUnauthorized())
            .andExpect(header().string(WWW_AUTHENTICATE, "Bearer"))
            .andExpect(header().string(CACHE_CONTROL, "no-store"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    void verifiedButUnlistedSubjectCannotReadStatus() throws Exception {
        mvc.perform(authorize(get("/app/info"), UNLISTED))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist(WWW_AUTHENTICATE));
    }

    @Test
    void operatorReadsStatusFromTheMigratedDatabase() throws Exception {
        mvc.perform(authorize(get("/app/info"), OPERATOR))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value("1.0.0"));
        mvc.perform(authorize(get("/health"), OPERATOR))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void operatorCannotReadPrivilegedResources() throws Exception {
        mvc.perform(authorize(get("/user/{userId}", 71), OPERATOR))
            .andExpect(status().isForbidden());
    }

    @Test
    void onlyAdministratorCanClearTheClientCache() throws Exception {
        var cache = cacheManager.getCache("clientFindCache");
        assertNotNull(cache);
        cache.put("access-test", "cached");
        try {
            mvc.perform(authorize(post("/cache/clientFindCache/clear"), OPERATOR))
                .andExpect(status().isForbidden());
            assertNotNull(cache.get("access-test"));

            mvc.perform(authorize(post("/cache/clientFindCache/clear"), ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusCode").value(200))
                .andExpect(jsonPath("$.description").value("clientFindCache have been cleared"));
            assertNull(cache.get("access-test"));
        } finally {
            cache.evict("access-test");
        }
    }
}
