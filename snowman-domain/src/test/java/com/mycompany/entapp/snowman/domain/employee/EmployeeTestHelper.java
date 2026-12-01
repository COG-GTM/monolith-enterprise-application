/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.employee;

import com.mycompany.entapp.snowman.domain.employee.model.Employee;
import com.mycompany.entapp.snowman.domain.employee.model.EmployeeRole;

public final class EmployeeTestHelper {

    private EmployeeTestHelper(){
    }

    public static Employee getEmployee() {
        Employee employee = new Employee();
        employee.setId(1);
        employee.setRole(new EmployeeRole());
        employee.setFirstname("FirstName");
        employee.setSurname("Surname");
        return employee;
    }
}
