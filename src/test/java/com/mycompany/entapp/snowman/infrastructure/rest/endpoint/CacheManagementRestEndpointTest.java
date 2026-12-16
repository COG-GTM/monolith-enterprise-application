package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.application.cache.impl.ClientCacheServiceImpl;
import com.mycompany.entapp.snowman.config.CacheConfig;
import com.mycompany.entapp.snowman.infrastructure.cache.impl.ClientCacheAdapter;
import com.mycompany.entapp.snowman.infrastructure.management.CacheManagementRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.SmokeAccessFixture;
import jakarta.servlet.DispatcherType;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.DelegatingWebMvcConfiguration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CacheManagementRestEndpointTest {

    @Test
    void onlyKnownCacheNameClearsClientEntries() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.register(DelegatingWebMvcConfiguration.class, CacheConfig.class, ClientCacheAdapter.class,
                    ClientCacheServiceImpl.class, CacheManagementRestEndpoint.class);

            var server = new Server();
            var connector = new ServerConnector(server);
            connector.setHost("127.0.0.1");
            server.addConnector(connector);
            var web = new ServletContextHandler("/");
            web.addFilter(new FilterHolder(SmokeAccessFixture.filter()), "/*", EnumSet.of(DispatcherType.REQUEST));
            var servlet = new ServletHolder(new DispatcherServlet(context));
            servlet.setInitOrder(1);
            web.addServlet(servlet, "/");
            server.setHandler(web);

            try (var http = HttpClient.newHttpClient()) {
                server.start();
                var cache = context.getBean(CacheManager.class).getCache("clientFindCache");
                cache.put(1, "first client");
                cache.put(2, "second client");

                assertEquals(404, clearCache(http, connector.getLocalPort(), "unknown"));
                assertEquals("first client", cache.get(1, String.class));
                assertEquals("second client", cache.get(2, String.class));

                assertEquals(200, clearCache(http, connector.getLocalPort(), "clientFindCache"));
                assertNull(cache.get(1));
                assertNull(cache.get(2));
            } finally {
                server.stop();
            }
        }
    }

    private static int clearCache(HttpClient http, int port, String cacheName) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/cache/" + cacheName + "/clear"))
                .header("Authorization", "Bearer local.synthetic.admin")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
