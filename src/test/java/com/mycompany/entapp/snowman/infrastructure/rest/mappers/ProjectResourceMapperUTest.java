/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.mappers;

import com.mycompany.entapp.snowman.infrastructure.rest.resources.ProjectResource;
import com.mycompany.entapp.snowman.domain.model.Project;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class ProjectResourceMapperUTest {

    @Test
    public void testMapToProject() throws Exception {
        Date dateStarted = Date.from(Instant.parse("2018-01-01T00:00:00Z"));
        Date dateEnded = Date.from(Instant.parse("2018-05-01T00:00:00Z"));

        ProjectResource projectResource = new ProjectResource();
        projectResource.setProjectId(1);
        projectResource.setTitle("Project Title");
        projectResource.setDateStarted(dateStarted);
        projectResource.setDateEnded(dateEnded);

        Project mappedProject = ProjectResourceMapper.mapToProject(projectResource);

        assertEquals(1, mappedProject.getId());
        assertEquals("Project Title", mappedProject.getProjectTitle());
        assertEquals(dateStarted, mappedProject.getDateStarted());
        assertEquals(dateEnded, mappedProject.getDateEnded());
    }

    @Test
    public void testMapToProjectResource() throws Exception {
        int projectId = 1;
        String projectTitle = "Project Title";
        Date dateStarted = Date.from(Instant.parse("2018-01-01T00:00:00Z"));
        Date dateEnded = Date.from(Instant.parse("2018-05-01T00:00:00Z"));

        Project project = new Project();
        project.setId(projectId);
        project.setProjectTitle(projectTitle);
        project.setDateStarted(dateStarted);
        project.setDateEnded(dateEnded);

        ProjectResource projectResource = ProjectResourceMapper.mapToProjectResource(project);

        assertEquals(projectId, projectResource.getProjectId());
        assertEquals(projectTitle, projectResource.getTitle());
        assertEquals(dateStarted, projectResource.getDateStarted());
        assertEquals(dateEnded, projectResource.getDateEnded());
    }

    @Test
    public void testMapToProjects() throws Exception {
        ProjectResource resource = new ProjectResource();
        resource.setProjectId(1);
        resource.setTitle("Project Title");

        Set<Project> projects = ProjectResourceMapper.mapToProjects(List.of(resource));

        assertEquals(1, projects.size());
        Project project = projects.iterator().next();
        assertEquals(resource.getProjectId(), project.getId());
        assertEquals(resource.getTitle(), project.getProjectTitle());
    }

    @Test
    public void testMapToProjectsWithNullList() {
        assertEquals(Set.of(), ProjectResourceMapper.mapToProjects(null));
    }

}
