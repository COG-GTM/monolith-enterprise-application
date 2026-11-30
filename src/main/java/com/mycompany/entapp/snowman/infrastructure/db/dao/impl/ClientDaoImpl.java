/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.domain.model.Client;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class ClientDaoImpl extends AbstractHibernateDao implements ClientDao {

    @Override
    @Transactional(readOnly = true)
    public Client getClient(int clientId) {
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
        Client clientToDelete = getClient(clientId);
        if (clientToDelete != null) {
            getEntityManager().remove(clientToDelete);
        }
    }
}
