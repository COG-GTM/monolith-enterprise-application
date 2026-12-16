package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.service.ProjectService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ProjectRestEndpointRoutingUTest {

    @Mock
    private ProjectService projectService;

    @InjectMocks
    private ProjectRestEndpoint endpoint;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(endpoint).setPatternParser(null).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT"})
    void routesUpdateToProjectUpdateHandler(String method) throws Exception {
        mockMvc.perform(request(HttpMethod.valueOf(method), "/project/update")
                .param("projectId", "42")
                .param("title", "Updated project"))
            .andExpect(status().isOk());

        Project updated = new Project();
        updated.setId(42);
        updated.setProjectTitle("Updated project");
        verify(projectService).updateProject(updated);
    }

    @Test
    void routesNumericIdToProjectGetHandler() throws Exception {
        Project project = new Project();
        project.setId(42);
        when(projectService.getProject(42)).thenReturn(project);

        mockMvc.perform(get("/project/42")).andExpect(status().isOk());

        verify(projectService).getProject(42);
    }

    @Test
    void rejectsNonNumericProjectId() throws Exception {
        mockMvc.perform(get("/project/not-a-number"))
            .andExpect(status().isBadRequest())
            .andExpect(result ->
                assertInstanceOf(MethodArgumentTypeMismatchException.class, result.getResolvedException()));

        verifyNoInteractions(projectService);
    }
}
