/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.repository.impl;

import com.mycompany.entapp.snowman.domain.ProjectTestHelper;
import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.domain.repository.ProjectRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ProjectDao;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.support.GenericXmlApplicationContext;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
public class ProjectRepositoryImplUTest {

    private static final int PROJECT_ID = 1;

    @Mock
    private ProjectDao projectDao;

    @InjectMocks
    private ProjectRepositoryImpl classUnderTest = new ProjectRepositoryImpl();

    @Test
    public void giveProjectId_whenFindProject_thenReturnProjectWithThatProjectId() {


        Project project = ProjectTestHelper.getProject();

        Mockito.when(projectDao.retrieveProject(PROJECT_ID)).thenReturn(project);

        Project actualProject = classUnderTest.findProject(PROJECT_ID);

        Mockito.verify(projectDao, Mockito.times(1)).retrieveProject(PROJECT_ID);

        assertEquals(project, actualProject);
    }

    @Test
    public void givenProject_whenSaveProject_thenPersistProject() {
        Project project = ProjectTestHelper.getProject();

        Mockito.doNothing().when(projectDao).saveProject(project);

        classUnderTest.saveProject(project);

        Mockito.verify(projectDao, Mockito.times(1)).saveProject(project);
    }

    @Test
    public void givenProjectId_whenRemoveProject_thenDeleteProject() {
        Mockito.doNothing().when(projectDao).removeProject(PROJECT_ID);

        classUnderTest.removeProject(PROJECT_ID, 2);

        Mockito.verify(projectDao, Mockito.times(1)).removeProject(PROJECT_ID);
    }

    @Test
    public void projectRemovalEvictsAnInFlightClientLoad() throws Exception {
        int clientId = 2;
        Client oldSnapshot = new Client();
        Client freshSnapshot = new Client();
        var data = new AtomicReference<>(oldSnapshot);
        var readStarted = new CountDownLatch(1);
        var finishRead = new CountDownLatch(1);
        var deleteStarted = new CountDownLatch(1);
        ClientDao clientDao = Mockito.mock(ClientDao.class);
        Mockito.when(clientDao.getClient(clientId)).thenAnswer(invocation -> {
            Client snapshot = data.get();
            if (snapshot == oldSnapshot) {
                readStarted.countDown();
                assertTrue(finishRead.await(5, TimeUnit.SECONDS));
            }
            return snapshot;
        });
        Mockito.doAnswer(invocation -> {
            data.set(freshSnapshot);
            deleteStarted.countDown();
            return null;
        }).when(projectDao).removeProject(PROJECT_ID);

        try (var context = new GenericXmlApplicationContext();
             var executor = Executors.newFixedThreadPool(2)) {
            AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
            context.load("classpath:META-INF/application-context-cache.xml");
            context.registerBean(ClientDao.class, () -> clientDao);
            context.registerBean(ProjectDao.class, () -> projectDao);
            context.registerBean(ClientRepositoryImpl.class);
            context.registerBean(ProjectRepositoryImpl.class);
            context.refresh();
            var clients = context.getBean(ClientRepository.class);
            var projects = context.getBean(ProjectRepository.class);

            var read = executor.submit(() -> clients.getClient(clientId));
            try {
                assertTrue(readStarted.await(5, TimeUnit.SECONDS));
                var deletion = executor.submit(() -> projects.removeProject(PROJECT_ID, clientId));
                assertTrue(deleteStarted.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> deletion.get(250, TimeUnit.MILLISECONDS));
                finishRead.countDown();
                assertSame(oldSnapshot, read.get(5, TimeUnit.SECONDS));
                deletion.get(5, TimeUnit.SECONDS);
                assertSame(freshSnapshot, clients.getClient(clientId));
            } finally {
                finishRead.countDown();
            }
        }
    }


}
