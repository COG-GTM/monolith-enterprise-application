/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.employee.service.impl;

import com.mycompany.entapp.snowman.domain.employee.model.Employee;
import com.mycompany.entapp.snowman.domain.employee.repository.EmployeeRepository;
import com.mycompany.entapp.snowman.domain.employee.service.EmployeeService;
import com.mycompany.entapp.snowman.domain.event.DomainEventPublisher;
import com.mycompany.entapp.snowman.domain.employee.event.EmployeeEvents;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class EmployeeServiceImpl implements EmployeeService {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private DomainEventPublisher domainEventPublisher;

    @Override
    public Employee getEmployee(int employeeId) {
        return employeeRepository.findEmployee(employeeId);
    }

    @Override
    public void createEmployee(Employee employee) {
        employeeRepository.saveEmployee(employee);
        domainEventPublisher.publish(EmployeeEvents.created(employee.getId()));
    }

    @Override
    public void updateEmployee(Employee employee) {
        Employee existingEmployee = getEmployee(employee.getId());

        if (existingEmployee != null) {
            employeeRepository.saveEmployee(employee);
            domainEventPublisher.publish(EmployeeEvents.updated(employee.getId()));
        } else {
            throw new RuntimeException("There is no existing employee with id: " + employee.getId());
        }
    }

    @Override
    public void deleteEmployee(int employeeId) {
        Employee existingEmployee = getEmployee(employeeId);

        if (existingEmployee != null) {
            employeeRepository.removeEmployee(employeeId);
            domainEventPublisher.publish(EmployeeEvents.deleted(employeeId));
        } else {
            throw new RuntimeException("There is no existing employee with id: " + employeeId);
        }
    }
}
