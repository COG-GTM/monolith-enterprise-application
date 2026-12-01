/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.employee.service.impl;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;
import com.mycompany.entapp.snowman.domain.event.DomainEventPublisher;
import org.mockito.ArgumentCaptor;
import com.mycompany.entapp.snowman.domain.employee.EmployeeTestHelper;
import com.mycompany.entapp.snowman.domain.employee.model.Employee;
import com.mycompany.entapp.snowman.domain.employee.repository.EmployeeRepository;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.runners.MockitoJUnitRunner;

import static org.junit.Assert.*;

@RunWith(MockitoJUnitRunner.class)
public class EmployeeServiceImplUTest {

    private static final int EMPLOYEE_ID = 3;

    @Mock
    private EmployeeRepository employeeRepository;

    @Mock
    private DomainEventPublisher domainEventPublisher;

    @InjectMocks
    private EmployeeServiceImpl classUnderTest = new EmployeeServiceImpl();

    @Test
    public void testGetEmployee(){
        Employee employee = EmployeeTestHelper.getEmployee();

        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(employee);

        Employee actualEmployee = classUnderTest.getEmployee(EMPLOYEE_ID);

        assertEquals(employee, actualEmployee);
        Mockito.verify(employeeRepository, Mockito.times(1)).findEmployee(EMPLOYEE_ID);
    }

    @Test
    public void testCreateEmployee() {
        Employee employee = EmployeeTestHelper.getEmployee();

        Mockito.doNothing().when(employeeRepository).saveEmployee(employee);

        classUnderTest.createEmployee(employee);

        Mockito.verify(employeeRepository, Mockito.times(1)).saveEmployee(employee);
    }

    @Test
    public void testUpdateEmployeeShouldUpdateEmployee() {
        Employee employee = EmployeeTestHelper.getEmployee();
        employee.setId(EMPLOYEE_ID);

        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(employee);
        Mockito.doNothing().when(employeeRepository).saveEmployee(employee);

        classUnderTest.updateEmployee(employee);

        Mockito.verify(employeeRepository, Mockito.times(1)).findEmployee(EMPLOYEE_ID);
        Mockito.verify(employeeRepository, Mockito.times(1)).saveEmployee(employee);

    }

    @Test(expected = RuntimeException.class)
    public void testUpdateEmployeeShouldThrowExceptionWhenNoExistingEmployeeFound() {
        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(null);
        classUnderTest.updateEmployee(new Employee());
    }

    @Test
    public void testDeleteEmployeeShouldDeleteEmployee() {
        Employee employee = EmployeeTestHelper.getEmployee();

        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(employee);
        Mockito.doNothing().when(employeeRepository).removeEmployee(EMPLOYEE_ID);

        classUnderTest.deleteEmployee(EMPLOYEE_ID);

        Mockito.verify(employeeRepository, Mockito.times(1)).findEmployee(EMPLOYEE_ID);
        Mockito.verify(employeeRepository, Mockito.times(1)).removeEmployee(EMPLOYEE_ID);
    }

    @Test(expected = RuntimeException.class)
    public void testDeleteEmployeeShouldThrowExceptionWhenNoExistingEmployeeFound() {
        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(null);
        classUnderTest.deleteEmployee(EMPLOYEE_ID);
    }

    @Test
    public void testCreateEmployeePublishesEmployeeCreatedEvent() {
        Employee employee = EmployeeTestHelper.getEmployee();

        classUnderTest.createEmployee(employee);

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        Mockito.verify(domainEventPublisher).publish(event.capture());
        assertEquals("employee", event.getValue().getContext());
        assertEquals(DomainEvent.Type.CREATED, event.getValue().getType());
        assertEquals(employee.getId(), event.getValue().getAggregateId());
    }

    @Test
    public void testFailedUpdateDoesNotPublishEvent() {
        Mockito.when(employeeRepository.findEmployee(EMPLOYEE_ID)).thenReturn(null);
        try {
            classUnderTest.updateEmployee(new Employee());
        } catch (RuntimeException expected) {
            // no existing employee
        }
        Mockito.verifyZeroInteractions(domainEventPublisher);
    }
}
