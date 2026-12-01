/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.domain.model.Client;
import org.hibernate.Session;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class ClientDaoImpl extends AbstractHibernateDao implements ClientDao {

    private static final int LOOKUP_TIMEOUT_MS = 1500;
    private static final String LOOKUP_SQL = """
        SELECT /*+ MAX_EXECUTION_TIME(%d) */ {c.*}, {p.*}
        FROM client c LEFT JOIN project p ON p.client_id = c.id
        WHERE c.id = :clientId
        """.formatted(LOOKUP_TIMEOUT_MS);

    @Override
    @Transactional(readOnly = true)
    public Client getClient(int clientId) {
        Session session = getEntityManager().unwrap(Session.class);
        return session.doReturningWork(connection -> {
            int originalTimeout = connection.getNetworkTimeout();
            if (originalTimeout == 0 || originalTimeout > LOOKUP_TIMEOUT_MS) {
                connection.setNetworkTimeout(Runnable::run, LOOKUP_TIMEOUT_MS);
            }
            try {
                var query = session.createNativeQuery(LOOKUP_SQL, Client.class, "c");
                query.addFetch("p", "c", "projects");
                return query.setParameter("clientId", clientId).uniqueResult();
            } finally {
                if ((originalTimeout == 0 || originalTimeout > LOOKUP_TIMEOUT_MS) && !connection.isClosed()) {
                    connection.setNetworkTimeout(Runnable::run, originalTimeout);
                }
            }
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Client findClientRow(int clientId) {
        return getEntityManager().find(Client.class, clientId);
    }

    @Override
    public void saveClient(Client client) {
        if (client.getId() == 0) {
            getEntityManager().persist(client);
        } else {
            getEntityManager().merge(client);
        }
    }

    @Override
    public void removeClient(int clientId) {
        Client clientToDelete = findClientRow(clientId);
        if (clientToDelete != null) {
            getEntityManager().remove(clientToDelete);
        }
    }
}
