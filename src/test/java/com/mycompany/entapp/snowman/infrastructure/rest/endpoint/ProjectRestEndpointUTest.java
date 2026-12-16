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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.MockedStatic;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
public class ProjectRestEndpointUTest {

    @Mock
    private MockedStatic<ProjectResourceMapper> projectResourceMapper;

    @Mock
    private ProjectService projectService;

    @InjectMocks
    private ProjectRestEndpoint classUnderTest = new ProjectRestEndpoint();

    @Test
    public void testCreateProject() {

        ProjectResource projectResource = new ProjectResource();
        projectResource.setProjectId(1);
        projectResource.setTitle("Title");
        projectResource.setDateStarted(Date.from(Instant.parse("2018-01-01T12:00:00Z")));

        Project project = new Project();
        projectResourceMapper.when(() -> ProjectResourceMapper.mapToProject(projectResource)).thenReturn(project);
        Mockito.doNothing().when(projectService).createProject(project);

        ResponseEntity<?> response = classUnderTest.createProject(projectResource);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    public void testGetProject() {
        Integer projectId = 1;

        Project project = new Project();

        ProjectResource expectedProjectResource = new ProjectResource();

        projectResourceMapper.when(() -> ProjectResourceMapper.mapToProjectResource(project)).thenReturn(expectedProjectResource);
        Mockito.when(projectService.getProject(projectId)).thenReturn(project);

        ResponseEntity response = classUnderTest.getProject(projectId);

        assertEquals(expectedProjectResource, response.getBody());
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
        projectResource.setDateStarted(Date.from(Instant.parse("2018-01-01T12:00:00Z")));

        Project project = new Project();
        projectResourceMapper.when(() -> ProjectResourceMapper.mapToProject(projectResource)).thenReturn(project);
        Mockito.doNothing().when(projectService).updateProject(project);

        ResponseEntity<?> response = classUnderTest.updateProject(projectResource);

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

}
