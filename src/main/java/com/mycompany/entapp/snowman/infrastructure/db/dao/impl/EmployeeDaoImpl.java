/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Employee;
import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.EmployeeDao;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class EmployeeDaoImpl extends AbstractHibernateDao implements EmployeeDao {
    @Override
    @Transactional(readOnly = true)
    public Employee retrieveEmployee(int employeeId) {
        return getEntityManager().find(Employee.class, employeeId);
    }

    @Override
    public void saveEmployee(Employee employee) {
        if (employee.getId() == 0) {
            getEntityManager().persist(employee);
        } else {
            getEntityManager().merge(employee);
        }
    }

    @Override
    public void deleteEmployee(int employeeId) {
        Employee employeeToDelete = retrieveEmployee(employeeId);
        if (employeeToDelete != null) {
            getEntityManager().remove(employeeToDelete);
        }
    }
}
