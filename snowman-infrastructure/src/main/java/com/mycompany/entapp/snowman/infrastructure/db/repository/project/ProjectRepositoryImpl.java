/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.repository.project;

import com.mycompany.entapp.snowman.domain.project.model.Project;
import com.mycompany.entapp.snowman.domain.project.repository.ProjectRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.project.ProjectDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectRepositoryImpl implements ProjectRepository {

    @Autowired
    private ProjectDao projectDao;

    @Override
    public Project findProject(int projectId) {
        return projectDao.retrieveProject(projectId);
    }

    @Override
    public void saveProject(Project project) {
        projectDao.saveProject(project);
    }

    @Override
    public void removeProject(int projectId) {
        projectDao.removeProject(projectId);
    }
}
