package com.mycompany.entapp.snowman.infrastructure.rest.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.cache.ClientCacheService;
import com.mycompany.entapp.snowman.domain.model.AppInfo;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Employee;
import com.mycompany.entapp.snowman.domain.model.EmployeeRole;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.domain.service.ApplicationInfoService;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.EmployeeService;
import com.mycompany.entapp.snowman.domain.service.ProjectService;
import com.mycompany.entapp.snowman.domain.service.UnsignedApiReadBudget;
import com.mycompany.entapp.snowman.domain.service.UserService;
import com.mycompany.entapp.snowman.infrastructure.management.CacheManagementRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.AppInfoRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.EmployeeRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ProjectRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class UserHttpUTest {

    private static final String ASSERTION_HEADER = "X-Goog-IAP-JWT-Assertion";
    private static final String AUDIENCE = "/projects/123/global/backendServices/456";
    private static final String DC_AUDIENCE = "/projects/123/global/backendServices/789";
    private static final String DC_VERIFICATION_AUDIENCE = "/projects/123/global/backendServices/987";
    private static final String ISSUER = "https://cloud.google.com/iap";
    private static final String OWNER = "owner@example.test";
    private static final String OWNER_SUBJECT = "accounts.google.com:1001";
    private static final String ADMIN_SUBJECT = "accounts.google.com:1002";
    private static final String OTHER_SUBJECT = "accounts.google.com:1003";

    private final UserService service = mock(UserService.class);
    private final ClientCacheService cacheService = mock(ClientCacheService.class);
    private final ClientService clientService = mock(ClientService.class);
    private final EmployeeService employeeService = mock(EmployeeService.class);
    private final ProjectService projectService = mock(ProjectService.class);
    private MockMvc mvc;
    private ECKey signingKey;

    @Before
    public void setUp() throws JOSEException {
        signingKey = new ECKeyGenerator(Curve.P_256).keyID("test-key").generate();
        mvc = userMvc(AUDIENCE);
        User user = new User();
        user.setUserId(1);
        user.setEmail(OWNER);
        user.setIapSubject(OWNER_SUBJECT);
        user.setPassword("never-serialize-this");
        when(service.findUser("1")).thenReturn(user);
    }

    private MockMvc userMvc(String audiences) {
        return userMvc(audiences, UserOwnership.resolve(null, null));
    }

    private MockMvc userMvc(String audiences, boolean enforced) {
        IapIdentity identity = new IapIdentity(audiences, ADMIN_SUBJECT,
            new ImmutableJWKSet<>(new JWKSet(signingKey.toPublicJWK())));
        return MockMvcBuilders.standaloneSetup(new UserRestEndpoint(service), new CacheManagementRestEndpoint(cacheService, identity))
            .addFilters(new PasswordQueryFilter(), new RequestBodyLimitFilter())
            .addInterceptors(new UserIapInterceptor(identity, enforced), new RequestBodyLimitFilter.Enforce()).build();
    }

    private MockMvc resourceMvc(boolean enforced, boolean cloudRun) {
        return resourceMvc(enforced, cloudRun, new UnsignedApiReadBudget(4, 10), null);
    }

    private MockMvc resourceMvc(boolean enforced, boolean cloudRun, UnsignedApiReadBudget budget,
            ApplicationInfoService appInfoService) {
        return resourceMvc(enforced, cloudRun, budget, appInfoService, "", false);
    }

    private MockMvc resourceMvc(boolean enforced, boolean cloudRun, UnsignedApiReadBudget budget,
            ApplicationInfoService appInfoService, String allowedWriteOrigins, boolean loopbackProxy) {
        var identity = new IapIdentity(AUDIENCE + ", " + DC_VERIFICATION_AUDIENCE, ADMIN_SUBJECT,
            new ImmutableJWKSet<>(new JWKSet(signingKey.toPublicJWK())));
        var clientEndpoint = new ClientRestEndpoint();
        var employeeEndpoint = new EmployeeRestEndpoint();
        var projectEndpoint = new ProjectRestEndpoint();
        var appInfoEndpoint = new AppInfoRestEndpoint();
        ReflectionTestUtils.setField(appInfoEndpoint, "applicationInfoService", appInfoService);
        ReflectionTestUtils.setField(clientEndpoint, "clientService", clientService);
        ReflectionTestUtils.setField(employeeEndpoint, "employeeService", employeeService);
        ReflectionTestUtils.setField(projectEndpoint, "projectService", projectService);
        var builder = appInfoService == null
            ? MockMvcBuilders.standaloneSetup(clientEndpoint, projectEndpoint, employeeEndpoint)
            : MockMvcBuilders.standaloneSetup(clientEndpoint, projectEndpoint, employeeEndpoint, appInfoEndpoint);
        builder.addFilters(new CloudRunIapFilter(cloudRun ? identity : null,
            AUDIENCE + ", https://verification.example.test:8443/iap", allowedWriteOrigins, loopbackProxy));
        return builder.addFilters(new RequestBodyLimitFilter())
            .addInterceptors(new RequestBodyLimitFilter.RejectUnexpectedBody(),
                new UserIapInterceptor(identity, enforced, budget, cloudRun), new RequestBodyLimitFilter.Enforce()).build();
    }

    private static List<Supplier<MockHttpServletRequestBuilder>> resourceWrites() {
        String client = "{\"clientId\":1,\"clientName\":\"fixture\",\"projects\":[]}";
        return List.of(
            () -> post("/client/new").contentType(MediaType.APPLICATION_JSON).content(client),
            () -> post("/client/update").contentType(MediaType.APPLICATION_JSON).content(client),
            () -> delete("/client/1"),
            () -> post("/project/create").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("title=fixture"),
            () -> post("/project/update").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("projectId=1&title=fixture"),
            () -> delete("/project/1/delete"),
            () -> post("/employee/create").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("firstName=fixture"),
            () -> post("/employee/update").contentType(MediaType.APPLICATION_FORM_URLENCODED).content("employeeId=1&firstName=fixture"),
            () -> delete("/employee/1/delete"));
    }

    @Test
    public void clientProjectAndEmployeeWritesRequireValidIapForEitherAudienceInEveryMode() throws Exception {
        var cloudRun = resourceMvc(UserOwnership.resolve("true", "cloud-service"), true);
        var dc = resourceMvc(UserOwnership.resolve("false", null), false);
        var wrongKey = new ECKeyGenerator(Curve.P_256).keyID(signingKey.getKeyID()).generate();
        String wrongSignature = assertion(OWNER, AUDIENCE, ISSUER, Instant.now(), wrongKey);
        String wrongAudience = assertion(OWNER, DC_AUDIENCE, ISSUER, Instant.now(), signingKey);
        for (var app : List.of(cloudRun, dc)) {
            for (var write : resourceWrites()) {
                app.perform(write.get()).andExpect(status().isUnauthorized());
                for (String token : List.of("invalid", wrongSignature, wrongAudience)) {
                    app.perform(write.get().header(ASSERTION_HEADER, token)).andExpect(status().isUnauthorized());
                }
            }
        }
        verifyNoInteractions(clientService, projectService, employeeService);

        for (String audience : List.of(AUDIENCE, DC_VERIFICATION_AUDIENCE)) {
            String nonAdmin = assertion(OTHER_SUBJECT, "writer@example.test", audience, ISSUER, Instant.now(), signingKey);
            for (var app : List.of(cloudRun, dc)) {
                for (var write : resourceWrites()) {
                    app.perform(write.get().header(ASSERTION_HEADER, nonAdmin)).andExpect(status().isOk());
                }
            }
        }
        verify(clientService, times(4)).createClient(any(Client.class));
        verify(clientService, times(4)).updateClient(any(Client.class));
        verify(clientService, times(4)).deleteClient(1);
        verify(projectService, times(4)).createProject(any(Project.class));
        verify(projectService, times(4)).updateProject(any(Project.class));
        verify(projectService, times(4)).deleteProject(1);
        verify(employeeService, times(4)).createEmployee(any(Employee.class));
        verify(employeeService, times(4)).updateEmployee(any(Employee.class));
        verify(employeeService, times(4)).deleteEmployee(1);
    }

    @Test
    public void crossOriginIapWritesAreForbiddenButSameOriginAndProgrammaticWritesWork() throws Exception {
        String jwt = assertion(OWNER);
        for (var app : List.of(resourceMvc(true, true), resourceMvc(true, false))) {
            for (var write : resourceWrites()) {
                for (String site : List.of("cross-site", "same-site")) {
                    app.perform(write.get().header(ASSERTION_HEADER, jwt).header("Sec-Fetch-Site", site))
                        .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"))
                        .andExpect(header().string("Vary", ASSERTION_HEADER));
                }
            }
            app.perform(delete("/client/1").header("Sec-Fetch-Site", "cross-site"))
                .andExpect(status().isUnauthorized()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Vary", ASSERTION_HEADER));
        }
        verifyNoInteractions(clientService, projectService, employeeService);
        var app = resourceMvc(true, true);
        app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt).header("Sec-Fetch-Site", "same-origin"))
            .andExpect(status().isOk());
        app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)).andExpect(status().isOk());
        app.perform(get("/unknown").header(ASSERTION_HEADER, jwt).header("Sec-Fetch-Site", "cross-site"))
            .andExpect(status().isNotFound());
        app.perform(head("/unknown").header(ASSERTION_HEADER, jwt).header("Sec-Fetch-Site", "same-site"))
            .andExpect(status().isNotFound());
        verify(clientService, times(2)).deleteClient(1);
    }

    @Test
    public void originAndRefererFallbackAppliesToSignedWritesInBothModes() throws Exception {
        String jwt = assertion(OWNER);
        for (var app : List.of(resourceMvc(true, true), resourceMvc(false, false))) {
            for (String origin : List.of("https://evil.test", "http://localhost:81", "null",
                    "https://verification.example.test", "http://localhost/path", "https:opaque")) {
                app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt).header("Origin", origin)
                        .header("Referer", "http://localhost/"))
                    .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"));
            }
            app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)
                    .header("Referer", "https://evil.test/path"))
                .andExpect(status().isForbidden());
        }
        verifyNoInteractions(clientService);
        for (var app : List.of(resourceMvc(true, true), resourceMvc(false, false))) {
            app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt).header("Origin", "http://LOCALHOST:80"))
                .andExpect(status().isOk());
            app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)
                    .header("Origin", "https://verification.example.test:8443"))
                .andExpect(status().isOk());
            app.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)
                    .header("Referer", "http://localhost/form?draft=1"))
                .andExpect(status().isOk());
        }
        verify(clientService, times(6)).deleteClient(1);
    }

    @Test
    public void tlsForwardingUsesThePublicOriginOnlyFromTrustedSources() throws Exception {
        String jwt = assertion(OWNER);
        var budget = new UnsignedApiReadBudget(4, 10);
        var cloud = resourceMvc(true, true, budget, null, "https://predns.example.test", false);
        var dc = resourceMvc(false, false, budget, null, "", true);
        var directDc = resourceMvc(false, false);
        String host = "api.example.test";
        String origin = "https://" + host;
        for (var app : List.of(cloud, dc)) {
            app.perform(delete("/client/1").with(request -> {
                request.setServerName(host);
                request.setRemoteAddr("127.0.0.1");
                return request;
            }).header(ASSERTION_HEADER, jwt).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", host).header("Origin", origin)).andExpect(status().isOk());
            app.perform(delete("/client/1").with(request -> {
                request.setServerName(host);
                request.setRemoteAddr("127.0.0.1");
                return request;
            }).header(ASSERTION_HEADER, jwt).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", host).header("Origin", "https://foreign.example.test"))
                .andExpect(status().isForbidden());
        }
        cloud.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)
            .header("Origin", "https://predns.example.test")).andExpect(status().isOk());
        for (String site : List.of("same-site", "cross-site")) {
            cloud.perform(delete("/client/1").header(ASSERTION_HEADER, jwt)
                .header("Origin", "https://predns.example.test").header("Sec-Fetch-Site", site))
                .andExpect(status().isForbidden());
        }
        cloud.perform(delete("/client/1").header(ASSERTION_HEADER, jwt).header("X-Forwarded-Proto", "https")
            .header("X-Forwarded-Host", host).header("Origin", origin)).andExpect(status().isForbidden());
        for (var entry : List.of(Map.entry(dc, "192.0.2.8"), Map.entry(directDc, "127.0.0.1"))) {
            entry.getKey().perform(delete("/client/1").with(request -> {
                request.setRemoteAddr(entry.getValue());
                return request;
            }).header(ASSERTION_HEADER, jwt).header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", host).header("Origin", origin)).andExpect(status().isForbidden());
        }
        verify(clientService, times(3)).deleteClient(1);
    }

    @Test
    public void dcProjectReadsDoNotRequireAnIapAssertion() throws Exception {
        var app = resourceMvc(true, false);
        when(projectService.getProject(1)).thenReturn(new Project());
        app.perform(get("/project/1")).andExpect(status().isOk());
        app.perform(head("/project/1")).andExpect(status().isOk());
        app.perform(get("/project/1").header(ASSERTION_HEADER, "invalid")).andExpect(status().isOk());
    }

    @Test
    public void dcClientReadsRequireValidIapRegardlessOfOwnershipMode() throws Exception {
        var localWithProject = new Client();
        localWithProject.setId(2);
        localWithProject.setClientName("Local");
        var localProject = new Project();
        localProject.setId(2);
        localProject.setProjectTitle("Local project");
        localWithProject.setProjects(Set.of(localProject));
        var enriched = new Client();
        enriched.setId(1);
        enriched.setClientName("Fixture");
        var upstream = new Project();
        upstream.setId(42);
        upstream.setProjectTitle("Upstream");
        enriched.setProjects(Set.of(upstream));
        when(clientService.getClient(1, OTHER_SUBJECT)).thenReturn(enriched);
        when(clientService.getClient(2, OTHER_SUBJECT)).thenReturn(localWithProject);
        String path = "/client/1";
        var mapper = new ObjectMapper();
        String wrongAudience = assertion(OWNER, DC_AUDIENCE, ISSUER, Instant.now(), signingKey);
        var apps = List.of(resourceMvc(true, false), resourceMvc(false, false));
        for (var app : apps) {
            for (String clientPath : List.of(path, "/client/2", "/client/999999")) {
                var unsigned = app.perform(get(clientPath)).andExpect(status().isUnauthorized())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Vary", ASSERTION_HEADER)).andReturn().getResponse();
                assertEquals("", unsigned.getContentAsString());
                app.perform(head(clientPath)).andExpect(status().isUnauthorized());
                app.perform(get(clientPath).header(ASSERTION_HEADER, wrongAudience)).andExpect(status().isUnauthorized());
                app.perform(get(clientPath).header(ASSERTION_HEADER, "invalid")).andExpect(status().isUnauthorized());
            }
            app.perform(head(path).header(ASSERTION_HEADER, "")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(clientService);

        String token = assertion(OTHER_SUBJECT, OWNER, DC_VERIFICATION_AUDIENCE, ISSUER, Instant.now(), signingKey);
        for (var app : apps) {
            var signed = app.perform(get(path).header(ASSERTION_HEADER, token)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Vary", ASSERTION_HEADER))
                .andReturn().getResponse();
            assertEquals("Upstream", mapper.readTree(signed.getContentAsString()).at("/projects/0/title").asText());
            var localResponse = app.perform(get("/client/2").header(ASSERTION_HEADER, token)).andExpect(status().isOk())
                .andReturn().getResponse();
            assertEquals("Local project", mapper.readTree(localResponse.getContentAsString()).at("/projects/0/title").asText());
            app.perform(head(path).header(ASSERTION_HEADER, token)).andExpect(status().isOk());
            app.perform(get("/client/999999").header(ASSERTION_HEADER, token)).andExpect(status().isNotFound());
        }
    }

    @Test
    public void unsignedDcProjectReadSharesTheAppInfoBudget() throws Exception {
        var budget = new UnsignedApiReadBudget(1, 10);
        var appInfo = mock(ApplicationInfoService.class);
        var app = resourceMvc(true, false, budget, appInfo);
        var project = new Project();
        var client = new Client();
        client.setProjects(Set.of(project));
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(projectService.getProject(1)).thenAnswer(invocation -> {
            held.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return project;
        });
        when(projectService.getProject(2)).thenReturn(project);
        when(clientService.getClient(1, OWNER_SUBJECT)).thenReturn(client);
        var calls = Executors.newSingleThreadExecutor();
        try {
            var first = calls.submit(() -> app.perform(get("/project/1")).andExpect(status().isOk()));
            assertTrue(held.await(2, TimeUnit.SECONDS));
            for (String path : List.of("/project/2", "/app/info")) {
                app.perform(get(path)).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1"));
            }
            app.perform(get("/client/1")).andExpect(status().isUnauthorized());
            verifyNoInteractions(clientService, appInfo);
            verify(projectService, never()).getProject(2);
            String token = assertion(OWNER);
            app.perform(get("/project/2").header(ASSERTION_HEADER, "invalid"))
                .andExpect(status().isServiceUnavailable());
            app.perform(get("/project/2").header(ASSERTION_HEADER, token)).andExpect(status().isOk());
            app.perform(get("/client/1").header(ASSERTION_HEADER, token)).andExpect(status().isOk());
            when(appInfo.getAppInfo()).thenReturn(new AppInfo());
            app.perform(get("/app/info").header(ASSERTION_HEADER, token)).andExpect(status().isOk());
            release.countDown();
            first.get(2, TimeUnit.SECONDS);
            app.perform(get("/app/info")).andExpect(status().isOk());
        } finally {
            release.countDown();
            calls.shutdownNow();
        }
    }

    @Test
    public void employeeReadsRequireValidIapRegardlessOfOwnershipMode() throws Exception {
        var employee = new Employee();
        employee.setId(1);
        employee.setFirstname("Fixture");
        var role = new EmployeeRole();
        role.setRole("Developer");
        employee.setRole(role);
        when(employeeService.getEmployee(1)).thenReturn(employee);
        String wrongAudience = assertion(OWNER, DC_AUDIENCE, ISSUER, Instant.now(), signingKey);
        String path = "/employee/1";
        for (var app : List.of(resourceMvc(true, false), resourceMvc(false, false), resourceMvc(true, true))) {
            app.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Vary", ASSERTION_HEADER));
            app.perform(head(path)).andExpect(status().isUnauthorized());
            app.perform(get(path).header(ASSERTION_HEADER, wrongAudience)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(employeeService);

        for (var app : List.of(resourceMvc(true, false), resourceMvc(false, false), resourceMvc(true, true))) {
            for (String audience : List.of(AUDIENCE, DC_VERIFICATION_AUDIENCE)) {
                String token = assertion(OTHER_SUBJECT, OWNER, audience, ISSUER, Instant.now(), signingKey);
                app.perform(get(path).header(ASSERTION_HEADER, token)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Vary", ASSERTION_HEADER));
            }
        }
        verify(employeeService, times(6)).getEmployee(1);
    }

    @Test
    public void cloudRunReadsRequireIapExceptOnExactPublicPaths() throws Exception {
        var app = resourceMvc(true, true);
        for (String path : List.of("/client/1", "/project/1", "/employee/1", "/unknown", "/app/info/", "/health/other")) {
            app.perform(get(path)).andExpect(status().isUnauthorized());
            app.perform(head(path)).andExpect(status().isUnauthorized());
            app.perform(get(path).header(ASSERTION_HEADER, "invalid")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(clientService, projectService, employeeService);
        // This fixture has no public controllers; 404 means the request reached MVC.
        for (String path : List.of("/health", "/health/", "/app/info")) {
            app.perform(get(path)).andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Cache-Control")).andExpect(header().doesNotExist("Vary"));
        }
        String wrongAudience = assertion(OWNER, DC_AUDIENCE, ISSUER, Instant.now(), signingKey);
        app.perform(get("/client/1").header(ASSERTION_HEADER, wrongAudience)).andExpect(status().isUnauthorized());
        var client = new Client();
        client.setProjects(Set.of());
        when(clientService.getClient(1, OWNER_SUBJECT)).thenReturn(client);
        when(projectService.getProject(1)).thenReturn(new Project());
        String valid = assertion(OWNER);
        for (var request : List.of(get("/client/1"), get("/project/1"), head("/project/1"))) {
            app.perform(request.header(ASSERTION_HEADER, valid)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().stringValues("Vary", ASSERTION_HEADER));
        }
        app.perform(get("/unknown").header(ASSERTION_HEADER, valid)).andExpect(status().isNotFound())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("Vary", ASSERTION_HEADER));
    }

    @Test
    public void defaultAndExplicitEnforcementRequireIap() throws Exception {
        mvc.perform(get("/user/1")).andExpect(status().isUnauthorized());
        userMvc(AUDIENCE, UserOwnership.resolve("true", "cloud-service"))
            .perform(get("/user/1")).andExpect(status().isUnauthorized());
    }

    @Test
    public void legacyDcAcknowledgesUnsignedDeletesButRequiresVerifiedOwnershipForReads() throws Exception {
        var dc = userMvc(AUDIENCE, UserOwnership.resolve("false", null));
        dc.perform(get("/user/1")).andExpect(status().isUnauthorized());
        dc.perform(head("/user/1")).andExpect(status().isUnauthorized());
        dc.perform(get("/user/1").header(ASSERTION_HEADER, "invalid")).andExpect(status().isUnauthorized());
        verify(service, never()).findUser("1");
        dc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(OTHER_SUBJECT, OWNER)))
            .andExpect(status().isForbidden());
        String body = dc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(OWNER))).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("password"));
        assertFalse(body.contains("never-serialize-this"));
        dc.perform(delete("/user/2/delete")).andExpect(status().isOk());
        dc.perform(get("/user/1?password=forbidden")).andExpect(status().isBadRequest());
        dc.perform(post("/cache/clientFindCache/clear")).andExpect(status().isUnauthorized());
    }

    @Test
    public void legacyDcUnsignedUpdatesMatchMasterWithoutCheckingWhetherTheIdExists() throws Exception {
        var dc = userMvc(AUDIENCE, UserOwnership.resolve("false", null));
        for (int id : List.of(1, 999999)) {
            for (var request : List.of(
                    post("/user/update").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("userId=" + id + "&firstName=Direct"),
                    post("/user/update").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + id + ",\"firstName\":\"Direct\"}"))) {
                var response = dc.perform(request).andExpect(status().isInternalServerError())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn().getResponse();
                assertEquals("", response.getContentAsString());
            }
        }
        verifyNoInteractions(service);
    }

    @Test
    public void legacyDcAppliesAuthorizationToIapDeletes() throws Exception {
        var dc = userMvc(AUDIENCE, UserOwnership.resolve("false", null));
        when(service.deleteUser(1)).thenReturn(true);
        when(service.deleteUser(1, OWNER_SUBJECT)).thenReturn(true);
        String path = "/user/1/delete";

        dc.perform(delete(path).header(ASSERTION_HEADER, assertion(OTHER_SUBJECT, "other@example.test")))
            .andExpect(status().isForbidden());
        dc.perform(delete(path).header(ASSERTION_HEADER, "invalid")).andExpect(status().isUnauthorized());
        verify(service).deleteUser(1, OTHER_SUBJECT);
        verify(service, never()).deleteUser(1);

        dc.perform(delete(path).header(ASSERTION_HEADER, assertion(OWNER))).andExpect(status().isOk());
        verify(service).deleteUser(1, OWNER_SUBJECT);

        dc.perform(delete(path).header(ASSERTION_HEADER, assertion(ADMIN_SUBJECT, "admin@example.test")))
            .andExpect(status().isOk());
        verify(service).deleteUser(1);
    }

    @Test
    public void userReadAndWriteResponsesNeverExposePasswordsInEitherMode() throws Exception {
        String owner = assertion(OWNER);
        when(service.deleteUser(1, OWNER_SUBJECT)).thenReturn(true);
        for (String setting : new String[]{"true", "false"}) {
            boolean enforced = UserOwnership.resolve(setting, null);
            var routes = userMvc(AUDIENCE, enforced);
            var requests = List.of(
                get("/user/1"),
                post("/user/create").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"userId\":1,\"password\":\"write-body-only\"}"),
                post("/user/update").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"userId\":1,\"password\":\"write-body-only\"}"),
                post("/user/update").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .content("userId=1&password=write-body-only"),
                delete("/user/1/delete"));
            for (int i = 0; i < requests.size(); i++) {
                var request = requests.get(i);
                if (enforced || i == 0) {
                    request.header(ASSERTION_HEADER, owner);
                }
                int expectedStatus = !enforced && (i == 2 || i == 3) ? 500 : 200;
                String body = routes.perform(request).andExpect(status().is(expectedStatus))
                    .andReturn().getResponse().getContentAsString();
                if (i == 0) {
                    var json = new ObjectMapper().readTree(body);
                    assertEquals(1, json.path("userId").asInt());
                    assertFalse(json.has("password"));
                    assertFalse(body.contains("never-serialize-this"));
                } else {
                    assertTrue("User write response must be empty", body.isEmpty());
                }
            }
        }
    }

    @Test
    public void ownerCanReadTheSameRowThroughAllThreeFailbackAudiences() throws Exception {
        var failback = userMvc(AUDIENCE + ", " + DC_VERIFICATION_AUDIENCE + "," + DC_AUDIENCE);
        for (String audience : new String[]{AUDIENCE, DC_VERIFICATION_AUDIENCE, DC_AUDIENCE}) {
            String token = assertion(OWNER_SUBJECT, "updated-email@example.test", audience, ISSUER, Instant.now(), signingKey);
            String body = failback.perform(get("/user/1").header(ASSERTION_HEADER, token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertEquals(1, new ObjectMapper().readTree(body).path("userId").asInt());
        }
        failback.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OWNER, DC_AUDIENCE + "0", ISSUER, Instant.now(), signingKey)))
            .andExpect(status().isUnauthorized());
        failback.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OTHER_SUBJECT, OWNER, DC_AUDIENCE, ISSUER, Instant.now(), signingKey)))
            .andExpect(status().isForbidden());
    }

    @Test
    public void nonAdminPrednsVerifierCanReadOnlyItsBoundFixture() throws Exception {
        String prednsAudience = "/projects/123/global/backendServices/654";
        String verifierSubject = "accounts.google.com:1004";
        String token = assertion(verifierSubject, "verifier@example.test", prednsAudience, ISSUER, Instant.now(), signingKey);
        var predns = userMvc(AUDIENCE + "," + prednsAudience);
        var fixture = new User();
        fixture.setUserId(42);
        when(service.findUser("42")).thenReturn(fixture);

        predns.perform(get("/user/42").header(ASSERTION_HEADER, token))
            .andExpect(status().isForbidden());
        fixture.setIapSubject(verifierSubject);
        String body = predns.perform(get("/user/42").header(ASSERTION_HEADER, token))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(42, new ObjectMapper().readTree(body).path("userId").asInt());
        predns.perform(get("/user/1").header(ASSERTION_HEADER, token))
            .andExpect(status().isForbidden());
        predns.perform(get("/user/42")).andExpect(status().isUnauthorized());
        verify(service, times(2)).findUser("42");
    }

    @Test
    public void rejectsRequestsWhenNoAudienceIsConfigured() throws Exception {
        userMvc("").perform(get("/user/1").header(ASSERTION_HEADER, assertion(OWNER)))
            .andExpect(status().isUnauthorized());
        for (String audiences : new String[]{" , ", AUDIENCE + ",", "," + AUDIENCE, AUDIENCE + ", ," + DC_AUDIENCE}) {
            assertThrows(IllegalArgumentException.class, () -> userMvc(audiences));
        }
    }

    @Test
    public void ownerCanReadWithoutExposingPasswordInJsonOrLogs() throws Exception {
        String result = mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(OWNER)))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("Vary", ASSERTION_HEADER)).andReturn().getResponse().getContentAsString();
        JsonNode json = new ObjectMapper().readTree(result);
        assertEquals(1, json.path("userId").asInt());
        assertEquals(OWNER, json.path("email").asText());
        assertFalse(json.has("password"));
        assertFalse(json.has("iapSubject"));
        assertFalse(service.findUser("1").toString().contains("never-serialize-this"));
    }

    @Test
    public void springMvcCannotTraceIapAssertionEvenWithTraceAtTheRoot() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level originalLevel = root.getLevel();
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        root.addAppender(captured);
        try {
            root.setLevel(Level.TRACE);
            String token = assertion(OWNER);
            mvc.perform(get("/user/1").header(ASSERTION_HEADER, token)).andExpect(status().isOk());
            assertTrue(captured.list.stream().noneMatch(event -> event.getFormattedMessage().contains(token)));
        } finally {
            root.setLevel(originalLevel);
            root.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    public void springWebHonorsRootLevelsAboveInfo() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger springWeb = (Logger) LoggerFactory.getLogger("org.springframework.web.test");
        Level originalLevel = root.getLevel();
        try {
            root.setLevel(Level.INFO);
            assertTrue(springWeb.isInfoEnabled());
            root.setLevel(Level.WARN);
            assertFalse(springWeb.isInfoEnabled());
            assertTrue(springWeb.isWarnEnabled());
            root.setLevel(Level.OFF);
            assertFalse(springWeb.isInfoEnabled());
            assertFalse(springWeb.isErrorEnabled());
        } finally {
            root.setLevel(originalLevel);
        }
    }

    @Test
    public void jettyHttpParserCannotLogRequestBytesAtDebugOrTrace() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger parser = (Logger) LoggerFactory.getLogger("org.eclipse.jetty.http.HttpParser");
        Level originalLevel = root.getLevel();
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        root.addAppender(captured);
        try {
            root.setLevel(Level.TRACE);
            parser.debug("request contained an IAP assertion");
            parser.trace("request contained a password");
            parser.info("request processed");
            assertFalse(parser.isDebugEnabled());
            assertFalse(parser.isTraceEnabled());
            assertTrue(captured.list.stream().noneMatch(event ->
                event.getLoggerName().equals(parser.getName()) && event.getLevel().isGreaterOrEqual(Level.DEBUG)
                    && !event.getLevel().isGreaterOrEqual(Level.INFO)));
            assertTrue(captured.list.stream().anyMatch(event -> event.getFormattedMessage().equals("request processed")));
            root.setLevel(Level.WARN);
            assertFalse(parser.isInfoEnabled());
            assertTrue(parser.isWarnEnabled());
            root.setLevel(Level.OFF);
            assertFalse(parser.isErrorEnabled());
        } finally {
            root.setLevel(originalLevel);
            root.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    public void deniesMissingForgedExpiredAndWrongAudienceAssertions() throws Exception {
        mvc.perform(get("/user/1").header("X-Goog-Authenticated-User-Email", OWNER))
            .andExpect(status().isUnauthorized());
        ECKey forged = new ECKeyGenerator(Curve.P_256).keyID(signingKey.getKeyID()).generate();
        mvc.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OWNER, AUDIENCE, ISSUER, Instant.now(), forged)))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OWNER, AUDIENCE, ISSUER, Instant.now().minusSeconds(600), signingKey)))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OWNER, "/projects/123/global/backendServices/999", ISSUER, Instant.now(), signingKey)))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/user/1").header(ASSERTION_HEADER,
                assertion(OWNER, AUDIENCE, "https://other.example.test", Instant.now(), signingKey)))
            .andExpect(status().isUnauthorized());
        verify(service, never()).findUser("1");
    }

    @Test
    public void deniesNonOwnerEvenIfTheirEmailIsInUpdateBody() throws Exception {
        String assertion = assertion(OTHER_SUBJECT, "other@example.test");
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion))
            .andExpect(status().isForbidden());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, assertion)
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":1,\"email\":\"other@example.test\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, assertion))
            .andExpect(status().isForbidden());
        verify(service, never()).updateUser(any());
        verify(service, never()).deleteUser(1);
    }

    @Test
    public void deniesReassignedOwnerAndAdminEmailsButHonorsTheOriginalSubject() throws Exception {
        String reassignedOwner = assertion(OTHER_SUBJECT, OWNER);
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, reassignedOwner))
            .andExpect(status().isForbidden());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, reassignedOwner)
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":1}"))
            .andExpect(status().isForbidden());
        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, reassignedOwner))
            .andExpect(status().isForbidden());
        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, assertion(OTHER_SUBJECT, "admin@example.test")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(OWNER_SUBJECT, "new-address@example.test")))
            .andExpect(status().isOk());
        verify(service, never()).updateUser(any());
        verify(service, never()).deleteUser(1);
    }

    @Test
    public void emailCannotClaimAnUnboundRecord() throws Exception {
        service.findUser("1").setIapSubject(null);

        mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(OWNER)))
            .andExpect(status().isForbidden());
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(ADMIN_SUBJECT, null)))
            .andExpect(status().isOk());
    }

    @Test
    public void rejectsSignedAssertionWithoutASubject() throws Exception {
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, assertion(null, OWNER)))
            .andExpect(status().isUnauthorized());
        verify(service, never()).findUser("1");
    }

    @Test
    public void adminCanReadAndDeleteAndOwnerCanSubmitPasswordInJson() throws Exception {
        when(service.deleteUser(1)).thenReturn(true);
        String admin = assertion(ADMIN_SUBJECT, "admin@example.test");
        mvc.perform(get("/user/1").header(ASSERTION_HEADER, admin)).andExpect(status().isOk());
        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, admin)).andExpect(status().isOk());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":1,\"password\":\"body-only\",\"iapSubject\":\"" + OTHER_SUBJECT + "\"}"))
            .andExpect(status().isOk());
        verify(service).deleteUser(1);
        ArgumentCaptor<User> updated = ArgumentCaptor.forClass(User.class);
        verify(service).updateUser(updated.capture());
        assertEquals("body-only", updated.getValue().getPassword());
        assertEquals(OWNER_SUBJECT, updated.getValue().getIapSubject());
    }

    @Test
    public void legacyDeleteIsIdempotentButEnforcedAdminStillGetsNotFound() throws Exception {
        var dc = userMvc(AUDIENCE, UserOwnership.resolve("false", null));
        dc.perform(delete("/user/1/delete")).andExpect(status().isOk());
        dc.perform(delete("/user/1/delete")).andExpect(status().isOk());
        verifyNoInteractions(service);

        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER,
            assertion(ADMIN_SUBJECT, "admin@example.test"))).andExpect(status().isNotFound());
    }

    @Test
    public void unsignedDcDeleteRejectsEnforcementModeAndIsANoOpInCompatibilityMode() throws Exception {
        for (boolean enforced : new boolean[]{true, false}) {
            var dc = userMvc(AUDIENCE, UserOwnership.resolve(Boolean.toString(enforced), null));
            for (int id : List.of(1, 2, 999999)) {
                var response = dc.perform(delete("/user/" + id + "/delete"))
                    .andExpect(status().is(enforced ? 401 : 200))
                    .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse();
                assertEquals("", response.getContentAsString());
            }
        }
        verifyNoInteractions(service);
    }

    @Test
    public void deletesOnlyForTheCurrentSubjectAndDoesNotLookUpOwnershipSeparately() throws Exception {
        String owner = assertion(OWNER);
        when(service.deleteUser(1, OWNER_SUBJECT)).thenReturn(true, false);

        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, owner)).andExpect(status().isOk());
        mvc.perform(delete("/user/1/delete").header(ASSERTION_HEADER, owner)).andExpect(status().isForbidden());
        verify(service, never()).deleteUser(1);
        verify(service, never()).findUser("1");
    }

    @Test
    public void rejectsPasswordQueryParametersBeforeAuthenticationOrRouting() throws Exception {
        for (String path : new String[]{"/user/1", "/client/1", "/health", "/unknown"}) {
            for (String key : new String[]{"password", "Password", "PASSWORD", "%70assword", "pass%77ord", "%2570assword",
                    "password1", "password2", "password3", "PASSWORD1", "PassWord%32", "%2570assword%2533"}) {
                mvc.perform(get(URI.create(path + "?first=ok&" + key + "=query-value")))
                    .andExpect(status().isBadRequest());
            }
        }
        mvc.perform(get(URI.create("/user/1?search=password%3Dvalue")))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(URI.create("/user/1?search=password%3Dvalue"))
                .header(ASSERTION_HEADER, assertion(OWNER)))
            .andExpect(status().isOk());
        mvc.perform(get("/unknown?search=password")).andExpect(status().isNotFound());
        mvc.perform(get("/unknown?password4=allowed&search=password2")).andExpect(status().isNotFound());
    }

    @Test
    public void rejectsPasswordInQueryBeforeWriting() throws Exception {
        mvc.perform(post(URI.create("/user/update?%70assword=query-value"))
                .header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":1}"))
            .andExpect(status().isBadRequest());
        verify(service, never()).updateUser(any());
    }

    @Test
    public void legacyFormUpdateUsesBodyFieldsAndTheSameAuthorization() throws Exception {
        String body = "userId=1&firstName=Form+Name&password=body%2Bonly";
        mvc.perform(post("/user/update?userId=99&secondName=query")
                .header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isOk());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, assertion(OTHER_SUBJECT, "other@example.test"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isForbidden());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, assertion(ADMIN_SUBJECT, "admin@example.test"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isOk());
        mvc.perform(post(URI.create("/user/update?%70assword=query"))
                .header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/user/update?userId=1").header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("firstName=body"))
            .andExpect(status().isBadRequest());
        ArgumentCaptor<User> updated = ArgumentCaptor.forClass(User.class);
        verify(service, times(2)).updateUser(updated.capture());
        for (User user : updated.getAllValues()) {
            assertEquals(1, user.getUserId());
            assertEquals("Form Name", user.getFirstname());
            assertNull(user.getLastname());
            assertEquals("body+only", user.getPassword());
            assertEquals(OWNER_SUBJECT, user.getIapSubject());
        }
    }

    @Test
    public void legacyFormUpdateAuthenticatesBeforeReadingTheLimitedBody() throws Exception {
        String body = "userId=1&firstName=" + "x".repeat(64 * 1024);
        mvc.perform(post("/user/update").contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/user/update").header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body))
            .andExpect(status().isPayloadTooLarge());
        verify(service, never()).updateUser(any());
    }

    @Test
    public void createPasswordCanOnlyBeSubmittedInJsonBody() throws Exception {
        mvc.perform(post("/user/create?password=query-value")
                .header(ASSERTION_HEADER, assertion(OWNER))
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":1}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/user/create").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header(ASSERTION_HEADER, assertion(OWNER))
                .content("password=form-value"))
            .andExpect(status().isUnsupportedMediaType());
        verify(service, never()).createUser(any());

        mvc.perform(post("/user/create").contentType(MediaType.APPLICATION_JSON)
                .header(ASSERTION_HEADER, assertion(OWNER))
                .content("{\"userId\":1,\"password\":\"body-value\"}"))
            .andExpect(status().isOk());
        ArgumentCaptor<User> created = ArgumentCaptor.forClass(User.class);
        verify(service).createUser(created.capture());
        assertEquals("body-value", created.getValue().getPassword());
    }

    @Test
    public void rejectsOversizedUserBodiesBeforeBindingButAfterAuthentication() throws Exception {
        String token = assertion(OWNER);
        String json = "{\"userId\":1}" + " ".repeat(64 * 1024);
        for (String path : new String[]{"/user/create", "/user/update"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isUnauthorized());
            mvc.perform(post(path).header(ASSERTION_HEADER, token).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isPayloadTooLarge());
        }
        verify(service, never()).createUser(any());
        verify(service, never()).updateUser(any());
    }

    @Test
    public void onlyVerifiedAdminPostCanClearTheCache() throws Exception {
        String path = "/cache/clientFindCache/clear";
        String admin = assertion(ADMIN_SUBJECT, "admin@example.test");
        mvc.perform(get(path).header(ASSERTION_HEADER, admin)).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(path)).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(ASSERTION_HEADER, "not-a-verified-assertion")).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header(ASSERTION_HEADER, assertion(OTHER_SUBJECT, "admin@example.test")))
            .andExpect(status().isForbidden());
        verify(cacheService, never()).clearCache();
        mvc.perform(post(path).header(ASSERTION_HEADER, admin)).andExpect(status().isOk());
        verify(cacheService).clearCache();
    }

    @Test
    public void cacheClearUsesTheCallerVerifiedByCloudRun() throws Exception {
        var edgeIdentity = new IapIdentity(AUDIENCE, ADMIN_SUBJECT,
            new ImmutableJWKSet<>(new JWKSet(signingKey.toPublicJWK())));
        var endpointIdentity = mock(IapIdentity.class);
        var cloudRun = MockMvcBuilders.standaloneSetup(new CacheManagementRestEndpoint(cacheService, endpointIdentity))
            .addFilters(new CloudRunIapFilter(edgeIdentity)).build();
        String path = "/cache/clientFindCache/clear";
        cloudRun.perform(post(path)).andExpect(status().isUnauthorized());
        cloudRun.perform(post(path).header(ASSERTION_HEADER, assertion(OWNER)))
            .andExpect(status().isForbidden());
        verifyNoInteractions(cacheService);
        cloudRun.perform(post(path).header(ASSERTION_HEADER, assertion(ADMIN_SUBJECT, null)))
            .andExpect(status().isOk());
        verify(cacheService).clearCache();
        verifyNoInteractions(endpointIdentity);
    }

    @Test
    public void authenticatesCreateAndUpdateBeforeParsingInvalidJson() throws Exception {
        for (String path : new String[]{"/user/create", "/user/update"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("malformed JSON"))
                .andExpect(status().isUnauthorized());
            mvc.perform(post(path).header(ASSERTION_HEADER, assertion(OWNER))
                    .contentType(MediaType.APPLICATION_JSON).content("malformed JSON"))
                .andExpect(status().isBadRequest());
        }
        verify(service, never()).createUser(any());
        verify(service, never()).updateUser(any());
    }

    private String assertion(String email) throws JOSEException {
        return assertion(OWNER_SUBJECT, email);
    }

    private String assertion(String subject, String email) throws JOSEException {
        return assertion(subject, email, AUDIENCE, ISSUER, Instant.now(), signingKey);
    }

    private String assertion(String email, String audience, String issuer, Instant issuedAt, ECKey key)
            throws JOSEException {
        return assertion(OWNER_SUBJECT, email, audience, issuer, issuedAt, key);
    }

    public record SignedFixture(CloudRunIapFilter filter, String token) {}

    public static SignedFixture signedFixture() throws JOSEException {
        var key = new ECKeyGenerator(Curve.P_256).keyID("maintenance-fixture").generate();
        var identity = new IapIdentity(AUDIENCE, "", new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK())));
        return new SignedFixture(new CloudRunIapFilter(identity),
            assertion(OWNER_SUBJECT, OWNER, AUDIENCE, ISSUER, Instant.now(), key));
    }

    public static String maintenanceAssertion(String audience, ECKey key) throws JOSEException {
        return assertion(OWNER_SUBJECT, OWNER, audience, ISSUER, Instant.now(), key);
    }

    private static String assertion(String subject, String email, String audience, String issuer, Instant issuedAt, ECKey key)
            throws JOSEException {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).build(),
            new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject).claim("email", email)
                .issueTime(Date.from(issuedAt)).expirationTime(Date.from(issuedAt.plusSeconds(300))).build());
        jwt.sign(new ECDSASigner(key));
        return jwt.serialize();
    }
}
