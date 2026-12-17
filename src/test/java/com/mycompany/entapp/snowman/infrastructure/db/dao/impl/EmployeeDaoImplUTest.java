package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Employee;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class EmployeeDaoImplUTest {

    @Mock
    private EntityManager entityManager;

    @InjectMocks
    private EmployeeDaoImpl sut;

    @Test
    public void retrieveEmployeeFindsById() {
        Employee employee = new Employee();
        when(entityManager.find(Employee.class, 1)).thenReturn(employee);

        assertSame(employee, sut.retrieveEmployee(1));
    }

    @Test
    public void saveEmployeePersistsNewEntity() {
        Employee employee = new Employee();
        employee.setId(0);
        employee.setFirstname("Jane");
        employee.setSurname("Doe");

        sut.saveEmployee(employee);

        verify(entityManager).persist(employee);
        verify(entityManager, never()).merge(employee);
    }

    @Test
    public void saveEmployeeMergesDetachedEntity() {
        Employee employee = new Employee();
        employee.setId(7);
        employee.setFirstname("Jane");
        employee.setSurname("Doe");

        sut.saveEmployee(employee);

        verify(entityManager).merge(employee);
        verify(entityManager, never()).persist(employee);
    }

    @Test
    public void deleteEmployeeRemovesExistingEntity() {
        Employee employee = new Employee();
        employee.setId(7);
        when(entityManager.find(Employee.class, 7)).thenReturn(employee);
        Query assignments = mock(Query.class);
        when(entityManager.createQuery("delete from EmployeeProject ep where ep.employee.id = :id"))
            .thenReturn(assignments);
        when(assignments.setParameter("id", 7)).thenReturn(assignments);

        sut.deleteEmployee(7);

        verify(assignments).executeUpdate();
        verify(entityManager).remove(employee);
    }

    @Test
    public void deleteEmployeeDoesNothingWhenMissing() {
        when(entityManager.find(Employee.class, 99)).thenReturn(null);

        sut.deleteEmployee(99);

        verify(entityManager, never()).remove(org.mockito.ArgumentMatchers.any());
    }
}
