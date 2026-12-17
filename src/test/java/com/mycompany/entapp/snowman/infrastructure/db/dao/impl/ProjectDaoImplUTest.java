package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Project;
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
public class ProjectDaoImplUTest {

    @Mock
    private EntityManager entityManager;

    @InjectMocks
    private ProjectDaoImpl sut;

    @Test
    public void retrieveProjectFindsById() {
        Project project = new Project();
        when(entityManager.find(Project.class, 1)).thenReturn(project);

        assertSame(project, sut.retrieveProject(1));
    }

    @Test
    public void saveProjectPersistsNewEntity() {
        Project project = new Project();
        project.setId(0);
        project.setProjectTitle("Snowman");

        sut.saveProject(project);

        verify(entityManager).persist(project);
        verify(entityManager, never()).merge(project);
    }

    @Test
    public void saveProjectMergesDetachedEntity() {
        Project project = new Project();
        project.setId(4);
        project.setProjectTitle("Snowman");

        sut.saveProject(project);

        verify(entityManager).merge(project);
        verify(entityManager, never()).persist(project);
    }

    @Test
    public void removeProjectRemovesExistingEntity() {
        Project project = new Project();
        project.setId(4);
        when(entityManager.find(Project.class, 4)).thenReturn(project);
        Query assignments = mock(Query.class);
        when(entityManager.createQuery("delete from EmployeeProject ep where ep.project.id = :id"))
            .thenReturn(assignments);
        when(assignments.setParameter("id", 4)).thenReturn(assignments);

        sut.removeProject(4);

        verify(assignments).executeUpdate();
        verify(entityManager).remove(project);
    }

    @Test
    public void removeProjectDoesNothingWhenMissing() {
        when(entityManager.find(Project.class, 99)).thenReturn(null);

        sut.removeProject(99);

        verify(entityManager, never()).remove(org.mockito.ArgumentMatchers.any());
    }
}
