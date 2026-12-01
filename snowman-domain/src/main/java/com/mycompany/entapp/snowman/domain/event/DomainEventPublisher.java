/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.event;

/**
 * Port used by the domain services to announce changes to other bounded contexts.
 * Implementations must not block nor fail the caller (fire-and-forget).
 */
public interface DomainEventPublisher {

    void publish(DomainEvent event);
}
