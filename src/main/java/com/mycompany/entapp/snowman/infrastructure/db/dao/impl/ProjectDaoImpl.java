/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;

@Repository
public class ProjectDaoImpl extends AbstractHibernateDao implements ProjectDao {

    private static final String GET_PROJECT_BY_ID_QUERY =
        "SELECT id, project_title, date_started, date_ended FROM project WHERE id = ?";

    private static final ResultSetExtractor<Project> PROJECT_EXTRACTOR = new ResultSetExtractor<Project>() {
        @Override
        public Project extractData(ResultSet rs) throws SQLException {
            if (!rs.next()) {
                return null;
            }
            Project project = new Project();
            project.setId(rs.getInt("id"));
            project.setProjectTitle(rs.getString("project_title"));
            project.setDateStarted(rs.getTimestamp("date_started"));
            project.setDateEnded(rs.getTimestamp("date_ended"));
            return project;
        }
    };

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public Project retrieveProject(int projectId) {
        return jdbcTemplate.query(GET_PROJECT_BY_ID_QUERY, PROJECT_EXTRACTOR, projectId);
    }

    @Override
    @Transactional
    public void saveProject(Project project) {
        getCurrentSession().save(project);
    }

    @Override
    @Transactional
    public void removeProject(int projectId) {
        getCurrentSession().delete(projectId);
    }
}
