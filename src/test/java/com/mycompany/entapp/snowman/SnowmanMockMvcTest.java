package com.mycompany.entapp.snowman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.cache.ClientCacheService;
import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.config.SnowmanConfiguration;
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
import com.mycompany.entapp.snowman.domain.service.UserService;
import com.mycompany.entapp.snowman.infrastructure.db.health.DBHealthCheck;
import com.mycompany.entapp.snowman.infrastructure.management.CacheManagementRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.management.HealthCheckRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.SmokeAccessFixture;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.AppInfoRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.EmployeeRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ProjectRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.UserRestEndpoint;
import io.swagger.v3.core.util.Yaml;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;

import java.net.URI;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SnowmanMockMvcTest {

    private static final String PROJECT_JSON =
            """
            {"projectId":4,"title":"Migration","dateStarted":1700000000000,"dateEnded":null}
            """;
    private static final String AGGREGATE_HEALTH_JSON =
            """
            {"status":"%s","groups":["liveness","readiness"]}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private final ApplicationInfoService appInfoService = mock(ApplicationInfoService.class);
    private final ClientService clients = mock(ClientService.class);
    private final EmployeeService employees = mock(EmployeeService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final UserService users = mock(UserService.class);
    private final ClientCacheService cache = mock(ClientCacheService.class);
    private final DBHealthCheck database = mock(DBHealthCheck.class);
    private GenericWebApplicationContext context;
    private MockMvc mvc;

    @BeforeAll
    void startApplication() {
        var application = EnterpriseApplication.webApplication(0, SmokeAccessFixture.filter(), ApiTestConfiguration.class);
        application.setApplicationContextFactory(type -> {
            var webContext = new GenericWebApplicationContext(new MockServletContext());
            webContext.registerBean(ApplicationInfoService.class, () -> appInfoService);
            webContext.registerBean(ClientService.class, () -> clients);
            webContext.registerBean(EmployeeService.class, () -> employees);
            webContext.registerBean(ProjectService.class, () -> projects);
            webContext.registerBean(UserService.class, () -> users);
            webContext.registerBean(ClientCacheService.class, () -> cache);
            webContext.registerBean(DBHealthCheck.class, () -> database);
            return webContext;
        });
        application.setRegisterShutdownHook(false);
        context = (GenericWebApplicationContext) application.run();
        FilterRegistrationBean<?> access = context.getBean("snowmanAccessFilterRegistration", FilterRegistrationBean.class);
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilter(access.getFilter(), access.getUrlPatterns().toArray(String[]::new))
                .build();
    }

    @AfterAll
    void stopApplication() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void resetFixtures() {
        reset(appInfoService, clients, employees, projects, users, cache, database);
        when(database.getDBStatus()).thenReturn(true);
    }

    @Test
    void appInfoAndLegacyHealthAreAvailableToOperatorsAndAdministrators() throws Exception {
        var appInfo = new AppInfo();
        appInfo.setId(1);
        appInfo.setVersion("1.2.3");
        when(appInfoService.getAppInfo()).thenReturn(appInfo);

        assertStatusRoute("/app/info", """
                {"id":1,"version":"1.2.3"}
                """);
        assertStatusRoute("/health", """
                {"status":"UP"}
                """);
        request(() -> get("/health.json"), "admin", 404);
        request(() -> get("/health/"), "operator", 403);
    }

    @Test
    void employeeRoutesPreserveJsonAndFormBinding() throws Exception {
        var role = new EmployeeRole();
        role.setRole("Developer");
        var employee = new Employee();
        employee.setId(2);
        employee.setFirstname("Ada");
        employee.setSurname("Lovelace");
        employee.setRole(role);
        when(employees.getEmployee(2)).thenReturn(employee);

        assertJson(adminRoute(() -> get("/employee/2")), """
                {"employeeId":2,"firstName":"Ada","secondName":"Lovelace","role":"Developer"}
                """);
        for (String path : List.of("/employee/create", "/employee/update")) {
            adminRoute(() -> post(path).formField("employeeId", "2").formField("firstName", "Ada")
                    .formField("secondName", "Lovelace").formField("role", "Developer"));
        }
        adminRoute(() -> delete("/employee/2/delete"));
        verify(employees).createEmployee(argThat(value -> value.getId() == 2 && "Ada".equals(value.getFirstname())));
        verify(employees).updateEmployee(argThat(value -> "Developer".equals(value.getRole().getRole())));
        verify(employees).deleteEmployee(2);
    }

    @Test
    void clientRoutesPreserveNestedProjectsAndJsonRequestBinding() throws Exception {
        var client = new Client();
        client.setId(3);
        client.setClientName("Synthetic client");
        client.setProjects(Set.of(project()));
        when(clients.getClient(3)).thenReturn(client);
        var clientJson = """
                {"clientId":3,"clientName":"Synthetic client","projects":[%s]}
                """.formatted(PROJECT_JSON);

        assertJson(adminRoute(() -> get("/client/3")), clientJson);
        for (String path : List.of("/client/new", "/client/update")) {
            adminRoute(() -> post(path).contentType(MediaType.APPLICATION_JSON).content(clientJson));
        }
        adminRoute(() -> delete("/client/3"));
        verify(clients).createClient(argThat(value -> value.getId() == 3 && value.getProjects().size() == 1));
        verify(clients).updateClient(argThat(value -> "Synthetic client".equals(value.getClientName())));
        verify(clients).deleteClient(3);
    }

    @Test
    void projectRoutesPreserveEpochDatesAndLiteralBraceInUpdatePath() throws Exception {
        when(projects.getProject(4)).thenReturn(project());

        assertJson(adminRoute(() -> get("/project/4")), PROJECT_JSON);
        adminRoute(() -> post("/project/create").formField("projectId", "4").formField("title", "New project"));
        adminRoute(() -> post(URI.create("/project/update%7D"))
                .formField("projectId", "4").formField("title", "Updated project"));
        adminRoute(() -> delete("/project/4/delete"));
        request(() -> post("/project/update"), "admin", 400);
        verify(projects).createProject(argThat(value -> value.getId() == 4 && "New project".equals(value.getProjectTitle())));
        verify(projects).updateProject(argThat(value -> value.getId() == 4 && "Updated project".equals(value.getProjectTitle())));
        verify(projects).deleteProject(4);
    }

    @Test
    void userRoutesKeepPrivateFieldsOutOfJsonAndPreserveErrorStatuses() throws Exception {
        var user = new User();
        user.setUserId(5);
        user.setUsername("synthetic");
        user.setPassword("fixture-only");
        user.setEmail("synthetic@example.invalid");
        user.setFirstname("Synthetic");
        user.setLastname("User");
        when(users.findUser("5")).thenReturn(user);
        when(users.findUser("invalid")).thenThrow(new NumberFormatException());
        when(users.findUser("99")).thenThrow(new EmptyResultDataAccessException(1));
        doThrow(UnsupportedOperationException.class).when(users).createUser(any(User.class));
        doThrow(UnsupportedOperationException.class).when(users).updateUser(any(User.class));

        assertJson(adminRoute(() -> get("/user/5")), """
                {"userId":5,"username":"synthetic"}
                """);
        request(() -> get("/user/invalid"), "admin", 400);
        request(() -> get("/user/99"), "admin", 404);
        for (String path : List.of("/user/create", "/user/update")) {
            assertEquals("", adminRoute(() -> post(path).formField("userId", "5").formField("username", "synthetic"),
                    500).getContentAsString());
        }
        adminRoute(() -> delete("/user/5/delete"));
        verify(users).createUser(argThat(value -> value.getUserId() == 5));
        verify(users).updateUser(argThat(value -> "synthetic".equals(value.getUsername())));
        verify(users).deleteUser(5);
    }

    @Test
    void cacheClearIsAdminOnlyAndReturnsItsLegacyJson() throws Exception {
        assertJson(adminRoute(() -> post("/cache/client/clear")), """
                {"statusCode":200,"description":"client have been cleared"}
                """);
        verify(cache).clearCache();
    }

    @Test
    void actuatorProbesAreAuthenticatedAndReadinessTracksTrafficAndDatabase() throws Exception {
        assertStatusRoute("/actuator/health", AGGREGATE_HEALTH_JSON.formatted("UP"));
        for (String path : List.of("/actuator/health/liveness", "/actuator/health/readiness")) {
            assertStatusRoute(path, """
                    {"status":"UP"}
                    """);
        }
        request(() -> get("/actuator/health/db"), "operator", 403);
        request(() -> get("/actuator/env"), "admin", 404);

        AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
        try {
            assertJson(request(() -> get("/actuator/health/readiness"), "operator", 503), """
                    {"status":"OUT_OF_SERVICE"}
                    """);
        } finally {
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
        }
        when(database.getDBStatus()).thenReturn(false);
        assertJson(request(() -> get("/actuator/health"), "operator", 503), AGGREGATE_HEALTH_JSON.formatted("DOWN"));
        for (String path : List.of("/health", "/actuator/health/readiness")) {
            assertJson(request(() -> get(path), "operator", 503), """
                    {"status":"DOWN"}
                    """);
        }
        assertJson(request(() -> get("/actuator/health/liveness"), "operator", 200), """
                {"status":"UP"}
                """);
    }

    @Test
    void openApiGeneratesAdminOnlyJsonAndYamlWithSnowmanContracts() throws Exception {
        var jsonResponse = adminRoute(() -> get("/v3/api-docs"));
        var yamlResponse = adminRoute(() -> get("/v3/api-docs.yaml"));
        assertTrue(MediaType.parseMediaType(yamlResponse.getContentType())
                .isCompatibleWith(MediaType.parseMediaType("application/vnd.oai.openapi")));
        assertFalse(yamlResponse.getContentAsString().stripLeading().startsWith("{"),
                "The YAML endpoint must not return a JSON object");
        JsonNode spec = json.readTree(jsonResponse.getContentAsByteArray());
        JsonNode yamlSpec = Yaml.mapper().readTree(yamlResponse.getContentAsByteArray());

        assertTrue(spec.path("openapi").asText().startsWith("3."));
        assertEquals(spec.path("openapi"), yamlSpec.path("openapi"));
        assertEquals(spec.path("paths"), yamlSpec.path("paths"));
        var paths = spec.path("paths");
        Map.ofEntries(
                Map.entry("/app/info", List.of("get")), Map.entry("/health", List.of("get")),
                Map.entry("/client/{clientId}", List.of("get", "delete")),
                Map.entry("/client/new", List.of("post")), Map.entry("/client/update", List.of("post")),
                Map.entry("/employee/{employeeId}", List.of("get")),
                Map.entry("/employee/create", List.of("post")), Map.entry("/employee/update", List.of("post")),
                Map.entry("/employee/{employeeId}/delete", List.of("delete")),
                Map.entry("/project/{projectId}", List.of("get")),
                Map.entry("/project/create", List.of("post")), Map.entry("/project/update%7D", List.of("post")),
                Map.entry("/project/{projectId}/delete", List.of("delete")),
                Map.entry("/user/{userId}", List.of("get")),
                Map.entry("/user/create", List.of("post")), Map.entry("/user/update", List.of("post")),
                Map.entry("/user/{userId}/delete", List.of("delete")),
                Map.entry("/cache/{cacheName}/clear", List.of("post"))
        ).forEach((path, methods) -> methods.forEach(method ->
                assertTrue(paths.path(path).path(method).isObject(), method + " " + path)));
        assertFalse(paths.has("/project/update}"));
        assertFalse(paths.path("/cache/{cacheName}/clear").has("options"));
        assertFalse(paths.propertyStream().anyMatch(path -> path.getKey().startsWith("/actuator")));
        assertEquals("bearer", spec.at("/components/securitySchemes/googleIdToken/scheme").asText());
        assertTrue(spec.at("/security/0/googleIdToken").isArray());
        var projectSchema = spec.at("/components/schemas/ProjectResource/properties");
        assertEquals("int64", projectSchema.at("/dateStarted/format").asText());
        assertEquals("int64", projectSchema.at("/dateEnded/format").asText());
        assertTrue(projectSchema.at("/dateEnded/type").valueStream().anyMatch(type -> "null".equals(type.asText())));
    }

    private void assertStatusRoute(String path, String body) throws Exception {
        assertUnauthenticated(() -> get(path));
        for (String role : List.of("operator", "admin")) {
            assertJson(request(() -> get(path), role, 200), body);
        }
    }

    private MockHttpServletResponse adminRoute(Supplier<MockHttpServletRequestBuilder> builder) throws Exception {
        return adminRoute(builder, 200);
    }

    private MockHttpServletResponse adminRoute(Supplier<MockHttpServletRequestBuilder> builder, int adminStatus)
            throws Exception {
        assertUnauthenticated(builder);
        request(builder, "operator", 403);
        return request(builder, "admin", adminStatus);
    }

    private void assertUnauthenticated(Supplier<MockHttpServletRequestBuilder> builder) throws Exception {
        var response = request(builder, null, 401);
        assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
    }

    private MockHttpServletResponse request(Supplier<MockHttpServletRequestBuilder> builder, String role, int status)
            throws Exception {
        var request = builder.get();
        if (role != null) {
            request.header("Authorization", "Bearer local.synthetic." + role);
        }
        var result = mvc.perform(request).andReturn();
        var response = result.getResponse();
        assertEquals(status, response.getStatus(), () -> result.getRequest().getMethod() + " "
                + result.getRequest().getRequestURI() + " (" + role + ")");
        assertEquals("no-store", response.getHeader("Cache-Control"));
        return response;
    }

    private void assertJson(MockHttpServletResponse response, String expected) throws Exception {
        assertTrue(MediaType.parseMediaType(response.getContentType()).getSubtype().endsWith("json"));
        assertEquals(json.readTree(expected), json.readTree(response.getContentAsByteArray()));
    }

    private static Project project() {
        var project = new Project();
        project.setId(4);
        project.setProjectTitle("Migration");
        project.setDateStarted(new Date(1700000000000L));
        return project;
    }

    @Import({SnowmanConfiguration.class, AppInfoRestEndpoint.class, CacheManagementRestEndpoint.class,
            ClientRestEndpoint.class, EmployeeRestEndpoint.class, ProjectRestEndpoint.class, UserRestEndpoint.class,
            HealthCheck.class, HealthCheckRestEndpoint.class})
    static class ApiTestConfiguration {
    }
}
