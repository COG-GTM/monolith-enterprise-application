/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractHibernateDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import com.mycompany.entapp.snowman.domain.model.Client;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional
public class ClientDaoImpl extends AbstractHibernateDao implements ClientDao {

    @Override
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public Client getClient(int clientId) {
        Client client = (Client) getCurrentSession().get(Client.class, clientId);
        if (client != null) {
            Hibernate.initialize(client.getProjects());
        }
        return client;
    }

    @Override
    public void saveClient(Client client) {
        getCurrentSession().save(client);
    }

    @Override
    public void removeClient(int clientId) {
        Client clientToDelete = getClient(clientId);
        getCurrentSession().delete(clientToDelete);
    }
}
