/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Employee;
import org.h2.Driver;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class EmployeeDaoImplUTest {

    private EmployeeDaoImpl classUnderTest;
    private JdbcTemplate jdbcTemplate;

    @Before
    public void setUp() throws Exception {
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource(
            new Driver(), "jdbc:h2:mem:employee_dao_test;DB_CLOSE_DELAY=-1", "sa", "");
        jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("DROP TABLE IF EXISTS employee");
        jdbcTemplate.execute("DROP TABLE IF EXISTS employee_role");
        jdbcTemplate.execute("CREATE TABLE employee_role (id INT PRIMARY KEY, role VARCHAR(30) NOT NULL)");
        jdbcTemplate.execute("CREATE TABLE employee (id INT PRIMARY KEY, firstname VARCHAR(20) NOT NULL, surname VARCHAR(20) NOT NULL, employee_role_id INT)");
        jdbcTemplate.execute("INSERT INTO employee_role (id, role) VALUES (3, 'Software Developer')");
        jdbcTemplate.execute("INSERT INTO employee (id, firstname, surname, employee_role_id) VALUES (1, 'Colin', 'But', 3)");
        jdbcTemplate.execute("INSERT INTO employee (id, firstname, surname, employee_role_id) VALUES (2, 'Jane', 'Doe', NULL)");

        classUnderTest = new EmployeeDaoImpl();
        Field field = EmployeeDaoImpl.class.getDeclaredField("jdbcTemplate");
        field.setAccessible(true);
        field.set(classUnderTest, jdbcTemplate);
    }

    @Test
    public void testRetrieveEmployee_withRole() {
        Employee employee = classUnderTest.retrieveEmployee(1);

        assertNotNull(employee);
        assertEquals(1, employee.getId());
        assertEquals("Colin", employee.getFirstname());
        assertEquals("But", employee.getSurname());
        assertNotNull(employee.getRole());
        assertEquals(3, employee.getRole().getId());
        assertEquals("Software Developer", employee.getRole().getRole());
    }

    @Test
    public void testRetrieveEmployee_withoutRole() {
        Employee employee = classUnderTest.retrieveEmployee(2);

        assertNotNull(employee);
        assertEquals(2, employee.getId());
        assertEquals("Jane", employee.getFirstname());
        assertEquals("Doe", employee.getSurname());
        assertNull(employee.getRole());
    }

    @Test
    public void testRetrieveEmployee_notFoundReturnsNull() {
        assertNull(classUnderTest.retrieveEmployee(999));
    }
}
