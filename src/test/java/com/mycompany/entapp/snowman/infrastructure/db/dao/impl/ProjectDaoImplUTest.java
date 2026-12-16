package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Project;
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
public class ProjectDaoImplUTest {

    @Mock
    private SessionFactory sessionFactory;

    @Mock
    private Session session;

    @InjectMocks
    private ProjectDaoImpl sut;

    @BeforeEach
    void setUp() {
        when(sessionFactory.getCurrentSession()).thenReturn(session);
    }

    @Test
    void saveProjectPersistsNewEntity() {
        Project project = new Project();
        project.setId(0);
        project.setProjectTitle("Snowman");

        sut.saveProject(project);

        verify(session).persist(project);
        verify(session, never()).merge(project);
    }

    @Test
    void saveProjectMergesDetachedEntity() {
        Project project = new Project();
        project.setId(4);
        project.setProjectTitle("Snowman");

        sut.saveProject(project);

        verify(session).merge(project);
        verify(session, never()).persist(project);
    }

    @Test
    void removeProjectRemovesExistingEntity() {
        Project project = new Project();
        project.setId(4);
        when(session.get(Project.class, 4)).thenReturn(project);

        sut.removeProject(4);

        verify(session).remove(project);
    }

    @Test
    void removeProjectDoesNothingWhenMissing() {
        when(session.get(Project.class, 99)).thenReturn(null);

        sut.removeProject(99);

        verify(session, never()).remove(org.mockito.ArgumentMatchers.any());
    }
}
