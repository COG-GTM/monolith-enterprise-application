/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class ProjectDaoImpl extends AbstractHibernateDao implements ProjectDao {
    @Override
    @Transactional(readOnly = true)
    public Project retrieveProject(int projectId) {
        return getEntityManager().find(Project.class, projectId);
    }

    @Override
    public void saveProject(Project project) {
        if (project.getId() == 0) {
            getEntityManager().persist(project);
        } else {
            getEntityManager().merge(project);
        }
    }

    @Override
    public void removeProject(int projectId) {
        Project projectToDelete = retrieveProject(projectId);
        if (projectToDelete != null) {
            getEntityManager().remove(projectToDelete);
        }
    }
}
