package com.mycompany.entapp.snowman.infrastructure.security;

import com.mycompany.entapp.snowman.application.cache.ClientCacheService;
import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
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
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashSet;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(SpringJUnit4ClassRunner.class)
@WebAppConfiguration("src/main/resources/webapp")
@ContextConfiguration("classpath:security-test-context.xml")
public class RestEndpointSecurityUTest {

    private static final String[][] ROUTES = {
        {"GET", "/user/1"},
        {"POST", "/user/create"},
        {"POST", "/user/update"},
        {"DELETE", "/user/1/delete"},
        {"GET", "/employee/1"},
        {"POST", "/employee/create"},
        {"POST", "/employee/update"},
        {"DELETE", "/employee/1/delete"},
        {"GET", "/client/1"},
        {"POST", "/client/new"},
        {"POST", "/client/update"},
        {"DELETE", "/client/1"},
        {"GET", "/project/1"},
        {"GET", "/project/create"},
        {"POST", "/project/create"},
        {"GET", "/project/1/delete"},
        {"GET", "/project/update}"},
        {"GET", "/app/info"},
        {"GET", "/cache/client/clear"}
    };

    private static final String[][] MUTATION_ROUTES = {
        {"POST", "/user/create"},
        {"POST", "/user/update"},
        {"DELETE", "/user/1/delete"},
        {"POST", "/employee/create"},
        {"POST", "/employee/update"},
        {"DELETE", "/employee/1/delete"},
        {"POST", "/client/new"},
        {"POST", "/client/update"},
        {"DELETE", "/client/1"},
        {"GET", "/project/create"},
        {"POST", "/project/create"},
        {"GET", "/project/1/delete"},
        {"GET", "/project/update}"},
        {"GET", "/cache/client/clear"}
    };

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private UserService userService;

    @Autowired
    private EmployeeService employeeService;

    @Autowired
    private ClientService clientService;

    @Autowired
    private ProjectService projectService;

    @Autowired
    private ApplicationInfoService applicationInfoService;

    @Autowired
    private HealthCheck healthCheck;

    @Autowired
    private ClientCacheService clientCacheService;

    private MockMvc mockMvc;

    @Before
    public void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
            .apply(SecurityMockMvcConfigurers.springSecurity())
            .build();
        Mockito.reset(userService, employeeService, clientService, projectService,
            applicationInfoService, healthCheck, clientCacheService);
    }

    @Test
    public void anonymousRequestsAreRejectedForEveryApplicationRoute() throws Exception {
        for (String[] route : ROUTES) {
            assertUnauthorized(route[0], route[1], null, null);
        }
        verifyNoServiceInteractions();
    }

    @Test
    public void invalidBasicCredentialsAreRejected() throws Exception {
        assertUnauthorized("GET", "/user/1", "user", "wrong-password");
        verifyNoServiceInteractions();
    }

    @Test
    public void userRoleCannotInvokeMutations() throws Exception {
        for (String[] route : MUTATION_ROUTES) {
            mockMvc.perform(authenticatedRequest(route[0], route[1], "user", "user-password"))
                .andExpect(status().isForbidden());
        }
        verifyNoServiceInteractions();
    }

    @Test
    public void userRoleCannotUseMutationPathVariants() throws Exception {
        String[][] variants = {
            {"DELETE", "/user/1/delete/"},
            {"DELETE", "/user/1/delete.json"},
            {"GET", "/project/create.json"},
            {"GET", "/project/1/delete.json"}
        };
        for (String[] route : variants) {
            mockMvc.perform(authenticatedRequest(route[0], route[1], "user", "user-password"))
                .andExpect(status().isForbidden());
        }
        verifyNoServiceInteractions();
    }

    @Test
    public void userRoleCanReadApplicationResources() throws Exception {
        User user = new User();
        user.setUserId(1);
        user.setUsername("test");
        user.setPassword("test-password");
        user.setFirstname("Test");
        user.setLastname("User");
        user.setEmail("test@example.com");
        Mockito.when(userService.findUser("1")).thenReturn(user);

        Employee employee = new Employee();
        EmployeeRole role = new EmployeeRole();
        role.setRole("Developer");
        employee.setRole(role);
        Mockito.when(employeeService.getEmployee(1)).thenReturn(employee);

        Client client = new Client();
        client.setProjects(new HashSet<Project>());
        Mockito.when(clientService.getClient(1)).thenReturn(client);
        Mockito.when(projectService.getProject(1)).thenReturn(new Project());
        Mockito.when(applicationInfoService.getAppInfo()).thenReturn(new AppInfo());

        String[][] readRoutes = {
            {"GET", "/user/1"},
            {"GET", "/employee/1"},
            {"GET", "/client/1"},
            {"GET", "/project/1"},
            {"GET", "/app/info"}
        };
        for (String[] route : readRoutes) {
            mockMvc.perform(authenticatedRequest(route[0], route[1], "user", "user-password"))
                .andExpect(status().isOk());
        }
    }

    @Test
    public void adminRoleCanInvokeEveryMutation() throws Exception {
        for (String[] route : MUTATION_ROUTES) {
            mockMvc.perform(authenticatedRequest(route[0], route[1], "admin", "admin-password"))
                .andExpect(status().isOk());
        }

        verify(userService).createUser(any(User.class));
        verify(userService).updateUser(any(User.class));
        verify(userService).deleteUser(1);
        verify(employeeService).createEmployee(any(Employee.class));
        verify(employeeService).updateEmployee(any(Employee.class));
        verify(employeeService).deleteEmployee(1);
        verify(clientService).createClient(any(Client.class));
        verify(clientService).updateClient(any(Client.class));
        verify(clientService).deleteClient(1);
        verify(projectService, Mockito.times(2)).createProject(any(Project.class));
        verify(projectService).deleteProject(1);
        verify(projectService).updateProject(any(Project.class));
        verify(clientCacheService).clearCache();
    }

    @Test
    public void healthIsPublicAndUnknownRoutesAreDeniedByDefault() throws Exception {
        Mockito.when(healthCheck.getHealthStatus()).thenReturn(HealthStatus.UP);
        mockMvc.perform(request(HttpMethod.GET, "/health")).andExpect(status().isOk());

        mockMvc.perform(authenticatedRequest("GET", "/does-not-exist", "user", "user-password"))
            .andExpect(status().isForbidden());
    }

    private void assertUnauthorized(String method, String path, String username, String password)
        throws Exception {
        ResultActions result = mockMvc.perform(username == null
            ? request(HttpMethod.valueOf(method), path)
            : authenticatedRequest(method, path, username, password));
        result.andExpect(status().isUnauthorized());
        String challenge = result.andReturn().getResponse().getHeader("WWW-Authenticate");
        assertNotNull(challenge);
        assertTrue(challenge.startsWith("Basic"));
    }

    private MockHttpServletRequestBuilder authenticatedRequest(
        String method, String path, String username, String password) {
        MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(method), path)
            .with(httpBasic(username, password));
        if ("/client/new".equals(path) || "/client/update".equals(path)) {
            request.contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientId\":1,\"clientName\":\"Test\",\"projects\":[]}");
        }
        return request;
    }

    private void verifyNoServiceInteractions() {
        verifyZeroInteractions(userService, employeeService, clientService, projectService,
            applicationInfoService, healthCheck, clientCacheService);
    }
}
