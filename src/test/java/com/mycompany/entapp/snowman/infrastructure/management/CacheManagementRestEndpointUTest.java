package com.mycompany.entapp.snowman.infrastructure.management;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.cache.impl.ClientCacheServiceImpl;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.impl.ClientRepositoryImpl;
import com.mycompany.entapp.snowman.domain.service.UnsignedApiReadBudget;
import com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl;
import com.mycompany.entapp.snowman.infrastructure.cache.impl.ClientCacheAdapter;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import org.junit.Test;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.http.HttpClient;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class CacheManagementRestEndpointUTest {

    @Test
    public void reportsThatDisabledCacheWasNotCleared() throws Exception {
        try (AnnotationConfigApplicationContext context = cacheContext()) {
            IapIdentity identity = mock(IapIdentity.class);
            when(identity.authenticate("test-assertion")).thenReturn(new IapIdentity.Caller("test-admin", true));
            context.registerBean(IapIdentity.class, () -> identity);
            context.register(ClientCacheAdapter.class, ClientCacheServiceImpl.class, CacheManagementRestEndpoint.class);
            context.refresh();
            var cache = context.getBean(CacheManager.class).getCache("clientFindCache");
            assertNotNull(cache);
            cache.put(1, "not cached");
            assertNull(cache.get(1));
            String body = MockMvcBuilders.standaloneSetup(context.getBean(CacheManagementRestEndpoint.class)).build()
                .perform(post("/cache/clientFindCache/clear").header("X-Goog-IAP-JWT-Assertion", "test-assertion"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            JsonNode response = new ObjectMapper().readTree(body);
            assertEquals(200, response.path("statusCode").asInt());
            assertEquals("Client lookup cache is disabled; nothing to clear", response.path("description").asText());
        }
    }

    @Test
    public void repeatedClientLookupsHitTheDaoAndDoNotPopulateTheCache() {
        try (var context = cacheContext()) {
            var client = new Client();
            client.setProjects(Set.of(new Project()));
            var dao = mock(ClientDao.class);
            when(dao.getClient(1)).thenReturn(client);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lookup",
                Map.of("client.system.readTimeoutMs", "3000")));
            context.registerBean(ClientDao.class, () -> dao);
            context.registerBean(HttpClient.class, () -> mock(HttpClient.class));
            context.register(ClientRepositoryImpl.class, ClientServiceImpl.class, UnsignedApiReadBudget.class);
            context.refresh();

            var service = context.getBean(ClientServiceImpl.class);
            var cache = context.getBean(CacheManager.class).getCache("clientFindCache");
            assertNotNull(cache);
            assertSame(client, service.getClient(1));
            assertNull(cache.get(1));
            assertSame(client, service.getClient(1));
            assertNull(cache.get(1));
            verify(dao, times(2)).getClient(1);
        }
    }

    private static AnnotationConfigApplicationContext cacheContext() {
        var context = new AnnotationConfigApplicationContext();
        new XmlBeanDefinitionReader(context).loadBeanDefinitions("classpath:META-INF/application-context-cache.xml");
        return context;
    }
}
