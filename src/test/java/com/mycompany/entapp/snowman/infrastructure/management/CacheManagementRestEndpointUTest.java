package com.mycompany.entapp.snowman.infrastructure.management;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.cache.impl.ClientCacheServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.cache.impl.ClientCacheAdapter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class CacheManagementRestEndpointUTest {

    @Test
    public void reportsThatDisabledCacheWasNotCleared() throws Exception {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            IapIdentity identity = mock(IapIdentity.class);
            when(identity.authenticate("test-assertion")).thenReturn(new IapIdentity.Caller("test-admin", true));
            context.registerBean(IapIdentity.class, () -> identity);
            context.register(ClientCacheAdapter.class, ClientCacheServiceImpl.class, CacheManagementRestEndpoint.class);
            context.refresh();
            String body = MockMvcBuilders.standaloneSetup(context.getBean(CacheManagementRestEndpoint.class)).build()
                .perform(post("/cache/clientFindCache/clear").header("X-Goog-IAP-JWT-Assertion", "test-assertion"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            JsonNode response = new ObjectMapper().readTree(body);
            assertEquals(200, response.path("statusCode").asInt());
            assertEquals("Client lookup cache is disabled; nothing to clear", response.path("description").asText());
        }
    }
}
