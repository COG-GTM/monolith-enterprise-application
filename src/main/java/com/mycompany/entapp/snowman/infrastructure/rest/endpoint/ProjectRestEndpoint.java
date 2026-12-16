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
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/project")
public class ProjectRestEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectRestEndpoint.class);

    @Autowired
    private ProjectService projectService;

    @RequestMapping("/{projectId}")
    public ResponseEntity<ProjectResource> getProject(@PathVariable Integer projectId) {
        Project project = projectService.getProject(projectId);
        ProjectResource projectResource = ProjectResourceMapper.mapToProjectResource(project);
        return ResponseEntity.ok(projectResource);
    }

    @RequestMapping("/create")
    @Operation(requestBody = @RequestBody(content = @Content(
        mediaType = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
        schema = @Schema(implementation = ProjectResource.class))))
    public ResponseEntity<?> createProject(@Parameter(hidden = true) @Valid ProjectResource projectResource) {
        Project project = ProjectResourceMapper.mapToProject(projectResource);
        projectService.createProject(project);
        return ResponseEntity.ok().build();
    }

    @RequestMapping("/{projectId}/delete")
    public void deleteProject(@PathVariable Integer projectId) {
        projectService.deleteProject(projectId);
    }

    @RequestMapping("/update}")
    @Operation(requestBody = @RequestBody(content = @Content(
        mediaType = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
        schema = @Schema(implementation = ProjectResource.class))))
    public ResponseEntity<?> updateProject(@Parameter(hidden = true) ProjectResource projectResource) {
        Project project = ProjectResourceMapper.mapToProject(projectResource);
        projectService.updateProject(project);
        return ResponseEntity.ok().build();
    }
}
