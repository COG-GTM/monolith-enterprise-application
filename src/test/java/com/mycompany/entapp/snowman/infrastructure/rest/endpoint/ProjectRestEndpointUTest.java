/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.service.ProjectService;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ProjectResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import org.joda.time.DateTime;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(MockitoJUnitRunner.class)
public class ProjectRestEndpointUTest {

    @Mock
    private ProjectService projectService;

    @InjectMocks
    private ProjectRestEndpoint classUnderTest = new ProjectRestEndpoint();

    @Test
    public void projectMutationsRejectGetAndKeepTheirWriteMethods() throws Exception {
        var mvc = projectMvc();
        mvc.perform(get("/project/1/delete")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/project/create").param("title", "Title")).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/project/update").param("projectId", "1")).andExpect(status().isMethodNotAllowed());
        Mockito.verifyNoInteractions(projectService);

        mvc.perform(delete("/project/1/delete")).andExpect(status().isOk());
        mvc.perform(post("/project/create").param("title", "Title")).andExpect(status().isOk());
        mvc.perform(post("/project/update").param("projectId", "1")).andExpect(status().isOk());
        Mockito.verify(projectService).deleteProject(1);
        Mockito.verify(projectService).createProject(ArgumentMatchers.any(Project.class));
        Mockito.verify(projectService).updateProject(ArgumentMatchers.any(Project.class));
    }

    @Test
    public void projectReadAndDeleteUseSpringIntegerConversion() throws Exception {
        var mvc = projectMvc();
        Mockito.when(projectService.getProject(1)).thenReturn(new Project());
        for (String id : new String[]{"1", "0x1", "0X1", "%231", "%201%20", "+1"}) {
            mvc.perform(get(URI.create("/project/" + id))).andExpect(status().isOk());
            mvc.perform(delete(URI.create("/project/" + id + "/delete"))).andExpect(status().isOk());
        }
        mvc.perform(get("/project/0x1/")).andExpect(status().isOk());
        mvc.perform(get("/project/0x1.json")).andExpect(status().isBadRequest());
        Mockito.verify(projectService, Mockito.times(7)).getProject(1);
        Mockito.verify(projectService, Mockito.times(6)).deleteProject(1);
    }

    @SuppressWarnings("deprecation")
    private MockMvc projectMvc() {
        return MockMvcBuilders.standaloneSetup(classUnderTest)
            .setPatternParser(null)
            .setUseSuffixPatternMatch(false)
            .setUseTrailingSlashPatternMatch(true)
            .build();
    }

    @Test
    public void testCreateProject() {

        ProjectResource projectResource = new ProjectResource();
        projectResource.setProjectId(1);
        projectResource.setTitle("Title");
        projectResource.setDateStarted(new DateTime(2018, 1,1, 12, 0, 0).toDate());

        Mockito.doNothing().when(projectService).createProject(ArgumentMatchers.any(Project.class));

        ResponseEntity<?> response = classUnderTest.createProject(projectResource);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    public void testGetProject() {
        try (MockedStatic<ProjectResourceMapper> mockedMapper = Mockito.mockStatic(ProjectResourceMapper.class)) {
            Integer projectId = 1;

            Project project = new Project();

            ProjectResource expectedProjectResource = new ProjectResource();

            mockedMapper.when(() -> ProjectResourceMapper.mapToProjectResource(project)).thenReturn(expectedProjectResource);
            Mockito.when(projectService.getProject(projectId)).thenReturn(project);

            ResponseEntity response = classUnderTest.getProject(projectId);

            assertEquals(expectedProjectResource, response.getBody());
        }
    }

    @Test
    public void testDeleteProject() {
        int projectId = 1;

        Mockito.doNothing().when(projectService).deleteProject(projectId);

        classUnderTest.deleteProject(projectId);

        Mockito.verify(projectService, Mockito.times(1)).deleteProject(projectId);
    }

    @Test
    public void testUpdateProject() {
        ProjectResource projectResource = new ProjectResource();
        projectResource.setProjectId(1);
        projectResource.setTitle("Title");
        projectResource.setDateStarted(new DateTime(2018, 1,1, 12, 0, 0).toDate());

        Mockito.doNothing().when(projectService).updateProject(ArgumentMatchers.any(Project.class));

        ResponseEntity<?> response = classUnderTest.updateProject(projectResource);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

}
