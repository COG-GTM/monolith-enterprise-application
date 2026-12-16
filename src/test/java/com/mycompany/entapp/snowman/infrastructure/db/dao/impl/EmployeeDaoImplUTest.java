package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Employee;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class EmployeeDaoImplUTest {

    @Mock
    private SessionFactory sessionFactory;

    @Mock
    private Session session;

    @InjectMocks
    private EmployeeDaoImpl sut;

    @BeforeEach
    void setUp() {
        when(sessionFactory.getCurrentSession()).thenReturn(session);
    }

    @Test
    void saveEmployeePersistsNewEntity() {
        Employee employee = new Employee();
        employee.setId(0);
        employee.setFirstname("Jane");
        employee.setSurname("Doe");

        sut.saveEmployee(employee);

        verify(session).persist(employee);
        verify(session, never()).merge(employee);
    }

    @Test
    void saveEmployeeMergesDetachedEntity() {
        Employee employee = new Employee();
        employee.setId(7);
        employee.setFirstname("Jane");
        employee.setSurname("Doe");

        sut.saveEmployee(employee);

        verify(session).merge(employee);
        verify(session, never()).persist(employee);
    }

    @Test
    void deleteEmployeeRemovesExistingEntity() {
        Employee employee = new Employee();
        employee.setId(7);
        when(session.get(Employee.class, 7)).thenReturn(employee);

        sut.deleteEmployee(7);

        verify(session).remove(employee);
    }

    @Test
    void deleteEmployeeDoesNothingWhenMissing() {
        when(session.get(Employee.class, 99)).thenReturn(null);

        sut.deleteEmployee(99);

        verify(session, never()).remove(org.mockito.ArgumentMatchers.any());
    }
}
