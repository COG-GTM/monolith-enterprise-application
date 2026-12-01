/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.client;

import com.mycompany.entapp.snowman.domain.client.model.Client;

public interface ClientDao {

    Client getClient(int clientId);

    void saveClient(Client client);

    void removeClient(int clientId);

}
