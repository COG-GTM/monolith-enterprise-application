/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.mappers.employee;

import com.mycompany.entapp.snowman.domain.employee.EmployeeTestHelper;
import com.mycompany.entapp.snowman.domain.employee.model.Employee;
import com.mycompany.entapp.snowman.domain.employee.model.EmployeeRole;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.employee.EmployeeResource;
import org.junit.Test;

import static org.junit.Assert.*;

public class EmployeeResourceMapperUTest {

    @Test
    public void givenEmployee_whenMapEmployeeToEmployeeResource_thenReturnEmployeeResource() {
        Employee employee = EmployeeTestHelper.getEmployee();

        EmployeeResource actualEmployeeResource = EmployeeResourceMapper.mapEmployeeToEmployeeResource(employee);

        assertEquals(1, actualEmployeeResource.getEmployeeId());
        assertEquals("FirstName", actualEmployeeResource.getFirstName());
        assertEquals("Surname", actualEmployeeResource.getSecondName());
        assertEquals(null, actualEmployeeResource.getRole());
    }

    @Test
    public void givenEmployeeResource_whenMapEmployeeResourceToEmployee_thenReturnEmployee() {

        EmployeeRole employeeRole = new EmployeeRole();
        employeeRole.setRole("Role");

        EmployeeResource employeeResource = new EmployeeResource();
        employeeResource.setEmployeeId(1);
        employeeResource.setFirstName("firstName");
        employeeResource.setSecondName("surname");
        employeeResource.setRole("Role");

        Employee actualEmployee = EmployeeResourceMapper.mapEmployeeResourceToEmployee(employeeResource);

        assertEquals(1, actualEmployee.getId());
        assertEquals("firstName", actualEmployee.getFirstname());
        assertEquals("surname", actualEmployee.getSurname());
        assertEquals(employeeRole, actualEmployee.getRole());
        assertTrue(actualEmployee.getProjects().isEmpty());
    }

}
