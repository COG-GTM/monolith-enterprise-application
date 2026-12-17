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

@Repository
public class ClientDaoImpl extends AbstractHibernateDao implements ClientDao {

    @Override
    public Client getClient(int clientId) {
        return getEntityManager().createQuery("""
                select c from Client c left join fetch c.projects where c.id = :id
                """, Client.class)
            .setParameter("id", clientId)
            .getResultList().stream().findFirst().orElse(null);
    }

    @Override
    public void saveClient(Client client) {
        getEntityManager().merge(client);
    }

    @Override
    public void removeClient(int clientId) {
        Client clientToDelete = getEntityManager().find(Client.class, clientId);
        if (clientToDelete != null) {
            getEntityManager().createQuery("""
                    delete from EmployeeProject ep
                    where ep.project.id in (select p.id from Project p where p.client.id = :id)
                    """)
                .setParameter("id", clientId)
                .executeUpdate();
            getEntityManager().remove(clientToDelete);
        }
    }
}
