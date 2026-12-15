/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Project;
import org.h2.Driver;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import java.lang.reflect.Field;
import java.sql.Timestamp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class ProjectDaoImplUTest {

    private ProjectDaoImpl classUnderTest;
    private JdbcTemplate jdbcTemplate;

    @Before
    public void setUp() throws Exception {
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource(
            new Driver(), "jdbc:h2:mem:project_dao_test;DB_CLOSE_DELAY=-1", "sa", "");
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("DROP TABLE IF EXISTS project");
        jdbcTemplate.execute("CREATE TABLE project (id INT PRIMARY KEY, project_title VARCHAR(20) NOT NULL, date_started DATE NOT NULL, date_ended DATE, client_id INT NOT NULL)");
        jdbcTemplate.execute("INSERT INTO project (id, project_title, date_started, date_ended, client_id) VALUES (1, 'project 1', DATE '2017-03-15', NULL, 1)");
        jdbcTemplate.execute("INSERT INTO project (id, project_title, date_started, date_ended, client_id) VALUES (3, 'financial project', DATE '2011-08-15', DATE '2014-09-03', 3)");

        classUnderTest = new ProjectDaoImpl();
        Field field = ProjectDaoImpl.class.getDeclaredField("jdbcTemplate");
        field.setAccessible(true);
        field.set(classUnderTest, jdbcTemplate);
    }

    @Test
    public void testRetrieveProject_withNullDateEnded() {
        Project project = classUnderTest.retrieveProject(1);

        assertNotNull(project);
        assertEquals(1, project.getId());
        assertEquals("project 1", project.getProjectTitle());
        assertEquals(Timestamp.valueOf("2017-03-15 00:00:00"), project.getDateStarted());
        assertNull(project.getDateEnded());
    }

    @Test
    public void testRetrieveProject_withDateEnded() {
        Project project = classUnderTest.retrieveProject(3);

        assertNotNull(project);
        assertEquals(3, project.getId());
        assertEquals("financial project", project.getProjectTitle());
        assertEquals(Timestamp.valueOf("2011-08-15 00:00:00"), project.getDateStarted());
        assertEquals(Timestamp.valueOf("2014-09-03 00:00:00"), project.getDateEnded());
    }

    @Test
    public void testRetrieveProject_notFoundReturnsNull() {
        assertNull(classUnderTest.retrieveProject(999));
    }
}
