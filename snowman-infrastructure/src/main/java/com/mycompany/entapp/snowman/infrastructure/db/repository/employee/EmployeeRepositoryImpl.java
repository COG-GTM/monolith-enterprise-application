/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.repository.employee;

import com.mycompany.entapp.snowman.domain.employee.model.Employee;
import com.mycompany.entapp.snowman.domain.employee.repository.EmployeeRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.employee.EmployeeDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

@Repository
public class EmployeeRepositoryImpl implements EmployeeRepository {

    @Autowired
    private EmployeeDao employeeDao;

    @Override
    public Employee findEmployee(int employeeId) {
        return employeeDao.retrieveEmployee(employeeId);
    }

    @Override
    public void saveEmployee(Employee employee) {
        employeeDao.saveEmployee(employee);
    }

    @Override
    public void removeEmployee(int employeeId) {
        employeeDao.deleteEmployee(employeeId);
    }
}
