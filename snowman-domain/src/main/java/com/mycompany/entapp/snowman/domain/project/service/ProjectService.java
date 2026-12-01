/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.project.service;

import com.mycompany.entapp.snowman.domain.project.model.Project;

public interface ProjectService {
    Project getProject(int projectId);
    void createProject(Project project);
    void updateProject(Project project);
    void deleteProject(int projectId);
}
