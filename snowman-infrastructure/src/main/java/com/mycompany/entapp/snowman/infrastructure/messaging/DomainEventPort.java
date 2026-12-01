/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.dto.DomainEventDTO;

/**
 * Publishes bounded-context events on the internal domain events topic.
 */
public interface DomainEventPort {
    void sendDomainEvent(DomainEventDTO domainEventDTO);
}
