/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.project.impl;

import com.mycompany.entapp.snowman.domain.project.model.Project;
import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.project.ProjectDao;
import org.springframework.stereotype.Repository;

@Repository
public class ProjectDaoImpl extends AbstractHibernateDao implements ProjectDao {
    @Override
    public Project retrieveProject(int projectId) {
        return (Project) getCurrentSession().get(Project.class, projectId);
    }

    @Override
    public void saveProject(Project project) {
        getCurrentSession().save(project);
    }

    @Override
    public void removeProject(int projectId) {
        getCurrentSession().delete(projectId);
    }
}
