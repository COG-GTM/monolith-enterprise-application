/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.repository.impl;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.repository.ClientRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ClientDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class ClientRepositoryImpl implements ClientRepository {

    @Autowired
    private ClientDao clientDao;

    @Autowired
    private CacheManager cacheManager;

    @Cacheable(value = "clientFindCache", key = "#clientId")
    @Override
    public Client getClient(int clientId){
        return clientDao.getClient(clientId);
    }

    @Override
    public void createClient(Client client){
        clientDao.saveClient(client);
    }

    @CacheEvict(value = "clientFindCache", key = "#client.id")
    @Override
    public void updateClient(Client client){
        clientDao.saveClient(client);
        evictAgainAfterCommit(client.getId());
    }

    @CacheEvict(value = "clientFindCache", key = "#clientId")
    @Override
    public void deleteClient(int clientId){
        clientDao.removeClient(clientId);
        evictAgainAfterCommit(clientId);
    }

    // A read that ran before the commit may have re-cached the old row after the first eviction.
    private void evictAgainAfterCommit(int clientId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cacheManager.getCache("clientFindCache").evict(clientId);
                }
            });
        }
    }
}
