package com.mycompany.entapp.snowman.infrastructure.management;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.cache.impl.ClientCacheServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.cache.impl.ClientCacheAdapter;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.junit.Assert.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class CacheManagementRestEndpointUTest {

    @Test
    public void reportsThatDisabledCacheWasNotCleared() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
                ClientCacheAdapter.class, ClientCacheServiceImpl.class, CacheManagementRestEndpoint.class)) {
            String body = MockMvcBuilders.standaloneSetup(context.getBean(CacheManagementRestEndpoint.class)).build()
                .perform(get("/cache/clientFindCache/clear"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            JsonNode response = new ObjectMapper().readTree(body);
            assertEquals(200, response.path("statusCode").asInt());
            assertEquals("Client lookup cache is disabled; nothing to clear", response.path("description").asText());
        }
    }
}
