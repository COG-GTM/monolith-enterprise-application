/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.service.ProjectService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.runners.MockitoJUnitRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Matchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(MockitoJUnitRunner.class)
public class ProjectRestEndpointHttpMethodUTest {

    @Mock
    private ProjectService projectService;

    @InjectMocks
    private ProjectRestEndpoint endpoint;

    private MockMvc mockMvc;

    @Before
    public void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(endpoint).build();
    }

    @Test
    public void getCreateReturnsMethodNotAllowed() throws Exception {
        mockMvc.perform(get("/project/create"))
            .andExpect(status().isMethodNotAllowed());
    }

    @Test
    public void getDeleteReturnsMethodNotAllowed() throws Exception {
        mockMvc.perform(get("/project/1/delete"))
            .andExpect(status().isMethodNotAllowed());
    }

    @Test
    public void getUpdateReturnsMethodNotAllowed() throws Exception {
        mockMvc.perform(get("/project/update"))
            .andExpect(status().isMethodNotAllowed());
    }

    @Test
    public void postCreateCreatesProject() throws Exception {
        mockMvc.perform(post("/project/create")
                .param("projectId", "1")
                .param("title", "Title"))
            .andExpect(status().isOk());

        verify(projectService, times(1)).createProject(any(Project.class));
    }

    @Test
    public void deleteProjectDeletesProject() throws Exception {
        mockMvc.perform(delete("/project/1/delete"))
            .andExpect(status().isOk());

        verify(projectService, times(1)).deleteProject(1);
    }

    @Test
    public void postUpdateUpdatesProject() throws Exception {
        mockMvc.perform(post("/project/update")
                .param("projectId", "1")
                .param("title", "Title"))
            .andExpect(status().isOk());

        verify(projectService, times(1)).updateProject(any(Project.class));
    }

    @Test
    public void getProjectReturnsProject() throws Exception {
        when(projectService.getProject(1)).thenReturn(new Project());

        mockMvc.perform(get("/project/1"))
            .andExpect(status().isOk());
    }
}
