package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.Client;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.hibernate.jdbc.ReturningWork;
import org.hibernate.query.NativeQuery;
import org.junit.Test;

import java.sql.Connection;

import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

public class ClientDaoImplUTest {

    @Test
    @SuppressWarnings("unchecked")
    public void removalBoundsTheClientRowLookupWithoutJoiningProjects() throws Exception {
        var entityManager = mock(EntityManager.class);
        var session = mock(Session.class);
        var connection = mock(Connection.class);
        NativeQuery<Client> query = mock(NativeQuery.class);
        var client = new Client();
        when(entityManager.unwrap(Session.class)).thenReturn(session);
        when(session.doReturningWork(any())).thenAnswer(call ->
            call.<ReturningWork<Client>>getArgument(0).execute(connection));
        when(connection.getNetworkTimeout()).thenReturn(30_000);
        when(session.createNativeQuery(argThat(sql -> sql.contains("MAX_EXECUTION_TIME(1500)")
            && sql.contains("FROM client c WHERE") && !sql.contains("project")), eq(Client.class), eq("c")))
            .thenReturn(query);
        when(query.setParameter("clientId", 42)).thenReturn(query);
        when(query.uniqueResult()).thenReturn(client);
        var dao = new ClientDaoImpl() {
            @Override
            protected EntityManager getEntityManager() {
                return entityManager;
            }
        };

        dao.removeClient(42);

        var calls = inOrder(entityManager, connection, query);
        calls.verify(entityManager).unwrap(Session.class);
        calls.verify(connection).setNetworkTimeout(any(), eq(1500));
        calls.verify(query).setParameter("clientId", 42);
        calls.verify(query).uniqueResult();
        calls.verify(connection).setNetworkTimeout(any(), eq(30_000));
        calls.verify(entityManager).remove(client);
        verifyNoMoreInteractions(entityManager, query);
    }

    @Test
    public void boundsTheJoinedLookupAndRestoresTheConnectionTimeout() throws Exception {
        verifyJoinedLookup(30_000);
    }

    @Test
    public void leavesAShorterNetworkTimeoutInPlaceForTheJoinedLookup() throws Exception {
        verifyJoinedLookup(750);
    }

    @SuppressWarnings("unchecked")
    private void verifyJoinedLookup(int currentTimeout) throws Exception {
        var entityManager = mock(EntityManager.class);
        var session = mock(Session.class);
        var connection = mock(Connection.class);
        NativeQuery<Client> query = mock(NativeQuery.class);
        var client = new Client();
        when(entityManager.unwrap(Session.class)).thenReturn(session);
        when(session.doReturningWork(any())).thenAnswer(call ->
            call.<ReturningWork<Client>>getArgument(0).execute(connection));
        when(connection.getNetworkTimeout()).thenReturn(currentTimeout);
        when(session.createNativeQuery(contains("MAX_EXECUTION_TIME(1500)"), eq(Client.class), eq("c"))).thenReturn(query);
        when(query.setParameter("clientId", 42)).thenReturn(query);
        when(query.uniqueResult()).thenReturn(client);
        var dao = new ClientDaoImpl() {
            @Override
            protected EntityManager getEntityManager() {
                return entityManager;
            }
        };

        assertSame(client, dao.getClient(42));

        var calls = inOrder(connection, query);
        if (currentTimeout == 30_000) {
            calls.verify(connection).setNetworkTimeout(any(), eq(1500));
        } else {
            verify(connection, never()).setNetworkTimeout(any(), anyInt());
        }
        calls.verify(query).addFetch("p", "c", "projects");
        calls.verify(query).uniqueResult();
        if (currentTimeout == 30_000) {
            calls.verify(connection).setNetworkTimeout(any(), eq(30_000));
        }
    }
}
