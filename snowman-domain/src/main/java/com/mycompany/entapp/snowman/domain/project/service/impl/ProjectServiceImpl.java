/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.project.service.impl;

import com.mycompany.entapp.snowman.domain.project.model.Project;
import com.mycompany.entapp.snowman.domain.project.repository.ProjectRepository;
import com.mycompany.entapp.snowman.domain.project.service.ProjectService;
import com.mycompany.entapp.snowman.domain.event.DomainEventPublisher;
import com.mycompany.entapp.snowman.domain.project.event.ProjectEvents;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class ProjectServiceImpl implements ProjectService {

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private DomainEventPublisher domainEventPublisher;

    @Override
    public Project getProject(int projectId) {
        return projectRepository.findProject(projectId);
    }

    @Override
    public void createProject(Project project) {
        projectRepository.saveProject(project);
        domainEventPublisher.publish(ProjectEvents.created(project.getId()));
    }

    @Override
    public void updateProject(Project project) {
        Project existingProject = getProject(project.getId());
        if (existingProject == null) {
            throw new RuntimeException("Can't update an unknown project " + project);
        }

        projectRepository.saveProject(project);
        domainEventPublisher.publish(ProjectEvents.updated(project.getId()));
    }

    @Override
    public void deleteProject(int projectId) {
        Project existingProject = getProject(projectId);
        if (existingProject == null) {
            throw new RuntimeException("Can't remove an unknown project with id: " + projectId);
        }

        projectRepository.removeProject(projectId);
        domainEventPublisher.publish(ProjectEvents.deleted(projectId));
    }
}
