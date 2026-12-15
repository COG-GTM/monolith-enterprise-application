/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Employee;
import com.mycompany.entapp.snowman.domain.model.EmployeeRole;
import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.EmployeeDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;

@Repository
public class EmployeeDaoImpl extends AbstractHibernateDao implements EmployeeDao {

    private static final String GET_EMPLOYEE_BY_ID_QUERY =
        "SELECT e.id, e.firstname, e.surname, r.id AS role_id, r.role AS role_name "
            + "FROM employee e "
            + "LEFT JOIN employee_role r ON e.employee_role_id = r.id "
            + "WHERE e.id = ?";

    private static final ResultSetExtractor<Employee> EMPLOYEE_EXTRACTOR = new ResultSetExtractor<Employee>() {
        @Override
        public Employee extractData(ResultSet rs) throws SQLException {
            if (!rs.next()) {
                return null;
            }
            Employee employee = new Employee();
            employee.setId(rs.getInt("id"));
            employee.setFirstname(rs.getString("firstname"));
            employee.setSurname(rs.getString("surname"));
            int roleId = rs.getInt("role_id");
            if (!rs.wasNull()) {
                EmployeeRole role = new EmployeeRole();
                role.setId(roleId);
                role.setRole(rs.getString("role_name"));
                employee.setRole(role);
            }
            return employee;
        }
    };

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public Employee retrieveEmployee(int employeeId) {
        return jdbcTemplate.query(GET_EMPLOYEE_BY_ID_QUERY, EMPLOYEE_EXTRACTOR, employeeId);
    }

    @Override
    @Transactional
    public void saveEmployee(Employee employee) {
        getCurrentSession().saveOrUpdate(employee);
    }

    @Override
    @Transactional
    public void deleteEmployee(int employeeId) {
        getCurrentSession().delete(employeeId);
    }
}
